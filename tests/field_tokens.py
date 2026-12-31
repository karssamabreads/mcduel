"""Real pack importer, renderer and bridge; simulated legacy query_card replies."""
import ctypes
import json
from pathlib import Path
import sqlite3
import struct
import tempfile
from types import SimpleNamespace
from duel_ui_test import scene, ROOT
from world_bridge import read_lists, field
import cardpack
import token_rules

SHEEP, PRIMAL = 73915052, 27204312
ASSETS = ROOT/'src/main/resources/assets/mcduel'


def setup(db, ui, root):
    # No tokens in cards.json. One custom token exists only in the source CDB.
    pack = root/'pack'
    (pack/'cdb').mkdir(parents=True)
    (pack/'cards.json').write_text(json.dumps({'101':'A', '202':'B'}))
    schema = 'create table datas(id integer primary key, ot, alias, setcode, type, atk, def, level, race, attribute, category)'
    with sqlite3.connect(pack/'cdb/cards.cdb') as source:
        source.execute(schema)
        source.execute('create table texts(id integer primary key, name)')
        source.execute('insert into datas values(800000001,0,0,0,20497,700,200,2,16,32,0)')
        source.execute("insert into texts values(800000001,'自定义衍生物')")
        source.execute('insert into datas values(800000002,0,0,0,33,700,200,2,16,32,0)')
    packs = cardpack.CardPacks(str(pack))
    ui.base.card_packs = packs
    host = SimpleNamespace(db=db, direct_renderer=ui.base, rule_gate={'allowed_ids':packs.card_ids})
    token_rules.ROOT = root
    (root/'tokens.json').write_bytes((ROOT/'src/main/resources/mcduel/tokens.json').read_bytes())
    (root/'token.png').write_bytes((ASSETS/'textures/arena/token.png').read_bytes())
    with sqlite3.connect(':memory:') as rules:
        rules.execute(schema)
        token_rules.install(host, rules)
        assert not rules.execute('select id from datas where not type&16384').fetchall()
        assert rules.execute('select id from datas where id=800000001').fetchone()
        assert not rules.execute('select id from datas where id=800000002').fetchone()
        assert rules.execute('select atk,def,level,race,attribute from datas where id=?',(SHEEP,)).fetchone()==(0,0,1,16384,1)
        assert rules.execute('select atk,def,level from datas where id=?',(PRIMAL,)).fetchone()==(-2,-2,11)
    assert packs.card_ids=={101,202} and db.name(SHEEP)=='羊衍生物'
    assert packs.image_path(SHEEP)==str(root/'token.png') and not packs.image_path(101)
    return packs.card_ids


class Core:
    duel = 1
    def __init__(self, players):
        self.dll = self
        self.players = players
        self.count = 1
        self.stale = False

    def query_card(self, duel, owner, loc, seq, flags, buf, cache):
        zone = 'mzone' if loc == 4 else 'szone'
        player = self.players[owner]
        code = player[zone+'_codes'][seq]
        pos = player[zone][seq][1]
        assert pos in (1,4,5) and not cache
        position = pos<<24 | seq<<16 | loc<<8 | owner
        if flags == 0xfdb:
            typ, level, attr, race = (0x4011,1,1,16384) if code==SHEEP else (0x4011,11,16,256)
            atk, defense = (0,0) if code==SHEEP else (3200+500*seq,2700)
            values = [code,position,typ,level+seq,attr,race,atk,defense,atk,defense]
        else:
            assert flags == 0xa0003
            if self.stale:
                position ^= 1  # same code but the wrong side
            counts = [self.count] if loc==4 else ([2,5] if owner and seq==5 else [owner+3])
            values = [code,position,len(counts)]+[(n<<16)|(0x1000+i) for i,n in enumerate(counts)]+[0]
        size = 8+len(values)*4
        ctypes.memmove(buf,struct.pack('<%dI'%(len(values)+2),size,flags,*values),size)
        return size


def test(seat, root):
    state, db, ui = scene(seat)
    allowed = setup(db,ui,root)
    players = state.snapshot['players']
    for i,p in enumerate(players):
        p.update(mzone=[(1,1,0),(1,4,0),(1,8,0)]+[(0,0,0)]*4,
                 mzone_codes=[PRIMAL if i else SHEEP]*2+[101]+[None]*4,
                 szone=[(1,5)]+[(0,0)]*4+[(1,1)]+[(0,0)]*2,
                 szone_codes=[202]+[None]*4+[202]+[None]*2,counts=[20,1,0,0,0,0])
    core = Core(players)
    def refresh():
        ui.monster_stats,ui.disabled,ui.combat,ui.details = {},{},{},{}
        read_lists(core,players,allowed,ui.monster_stats,ui.disabled,ui.combat,db,ui.details)
        cards = field(players,allowed,ui.disabled,{},ui.combat,ui.details)
        return {c['slot']:c for c in cards}
    for n in (1,12,3,0):
        core.count = n
        cards = refresh()
        assert cards[15]['combat']['attack']==3200 and cards[16]['combat']['attack']==3700
        assert cards[0]['token']['race']==16384 and cards[16]['token']['level']==12
        assert cards[0]['code']==SHEEP and cards[2]['code']==0 and 'token' not in cards[2]
        assert cards[12]['counters']==[3] and cards[27]['counters']==[2,5]
        assert cards[0].get('counters')==([n] if n else None)
        img,_,_=ui.render(state,db)
        regions={r['key']: r for r in ui.inspection['regions']}
        assert regions['field:1:4:1']['token']==cards[16]['token']
        assert regions['field:1:4:1']['combat']==cards[16]['combat']
        assert regions['field:0:4:1'].get('counters')==([n] if n else None)
        assert 'counters' not in regions['field:0:4:2']
        assert regions['field:0:8:5']['counters']==[3] and regions['field:1:8:5']['counters']==[2,5]
        if n==12:
            path=ROOT/'build/review'/('tokens-%d.png'%seat)
            path.parent.mkdir(parents=True,exist_ok=True)
            img.crop((308,52,1080,590)).save(path)
    core.stale=True
    assert all('counters' not in c for c in refresh().values())
    players[1]['mzone'][1]=(0,0,0)
    assert 16 not in refresh() and 16 not in ui.details


if __name__=='__main__':
    for seat in (0,1):
        with tempfile.TemporaryDirectory() as tmp:
            test(seat,Path(tmp))
    print('通过：无衍生物卡表、补充规则、同名不同数值、指示物变化与清零、双方场地、守备和离场。')
