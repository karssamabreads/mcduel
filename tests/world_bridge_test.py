"""Run with Python + Pillow. Uses original packs and UI; simulates Windows core messages only."""
import io
import json
from pathlib import Path
import queue
import shutil
import struct
import subprocess
import sys
import tempfile
import threading
import zipfile

ROOT = Path(__file__).resolve().parents[1]
ASSETS = ROOT / 'src/main/resources'
PACKS = ROOT / 'original/MCDUEL-工程文件/backups/closeup-pack-stage'


def child():
    sys.path.insert(0, str(Path.cwd()))
    import host_pvp
    import render
    import world_bridge
    import ocg_protocol as proto
    font = next((ROOT/'build/review/font').rglob('*.tt[fc]'), '/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf')
    render._font_path = lambda name: str(font)
    class Stub:
        def __init__(self, root, deck0, deck1, *args, **kwargs):
            import botcore, cardpack
            self.opening=True
            self.flipped=False
            self.duel,self.dll=1,self
            self.xyz=89631139 if sys.argv[1].endswith('sample20') else 63767246
            assert (deck0,deck1)==(('Seat1','Seat0') if sys.argv[1].endswith('sample20') else ('Seat0','Seat1'))
            decks=[botcore.parse_ydk(cardpack._resolve_deck_path(root,s)) for s in (deck0,deck1)]
            assert decks[0]['main']!=decks[1]['main']
            assert all(40<=len(d['main'])<=60 and len(d['extra'])<=15 for d in decks)
        def preload_script(self,duel,script):
            return script==b'script/mcduel_pendulum.lua'
        def query_card(self,duel,owner,loc,seq,flags,buf,cache):
            import ctypes
            if flags==0xa0003:
                assert loc in (4,8)
                if loc==8:
                    assert seq==1 or (not owner and seq in (0,4))
                    code=63356631 if owner or seq==4 else 18144506
                elif seq==2:
                    code=77723643 if owner else 51023024
                else:
                    assert not owner and not seq
                    code=self.xyz
                pos=(5 if loc==8 else 1)<<24 | seq<<16 | loc<<8 | owner
                vals=[code,pos,0,int(loc==4 and not seq and not self.flipped)]
            elif flags in (0x31b,0xfdb):
                assert loc==4
                if seq==2:
                    code=77723643 if owner else 51023024
                    vals=[code,0x01020400+owner,0x21,4,1900 if owner else 1500,0 if owner else 2400]
                else:
                    assert not owner and not seq
                    vals=[self.xyz,0x01000400,0x21,7,2500,2100]
                if flags==0xfdb:
                    vals=vals[:4]+[1,2]+vals[4:]*2
            elif flags==3 and loc==4:
                assert not owner and not seq
                vals=[self.xyz,0x01000400]
            elif loc==4:
                assert flags==0x10000
                vals=[2,89631139,38517737]
            else:
                assert flags==3
                if loc==16: code,pos=(6853254 if owner else 38120068),1
                if loc==32: code,pos=[(39701395,5),(55144522,8)][seq]
                if loc==64: code,pos=(6853254,1) if seq==0 else (41620959,10)
                vals=[code,(pos<<24)|(seq<<16)|(loc<<8)|owner]
            data=struct.pack('<%dI'%(len(vals)+2),8+4*len(vals),flags,*vals)
            ctypes.memmove(buf,data,len(data))
            return len(data)
        def snapshot(self, hand_players):
            def player(owner):
                counts=[35,5,0,0,15,0] if self.opening else ([35,5,1,0,14,0] if owner else [34,5,1,0,15,0])
                # Empty slot -> direct spell; set trap -> face-up trap. The adjacent set stays private.
                source = (1,0x5)
                if owner and not self.flipped: source = (1,0xA)
                if not owner and self.opening: source = (0,0)
                if owner: counts[3]=2
                return dict(lp=8000, counts=counts, hand_codes=[46986414 if owner else 74677422]*5,
                            mzone=[(1,8 if owner else 1,0 if owner else 2)]+[(0,0,0)]*6,
                            szone=[(0,0),source,(1,0xA)]+[(0,0)]*5,
                            mzone_codes=[46986414 if owner else self.xyz]+[None]*6,
                            szone_codes=[None,63356631 if owner else 18144506,83764718]+[None]*5,
                            grave_top=None if self.opening else (6853254 if owner else 38120068), removed_top=None)
            players=[player(0),player(1)]
            if self.xyz==63767246 and getattr(self,'query',0) in (3,4):
                for col,code in [(0,18144506),(4,63356631)]:
                    players[0]['szone'][col]=(1,1)
                    players[0]['szone_codes'][col]=code
            if self.xyz==63767246 and self.flipped:
                for p,code in zip(players,(51023024,77723643)):
                    p['mzone'][2]=(1,1,0)
                    p['mzone_codes'][2]=code
            return dict(rule=5,players=players,chain=[])
        def respond(self, response, label):
            expected={1:('int',-1),2:('int',0),3:('int',1),4:('bytes',bytes([1,0]))}
            assert response == expected[self.query], (self.query,response)
            self.query += 1
        def process(self):
            if not hasattr(self,'query'):
                self.query=1
            if self.query<=2:
                kind=proto.SELECT_CHAIN if self.query==1 else proto.SELECT_EFFECTYN
                return 0,[dict(type=kind, name=proto.NAMES[kind], player=0, code=self.xyz,
                               location=0x01000400, description=0, chains=[(0,0,self.xyz,0x01000400,0)])]
            if self.xyz==63767246:
                def msg(t,**kw): return dict(type=t,name=proto.NAMES[t],player=0,**kw)
                if self.query==3:
                    self.opening=False
                    return 0,[msg(proto.HINT,hint_type=9,description=v) for v in (0x50441000,0x5044340c)]+[
                        msg(proto.SELECT_IDLECMD,summon=[],sp_summon=[(18144506,0,8,0)],reposition=[],
                            monster_set=[],spell_set=[],chains=[],to_bp=True,to_ep=True,can_shuffle=False)]
                if self.query==4:
                    return 0,[msg(proto.SELECT_CARD,min=1,max=1,cancelable=1,cards=[(51023024,0x02000200)])]
                if self.query==5:
                    self.query=6
                    # Two automatic positions in a single batch, in reverse slot order.
                    batch=[]
                    for loc in (0x04050400,0x01010400):
                        batch.extend([msg(proto.MOVE,code=51023024,to=loc,reason=0x10,**{'from':0x02000200}),
                                      msg(proto.SPSUMMONING,code=51023024,location=loc)])
                    return 0,batch+[msg(proto.SPSUMMONED),msg(proto.HINT,hint_type=9,description=0x50450022)]
            return 0,self.messages()
        def messages(self):
            self.opening=False
            def m(t,**values): return dict(type=t,name=proto.NAMES[t],**values)
            yield m(proto.NEW_TURN,turn_player=0)
            for phase in (1,2,4,8,16,32,64,128,256,512):
                yield m(proto.NEW_PHASE,phase=phase)
            yield m(proto.SET,code=46986414,location=0x08000401)
            yield m(proto.CHAINING,code=18144506,location=0x05010800,trig_controller=0,chain_count=1)
            yield m(proto.CHAINED,chain_count=1)
            self.flipped=True
            yield m(proto.CHAINING,code=63356631,location=0x05010801,trig_controller=1,chain_count=2)
            if self.xyz==63767246:
                yield m(proto.BECOME_TARGET,locations=[0x01000400,0x01001001])
                yield m(proto.BECOME_TARGET,locations=[0x01001001,0x08000401])
            yield m(proto.CHAINED,chain_count=2)
            yield from [m(proto.CHAIN_SOLVING,chain_count=2),m(proto.CHAIN_SOLVED,chain_count=2),
                      m(proto.CHAIN_SOLVING,chain_count=1)]
            if self.xyz==63767246:
                # A selection, confirmation or draw must not produce another reveal.
                for code,dst in [(3717252,0x02000200),(3717252,0x02010200),(18144506,0x0a020800),
                                 (30328508,0x01001000),(4939890,0x01004000),(37445295,0x01002000),
                                 (46986414,0x08012000)]:
                    yield m(proto.MOVE,code=code,reason=0x40,to=dst,**{'from':0x021a0100})
                yield m(proto.CONFIRM_CARDS,player=1,skip_panel=0,cards=[(3717252,0,2,0)])
            yield m(proto.CHAIN_SOLVED,chain_count=1)
            yield m(proto.CHAIN_END)
            if self.xyz==63767246:
                for i, code in enumerate((3717252,77723643,30328508,4939890,37445295)):
                    yield m(proto.MOVE,code=code,reason=0x40048,to=0x01001000+(i<<16),**{'from':0x02000200})
                yield m(proto.SPSUMMONING,code=84433295,location=0x01020400)
                yield m(proto.SPSUMMONED)
                for i in range(2):
                    yield m(proto.MOVE,code=89631139,reason=0,to=0x0003c001+(i<<24),**{'from':0x01010401+(i<<16)})
                yield m(proto.MOVE,code=63767246,reason=0x10,to=0x04050401,**{'from':0x02034001})
                yield m(proto.SPSUMMONING,code=63767246,location=0x04050401)
                yield m(proto.SPSUMMONED)
                yield m(proto.ATTACK,attacker=0x01020400,target=0x01020401)
                yield m(proto.DAMAGE_STEP_START)
                # The entire damage step can be delivered before the next query.
                raw=struct.pack('<BIIIBIIIB',proto.BATTLE,0x020400,2500,2400,0,0x020401,1400,0,1)
                yield proto.decode(raw,0)
                yield m(proto.DAMAGE,player=1,amount=1100)
                yield m(proto.DAMAGE_STEP_END)
            else:
                yield m(proto.ATTACK,attacker=0x01000400,target=0x08000401)
                yield m(proto.DAMAGE,player=1,amount=300)
            yield m(proto.WIN,winner=0,reason=1)
        def end(self): pass
    # Check an actionable pile, a monster with actions and the same zones for
    # the waiting player, without responding to a prompt in the actual game.
    import duel_ui, game
    render_real=duel_ui.DuelUI.render
    def check_idle(ui, state, db, *args, **kwargs):
        if not getattr(ui,'tested_idle',False) and state.human==0:
            ui.tested_idle=True
            assert game.focus_visible(55144522,1,32,1,state.snapshot,0) is None
            assert game.focus_visible(39701395,1,32,0,state.snapshot,0)==39701395
            assert state.snapshot['players'][1]['removed_top'] is None
            for m2,ep in ((1,1),(0,1),(1,0)):
                battle=host_pvp.build_human_prompt(dict(type=proto.SELECT_BATTLECMD,name='SELECT_BATTLECMD',
                    attackable=[(89631139,0,4,0,1)],chains=[],to_m2=m2,to_ep=ep),state,db,0)
                menu=duel_ui.DuelUI(ui.base,db,ui.timeline)
                img,buttons,_=render_real(menu,state,db,battle)
                routes={b['label']:b['action']['response'] for b in buttons if b['action'].get('type')=='submit'}
                expect={}
                if m2: expect['进入主要阶段2']=('int',2)
                if ep: expect['结束回合']=('int',3)
                assert routes==expect and '结束战斗阶段' not in battle.text,(routes,battle.text)
                assert all(s in battle.text for s in expect)
                assert menu.inspection['menus']['field:0:4:0']['labels']==['攻击（可直攻）']
                if m2 and ep: img.save(ROOT/'build/review/battle-actions.png')
            pick=host_pvp.build_human_prompt(dict(type=proto.SELECT_UNSELECT_CARD,name='SELECT_UNSELECT_CARD',
                    select=[(89631139,0x01001000)],unselect=[],min=0,max=2,finishable=1,cancelable=1),state,db,0)
            assert not pick.cancelable and pick.actions[0]['label']=='完成选择'
            chain=host_pvp.build_human_prompt(dict(type=proto.SELECT_CHAIN,name='SELECT_CHAIN',
                    chains=[(0,0,89631139,0x01000400,0)]),state,db,0)
            _,buttons,_=render_real(menu,state,db,chain)
            assert any(b['label']=='不发动' and b['action'].get('response')==('int',-1) for b in buttons),buttons
            fresh=duel_ui.DuelUI(ui.base,db,ui.timeline)
            fresh.lists=ui.lists
            prompt=game.build_human_prompt(dict(type=proto.SELECT_IDLECMD,summon=[],sp_summon=[(41620959,0,64,1)],
                reposition=[(89631139,0,4,0)],monster_set=[],spell_set=[],chains=[],to_bp=True,to_ep=True,can_shuffle=True),state,db,0)
            img,hits,_=render_real(fresh,state,db,prompt)
            regions={r['key']:r for r in fresh.inspection['regions']}
            assert regions['extra']['busy'] and regions['field:0:4:0']['busy'] and not regions['opp_grave']['busy']
            folder=ROOT/'build/review';folder.mkdir(parents=True,exist_ok=True)
            if not sys.argv[1].endswith('sample20'):
                (folder/'idle.png').write_bytes(fresh.encode(img,False))
            assert regions['field:0:4:0']['w']==72 and regions['field:1:4:0']['w']==104
            assert not regions['field:1:4:0']['code']
            cell=state.snapshot['players'][0]['mzone']
            old=cell[0]
            cell[0]=(1,4,2)
            img,hits,_=render_real(fresh,state,db,prompt)
            r=next(r for r in fresh.inspection['regions'] if r['key']=='field:0:4:0')
            assert (r['x'],r['w'],r['h'],r['busy'])==(394,104,72,True)
            if not sys.argv[1].endswith('sample20'): img.save(folder/'defense.png')
            cell[0]=old
            img,hits,_=render_real(fresh,state,db,prompt)
            assert next(r for r in fresh.inspection['regions'] if r['key']=='field:0:4:0')['w']==72
            action=next(h['action'] for h in hits if h.get('action',{}).get('key')=='extra')
            fresh.apply(action,prompt)
            img,hits,_=render_real(fresh,state,db,prompt)
            assert any(r['key']=='extra' and r['w']>100 for r in fresh.inspection['regions'])
            assert any(h['action']['type']=='open_selector' for h in hits)
        return render_real(ui,state,db,*args,**kwargs)
    duel_ui.DuelUI.render=check_idle
    host_pvp.DuelEngine=Stub
    sys.argv=sys.argv[1:]
    world_bridge.main()


def run():
    from PIL import Image
    with tempfile.TemporaryDirectory() as td:
        with zipfile.ZipFile(ASSETS/'assets/mcduel/runtime/mcduel-runtime.zip') as z:
            for n in z.namelist():
                if '/_pydeps/' not in n and ('/sidecar/' in n or '/ygopro/' in n) and not n.endswith('.dll'):
                    z.extract(n, td)
        folder=Path(td)/'mcduel-runtime/sidecar'
        for file in ('world_bridge.py', 'duel_ui.py', 'token_rules.py', 'tokens.json'):
            shutil.copy(ASSETS/'mcduel'/file,folder)
        shutil.copy(ASSETS/'assets/mcduel/textures/arena/token.png',folder)
        sys.path.insert(0,str(folder))
        import world_bridge as bridge
        import duel_ui
        from PIL import ImageChops
        def verify_hover():
            ui=duel_ui.DuelUI.__new__(duel_ui.DuelUI)
            base=Image.open(ROOT/'build/review/seat0-C1.png').convert('RGB')
            other=Image.open(ROOT/'build/review/seat0-C2.png').convert('RGB')
            anchor=ui.encode(base,False)
            for changed in (True, False):
                target=base.copy()
                if changed:
                    for rect in ((8,40,301,711),(516,470,631,589),(1099,356,1212,424)):
                        target.paste(other.crop(rect),rect)
                delta=ui.encode(target,True)
                assert delta[:4]==b'MCD1' and len(delta)<len(anchor)
                if changed:
                    (ROOT/'build/review/hover.mcd').write_bytes(delta)
                    target.save(ROOT/'build/review/hover.png')
                copy=Image.open(io.BytesIO(anchor)).convert('RGB')
                off=4
                while off<len(delta):
                    x,y,length=struct.unpack_from('>HHI',delta,off)
                    off+=8
                    copy.paste(Image.open(io.BytesIO(delta[off:off+length])),(x,y))
                    off+=length
                assert ImageChops.difference(target,copy).getbbox() is None
                print('hover bytes',len(delta),'vs',len(anchor),'full frame; exact match')
        # Moving a card in/out can change the top even at the same count.
        player=dict(counts=[35,5,2,0,14,0],deck_top=91,extra_top=92,removed_top=93)
        for count,top,expected in [(2,17,17),(2,18,18),(1,17,17),(0,17,0),(1,None,0),(1,99,0)]:
            player['counts'][2]=count
            player['grave_top']=top
            assert bridge.piles([player],{17,18,91,92,93})==[dict(deck=35,extra=14,grave=count,graveTop=expected)]
        assert duel_ui.location(dict(src=23,owner=1,zone=0),0)==(782,62)
        assert duel_ui.location(dict(src=23,owner=1,zone=0),1)==(534,478)
        assert duel_ui.location(dict(src=5,owner=0,zone=0),1)==(782,270)
        for loc in (0x08000400,0x02000801,0x01000201,0x01000101,0x01004000,0x01002000,0x00000400):
            assert bridge.event(dict(name='CHAINING',code=17,location=loc),{17})['code']==0
        assert bridge.event(dict(name='DRAW',codes=[17]),{17}) is None
        def move(dst, src=0x02030101, reason=0x40, code=17):
            return bridge.deck_move(dict(name='MOVE', code=code, reason=reason, to=dst, **{'from':src}), {17})
        for dst, route in [(0x02000201,'HAND'),(0x08000401,'SET'),(0x0a040801,'SET'),(0x05010801,'PLACE'),
                           (0x01001001,'GRAVE'),(0x01004001,'EXTRA'),(0x01002001,'BANISH')]:
            assert move(dst)==dict(owner=1, recipient=1, route=route, code=17)
        assert move(0x08002001)==dict(owner=1, recipient=1, route='HIDDEN_BANISH', code=0)
        assert move(0x01001000,reason=0x80)['recipient']==0
        for src in (0,0x02010201,0x08010401,0x01001001,0x01002001,0x01004001,0x01000102):
            assert move(0x0a000801,src=src) is None
        for reason in (0,0x400,0x2000000,0x2000040):
            assert move(0x02000201,reason=reason) is None
        for dst in (0,0x01000101,0x01000401,0x08070801+0x10000,0x08000402):
            assert move(dst) is None
        for name in ('DRAW','SELECT_CARD','CONFIRM_CARDS','DECK_TOP','SET','SHUFFLE_HAND'):
            assert bridge.deck_move(dict(name=name,code=17),{17}) is None
        assert move(0x01001000,code=22) is None
        for n in (0,1,4,5,12,60):
            cards=[move(0x01001001)]*n
            pages=list(bridge.deck_pages(cards))
            assert len(pages)==(n+3)//4 and [c for p in pages for c in p['reveal']['cards']]==cards
        print('PASS: deck routes, paged groups, masked banish, no draws, candidates, hand sets or unrelated moves')
        assert bridge.event(dict(name='CHAINING',code=17,location=0x01000400),{17})['code']==17
        assert bridge.event(dict(name='CHAINING',code=17,location=0x01000400),{22})['code']==0
        assert bridge.event(dict(name='SET',code=17,location=0x01000400),{17})['code']==0
        trigger=dict(name='CHAINING',code=17,location=0x01001001,trig_controller=1,
                     trig_location=8,trig_sequence=2,chain_count=1)
        assert bridge.event(trigger,{17})['src']==24
        trigger['location']=0x01000201
        hidden=bridge.event(trigger,{17})
        assert hidden['src']==-1 and hidden['code']==0
        db={17:{'type':0x41},22:{'type':0x21}}
        for n in (2,3,5,12):
            track=bridge.MaterialSummon()
            def feed(name,**kw): return track.apply(dict(name=name,**kw),{17,22},db)
            for _ in range(n-1):
                assert feed('MOVE',code=22,reason=0x40048,to=0x01001001,**{'from':0x02000201}) is None
            feed('MOVE',code=22,reason=0x40008,to=0x08002001,**{'from':0x02000201})
            feed('MOVE',code=22,reason=0x8,to=0x01001001,**{'from':0x02000201})
            assert feed('SPSUMMONING',location=0x04030401,code=17) is None
            assert feed('SPSUMMONED')==dict(kind='FUSION',src=18,dst=-1,code=17,count=n,materials=[22]*(n-1)+[0])
            assert feed('SPSUMMONED') is None
            assert feed('SPSUMMONING',location=0x01000401,code=17)['kind']=='SPSUMMONING'
            feed('MOVE',code=22,reason=0x40008,to=0x01001000,**{'from':0x01000400})
            feed('SPSUMMONING',location=0x01000401,code=17)
            feed('CHAINING',chain_count=1)
            assert feed('SPSUMMONED') is None
        print('PASS: 2/3/5/12 fusion materials, repeats, private backs, non-fusion and cancelled summon')
        db[33]={'type':0x800021}
        def overlay(src=0x01010401, dst=0x0003c001, reason=0, code=22):
            return track.apply({'name':'MOVE', 'from':src, 'to':dst, 'code':code, 'reason':reason},set(db),db)
        def start(code=33, loc=0x04050401):
            return track.apply(dict(name='SPSUMMONING',code=code,location=loc),set(db),db)
        for n in (1,2,3,5,12):
            track=bridge.MaterialSummon()
            overlay(src=0x00018401)  # existing stack transferred with the previous monster
            for i in range(n):
                overlay(dst=0x0003c001+(i<<24))
            overlay(src=0x02000201, dst=0x0103c001)  # private material, index 1 is not POS_FACEUP
            overlay(src=0x02034001, dst=0x04050401, code=33)
            assert start() is None
            assert feed('SPSUMMONED')==dict(kind='XYZ',src=20,dst=-1,code=33,count=n+1,materials=[22]*n+[0])
            assert feed('SPSUMMONED') is None
        for target in (0x00038001,0x00058401):
            overlay(dst=target,reason=0x200008)
            assert start() is None and feed('SPSUMMONED')['materials']==[22]
        for mode in ('revive','refill','other','wrong_owner','different_target','hidden','expired','negated'):
            if mode!='revive': overlay(dst=0x00058401 if mode=='refill' else 0x0003c001)
            if mode=='expired': feed('CHAIN_END')
            if mode=='different_target': overlay(src=0x02044001,dst=0x04050401,code=33)
            if mode=='revive': overlay(src=0x01001001,dst=0x04050401,code=33)
            item=start(22 if mode=='other' else 33,0x01040400 if mode=='wrong_owner' else 0x08050401 if mode=='hidden' else 0x04050401)
            if mode=='negated':
                assert item is None
                feed('CHAINING',chain_count=1)
            else:
                assert item['kind']=='SPSUMMONING', mode
            assert feed('SPSUMMONED') is None
        print('PASS: XYZ, transfers, repeated materials, privacy, cancellations, wrong targets, revival and refill')
        timeline=bridge.Chain()
        timeline.apply(hidden,trigger,None)
        def observe(name,**data):
            return list(timeline.observe(dict(name=name,**data),None,{17,22}))
        original_query=bridge.query_card
        bridge.query_card=lambda engine,buf,owner,zone,seq,flags: (17,owner | zone<<8 | seq<<16 | 1<<24)
        try:
            for name in ('SELECT_CARD','RANDOM_SELECTED','CARD_TARGET','ATTACK'):
                assert not observe(name,locations=[0x01041000])
            assert not observe('BECOME_TARGET',locations=[0x01021000,0x01011000,0x01021000,0x01000400])
            assert not observe('BECOME_TARGET',locations=[0x08002001,0x02000201,0x02000100,0x02004000])
            pages=observe('CHAINED',chain_count=1)
            assert [p['code'] for p in pages]==[17,17,17,0,0,0,0]
            assert not observe('CHAINED',chain_count=1)
            assert not observe('MOVE',**{'from':0x01000400,'to':0x01031000})
            assert not observe('MOVE',**{'from':0x01011000,'to':0x01000400})
            assert all(t['slot']==-1 for t in timeline.snapshot(world=True)[0]['targets'])
            assert all(set(t)=={'slot','zone','owner'} for t in timeline.snapshot(world=True)[0]['targets'])
        finally:
            bridge.query_card=original_query
        assert timeline.snapshot()[0]['detail']==''
        for kind in ('CHAIN_NEGATED','CHAIN_SOLVING','CHAIN_SOLVED'):
            assert timeline.apply(dict(kind=kind,count=1),{},None)>0
            assert timeline.snapshot()[0]['status']=='negated'
        timeline.apply(dict(kind='CHAIN_END',count=0),{},None)
        assert not timeline.links
        deck_dir=folder.parent/'ygopro/deck'
        sample=json.loads((PACKS/'sample20/mcduel-cards/cards.json').read_text())['cards']
        main=[c['id'] for c in sample if not c['type'] & 0x4802040]
        extra=[c['id'] for c in sample if c['type'] & 0x4802040]
        for case in ('empty','sample20','baseline','custom','misplaced','short'):
            pack='sample20' if case in ('custom','misplaced','short') else case
            if case in ('custom','misplaced','short'):
                for i in range(2):
                    cards=(main[:14]*3)[i:i+40]
                    if case=='misplaced': cards[0]=extra[0]
                    if case=='short': cards.pop()
                    lines=['#main',*map(str,cards),'#extra',*map(str,extra[:i]),'!side',str(main[-1])]
                    (deck_dir/f'Seat{i}.ydk').write_text('\n'.join(lines)+'\n')
            else:
                deck_dir.mkdir(parents=True,exist_ok=True)
                pool=json.loads((PACKS/'baseline/mcduel-cards/cards.json').read_text())['cards']
                ids=[c['id'] for c in pool if not c['type'] & 0x4802040]
                ex=[c['id'] for c in pool if c['type'] & 0x4802040]
                for i in range(2):
                    lines=['#main',*map(str,ids[i*12:i*12+40]),'#extra',*map(str,ex[i*8:i*8+8]),'!side']
                    (deck_dir/f'Seat{i}.ydk').write_text('\n'.join(lines)+'\n')
            cmd=[sys.executable,'-u',str(Path(__file__).resolve()),'child',str(PACKS/pack),str(folder/'logs')]
            log=Path(td)/'host.log'
            with log.open('wb') as err, subprocess.Popen(cmd,stdin=subprocess.PIPE,stdout=subprocess.PIPE,stderr=err,cwd=folder) as proc:
                try:
                    packets=queue.Queue()
                    def read(stream):
                        while header:=stream.read(5):
                            kind,size=struct.unpack('>BI',header)
                            packets.put((kind,stream.read(size)))
                        packets.put((-1,b''))
                    threading.Thread(target=read,args=(proc.stdout,),daemon=True).start()
                    kind,data=packets.get(timeout=20)
                    if case not in ('baseline','custom'):
                        assert kind==3,(kind,log.read_text()[-700:]); print(case,'blocked as expected'); continue
                    assert kind==4,(kind,data,log.read_text()[-700:])
                    required=json.loads(data)
                    if case=='baseline': assert len(required)==68
                    else: assert set(required)==set(main[:14]+extra[:1]) and main[-1] not in required
                    proc.stdin.write(b'0 TIMING 0 0 0\n')
                    proc.stdin.write(b'START 1\n' if case=='custom' else b'START 0\n');proc.stdin.flush()
                    last={}; frames=[]; opening=[]; private={}; pendulum=[]; picked=False
                    for _ in range(75):
                        kind,data=packets.get(timeout=20)
                        if kind in (0,1):
                            assert Image.open(io.BytesIO(data)).size==(1280,720)
                            if not frames:
                                opening.append(kind)
                                if case=='baseline':
                                    assert len(data)>65536
                                    preview=ROOT/'build/review'
                                    preview.mkdir(parents=True,exist_ok=True)
                                    (preview/f'open-{kind}.png').write_bytes(data)
                            last[kind]=data
                            off=data.index(b'mcDu')
                            size=struct.unpack_from('>I',data,off-4)[0]
                            view=json.loads(data[off+4:off+4+size]); zones=view['zones']
                            assert view['seat']==kind
                            if case=='baseline' and kind==0:
                                action=view['menus'].get('field:0:8:0')
                                if action:
                                    assert action['labels']==['灵摆召唤'] and not pendulum
                                    proc.stdin.write(('0 CLICK -%d %d 0\n'%(view['menuSerial'],action['start'])).encode())
                                    proc.stdin.flush()
                                if not picked and any(r['key']=='ov:0' for r in view['regions']):
                                    assert pendulum==['PENDULUM_OPEN']
                                    proc.stdin.write(b'0 CLICK 360 140 0\n');proc.stdin.flush();picked=True
                            private[kind]={r['key']:r.get('combat') for r in view['regions']}
                            if zones:
                                assert 'deck' not in zones and 'opp_deck' not in zones
                                assert zones['field:0:4:0']==[89631139,38517737]
                                assert zones['opp_extra']==[6853254] and zones['extra'][0]==-41620959
                                if kind==0:
                                    assert zones['opp_removed']==[0,39701395] and b'55144522' not in data[off+4:off+4+size]
                                else:
                                    assert zones['removed']==[-55144522,39701395]
                                if frames and (len(frames)>1 or zones['grave']):
                                    assert zones['grave']==[6853254 if kind else 38120068]
                                    assert zones['opp_grave']==[38120068 if kind else 6853254]
                        elif kind==2:
                            assert b'46986414' not in data and b'74677422' not in data
                            state=json.loads(data); frames.append(state)
                            public=state['zones']
                            assert b'55144522' not in data and b'41620959' not in data
                            assert public[1]['removed']==[39701395] and public[1]['extra']==[6853254]
                            assert public[0]['materials'][0]==[38517737,89631139]
                            if len(frames)>1:
                                assert public[0]['grave']==[38120068] and public[1]['grave']==[6853254]
                            assert opening==[0,1], 'each seat should receive only its real board, not the demo splash'
                            if len(frames)==1:
                                assert state['piles']==[dict(deck=35,extra=15,grave=0,graveTop=0)]*2
                            else:
                                assert state['piles']==[dict(deck=34,extra=15,grave=1,graveTop=38120068),
                                                        dict(deck=35,extra=14,grave=1,graveTop=6853254)]
                            slots={card['slot']:card for card in state['cards']}
                            assert slots[0]['code']==(63767246 if case=='baseline' else 89631139) and slots[15]['code']==0 and slots[15]['hidden']
                            if case=='baseline' and 2 in slots:
                                pair=[slots[i]['combat'] for i in (2,17)]
                                attacks=[s['attack'] for s in pair]
                                if state['winner']==-1:
                                    for seat in (0,1):
                                        assert [private[seat].get('field:%d:4:2'%p) for p in range(2)]==pair
                                if attacks==[2500,1400]:
                                    assert [s['defense'] for s in pair]==[2400,0]
                                    assert not state['events'] and state['winner']==-1
                                    (ROOT/'build/review/battle-stats.png').write_bytes(last[0])
                                else: assert attacks==[1500,1900],attacks
                            assert b'83764718' not in data
                            assert all(slots[s]['hidden'] and slots[s]['code']==0 for s in (9,24))
                            for event in state['events']:
                                if event['kind'].startswith('PENDULUM'):
                                    assert state['gate']==0 and event['kind'] in ('PENDULUM_OPEN','PENDULUM_DROP')
                                    if event['kind']=='PENDULUM_OPEN':
                                        assert event['materials']==[] and len(event['pendulum']['pillars'])==2
                                    else:
                                        assert picked and event['src']==(5 if len(pendulum)==1 else 1)
                                        assert event['src'] not in slots and event['pendulum']['defense']==(len(pendulum)==1)
                                        if len(pendulum)==2: assert slots[5]['code']==51023024 and slots[5]['defense']
                                    pendulum.append(event['kind'])
                            assert bool(slots[0].get('disabled')) == slots[23]['hidden']
                            if len(frames)==1:
                                assert 8 not in slots and slots[23]['hidden'] and slots[23]['code']==0
                            if case=='baseline' and state['links']:
                                top=state['links'][0]
                                if top['number']==1 and top['status']=='pending':
                                    assert slots[23]['hidden'] and b'63356631' not in data
                                for link in state['links']:
                                    src,code={1:(8,18144506),2:(23,63356631)}[link['number']]
                                    assert slots[src]==dict(slot=src,code=code,hidden=False,defense=False), slots[src]
                                    assert (link['src'],link['code'])==(src,code), link
                                for e in state['events']:
                                    if e['kind']=='CHAINING': assert e['code']==slots[e['src']]['code']
                            if case=='baseline' and state['events'] and state['events'][-1]['kind']=='TARGET':
                                idx=state['events'][-1]['reveal']['number']
                                for viewer in (0,1):
                                    (ROOT/'build/review'/f'target-{idx}-{viewer}.png').write_bytes(last[viewer])
                            if case=='baseline' and state['links'] and state['links'][0]['status']=='solving':
                                top=state['links'][0]
                                assert top['detail'] and top['src']==(23 if top['number']==2 else 8)
                                preview=ROOT/'build/review'
                                preview.mkdir(parents=True,exist_ok=True)
                                for viewer in (0,1):
                                    (preview/('seat%d-C%d.png'%(viewer,top['number']))).write_bytes(last[viewer])
                            if state['winner']==0: break
                        else: raise AssertionError((kind,data,log.read_text()[-1400:]))
                    assert len(frames)>=2 and frames[-1]['winner']==0 and last[0]!=last[1]
                    assert [e['count'] for f in frames for e in f['events'] if e['kind']=='PHASE']==[1,2,3,4,5,6]
                    assert pendulum==(['PENDULUM_OPEN','PENDULUM_DROP','PENDULUM_DROP'] if case=='baseline' else [])
                    assert frames[-1]['gate'] is None
                    assert [e['kind'] for f in frames for e in f['events'] if e['kind']!='PHASE']==[
                        *pendulum,'SET','CHAINING','CHAINING',*(['TARGET']*3 if case=='baseline' else []),'CHAIN_SOLVING','CHAIN_SOLVED',
                        'CHAIN_SOLVING',*(['DECK_REVEAL']*2 if case=='baseline' else []),'CHAIN_SOLVED','CHAIN_END',
                        *(['FUSION','XYZ'] if case=='baseline' else []),'ATTACK','DAMAGE']
                    shows=[f for f in frames if any(e['kind']=='DECK_REVEAL' for e in f['events'])]
                    if case=='baseline':
                        pages=[f['events'][-1]['reveal'] for f in shows]
                        assert [(p['number'],p['total']) for p in pages]==[(1,2),(2,2)]
                        assert [(c['route'],c['code']) for p in pages for c in p['cards']]==[
                            ('HAND',3717252),('HAND',3717252),('SET',18144506),('GRAVE',30328508),
                            ('EXTRA',4939890),('BANISH',37445295),('HIDDEN_BANISH',0)]
                        assert all(f['links'][0]['status']=='solving' for f in shows)
                        (ROOT/'build/review/reveals.json').write_text(json.dumps(shows))
                        assert [next(c['combat']['attack'] for c in f['cards'] if c['slot']==2) for f in frames[-3:]]==[1500,2500,1500]
                        assert frames[-4]['events'][-1]==dict(kind='XYZ',src=20,dst=-1,count=2,code=63767246,
                                                             materials=[89631139,89631139])
                        assert frames[-5]['events'][-1]==dict(kind='FUSION',src=2,dst=-1,count=5,code=84433295,
                                                             materials=[3717252,77723643,30328508,4939890,37445295])
                    targets=[f for f in frames if any(e['kind']=='TARGET' for e in f['events'])]
                    if case=='baseline':
                        pages=[f['events'][-1]['reveal'] for f in targets]
                        assert [(p['number'],p['total'],p['chainNumber']) for p in pages]==[(1,3,2),(2,3,2),(3,3,2)]
                        assert [(p['targetSlot'],p['cards'][0]['code']) for p in pages]==[(0,63767246),(-1,6853254),(15,0)]
                        assert [len(f['links'][0]['targets']) for f in targets]==[1,2,3]
                        assert all('targets' not in link for f in frames for link in f['links'] if link['number']==1)
                        (ROOT/'build/review/targets.json').write_text(json.dumps(targets))
                    assert [[(v['number'],v['status']) for v in f['links']] for f in frames if f['links'] and f not in shows+targets]==[
                        [(1,'pending')],[(2,'pending'),(1,'pending')],
                        [(2,'solving'),(1,'pending')],[(2,'done'),(1,'pending')],
                        [(1,'solving')],[(1,'done')]]
                    assert not frames[-1]['links']
                    start=2 if case=='baseline' else 0
                    attack=frames[-3 if start else -2]
                    assert attack['winner']==-1 and attack['events'][-1]==dict(kind='ATTACK',src=start,dst=15+start,code=0,count=0)
                    assert frames[-1]['events'][0]['kind']=='DAMAGE'
                    assert bridge.event(dict(name='ATTACK',attacker=0x01050401,target=0),set())['dst']==-1
                    if case=='baseline': verify_hover()
                    print('PASS:',case,len(required),'required IDs, two distinct seat images, public board, hidden data, events and win')
                finally:
                    proc.kill(); proc.wait()


if __name__=='__main__':
    child() if len(sys.argv)>1 else run()
