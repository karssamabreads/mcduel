"""Exercise the packaged seat overlay against the original prompt builder and renderer."""
import sys
from functools import lru_cache
from pathlib import Path
from PIL import ImageFont

ROOT = Path(__file__).resolve().parents[1]
sys.path[:0] = [str(ROOT/'src/main/resources/mcduel'),
                str(ROOT/'original/MCDUEL-工程文件/prototype/mcduel-host')]
from duel_ui import DuelUI
from world_bridge import Chain, optional_pass
import game
import ocg_protocol as proto
from render import Renderer


def scene(seat=0, font='DejaVuSans.ttf'):
    db = game.CardDB(str(ROOT))
    for code, name in [(101, '调弦者'), (202, '风行者'), (303, '守卫')]:
        db.cards[code] = dict(db.get(code), name=name, level=2, type=0x1021 if code == 101 else 0x21,
                              atk=1300, desc='界面选择测试')
    base = Renderer(str(ROOT))
    base.font = lru_cache(None)(lambda size, bold=False: ImageFont.truetype(font, size))
    state = game.GameState(human=seat, bot=1-seat, pvp=True)
    state.snapshot = base._empty_snapshot()
    for p in state.snapshot['players']:
        p.update(mzone=[(1,1,0),(1,4,0),(1,8,0),(1,1,0)]+[(0,0,0)]*3,
                 mzone_codes=[101,101,101,202,None,None,None], hand_codes=[202],
                 counts=[20,1,2,1,5,0], grave_top=303, removed_top=303)
    ui = DuelUI(base, db, Chain())
    ui.lists = {'grave':[303,101], 'removed':[303], 'extra':[-101]}
    return state, db, ui


def prompt(state, db, typ, **data):
    return game.build_human_prompt(dict(type=typ, **data), state, db, human=state.human)


def trigger_tests():
    for seat in (0, 1):
        state, db, ui = scene(seat)
        for zone,key,code in [(16,'grave',101), (2,'hand:0',202), (4,'field:%d:4:0'%seat,101),
                              (32,'removed',303), (64,'extra',101)]:
            pr = prompt(state,db,proto.SELECT_EFFECTYN, name='SELECT_EFFECTYN', code=code,
                        description=0, location=seat+(zone<<8))
            ui.on_new_prompt(pr)
            _, hits, _ = ui.render(state,db,pr)
            view = ui.inspection
            assert pr.kind == 'effectyn' and optional_pass(pr) == ('int',0)
            pile = zone in (16,32,64)
            assert view['menus'][key]['labels'] == (['查看列表','发动效果'] if pile else ['发动效果','不发动'])
            r = next(r for r in view['regions'] if r['key']==key)
            assert r['busy'] and r['code']==code
            assert any(h['label']=='不发动' and h['action']['response']==('int',0) for h in hits)
            serial = view['menuSerial']
            ui.on_move(r['x']+4, r['y']+4)
            ui.render(state,db,pr)
            assert ui.inspection['menuSerial']==serial
            if pile:
                assert ui.apply(ui.menu_hit(pr,serial,1)['action'],pr)
                _,hits,_ = ui.render(state,db,pr)
                assert [r['code'] for r in ui.inspection['regions']]==[code]
                yes = next(h['action'] for h in hits if h['kind']=='option')
                assert any(h['label']=='不发动' and h['action']['response']==('int',0) for h in hits)
            else:
                yes = ui.menu_hit(pr,serial,0)['action']
                assert ui.menu_hit(pr,serial,1)['action']['response']==('int',0)
            assert yes['type']=='option' and pr.options[yes['index']]['response']==('int',1)
            assert not ui.menu_hit(pr,serial-1,0)
        # A disappearing source must not leave a prompt without any choices.
        for typ in (proto.SELECT_EFFECTYN,proto.SELECT_YESNO):
            pr = prompt(state, db, typ, code=202, description=0, location=seat+0x060400)
            ui.on_new_prompt(pr)
            _,hits,_ = ui.render(state,db,pr)
            assert not ui.inspection['menus'] and not ui.menu_hit(pr,serial,0)
            assert len([h for h in hits if h['action']['type']=='option'])==2
    print('通过：双座位诱发菜单、非顶牌预览、时点、旧菜单失效及无来源回退')


def pile_effect_tests():
    for seat in (0, 1):
        state, db, ui = scene(seat)
        chains = [(101,seat,16,0,0),(202,seat,32,0,0),(101,seat,16,1,0),
                  (101,seat,16,0,0),(303,seat,64,0,0),(202,seat,2,0,0)]
        chains += [(303,seat,16,i,0) for i in range(2,12)]
        pr = prompt(state,db,proto.SELECT_IDLECMD, summon=[], sp_summon=[(101,seat,64,1)],
                    reposition=[], monster_set=[], spell_set=[], chains=chains,
                    to_bp=1, to_ep=1, can_shuffle=0)
        pr.options[1]['effect_text'] = '特殊召唤'
        pr.options[4]['effect_text'] = '回收效果'
        ui.on_new_prompt(pr)
        for key, expected in [('removed',[2]), ('extra',[5]), ('grave',[1,3]+list(range(7,17)))]:
            ui.render(state,db,pr)
            menus = ui.inspection['menus']
            assert menus['hand:0']['labels'] == ['发动效果']
            assert menus[key]['labels'] == ['查看列表','发动效果']+(['特殊召唤'] if key=='extra' else [])
            assert menus[key]['viewRow']==0
            serial = ui.inspection['menuSerial']
            row = menus[key]['start']+1
            assert ui.apply(ui.menu_hit(pr,serial,row)['action'],pr)
            _,hits,_ = ui.render(state,db,pr)
            assert not ui.menu_hit(pr,serial,row)
            assert ui.overlay['indices']==expected
            if key=='grave':
                menu = ui.inspection['menus']['ov:1']
                assert menu['labels']==['效果 1 · 特殊召唤','效果 2 · 回收效果']
                second = ui.menu_hit(pr,ui.inspection['menuSerial'],menu['start']+1)['action']
                assert pr.options[second['index']]['response']==('int',(3<<16)|5)
                assert ui.apply(next(h['action'] for h in hits if h['label']=='下一页'),pr)
                _,hits,_ = ui.render(state,db,pr)
                assert not ui.inspection['menus']
                assert ui.apply(next(h['action'] for h in hits if h['label']=='收起选卡'),pr)
                _,hits,_ = ui.render(state,db,pr)
                assert ui.apply(next(h['action'] for h in hits if h['label']=='继续选卡'),pr)
                _,hits,_ = ui.render(state,db,pr)
                assert ui.sel_page==1
            assert [h['action']['index'] for h in hits if h['kind']=='option']==expected[ui.sel_page*10:]
            assert ui.apply(next(h['action'] for h in hits if h['label']=='返回'),pr)
        for forced in (False,True):
            pr=prompt(state,db,proto.SELECT_CHAIN,chains=[(0,forced,101,seat+0x1000,0)])
            ui.on_new_prompt(pr)
            ui.render(state,db,pr)
            view = ui.inspection
            row = view['menus']['grave']['start']+1
            assert ui.apply(ui.menu_hit(pr,view['menuSerial'],row)['action'],pr)
            _,hits,_ = ui.render(state,db,pr)
            choice = next(h['action'] for h in hits if h['kind']=='option')
            assert choice['type']==('option' if forced else 'chain_confirm')
            assert any(h['action']['type']=='cancel' for h in hits)!=forced
            if not forced:
                assert ui.apply(choice,pr)
                _,hits,_ = ui.render(state,db,pr)
                assert any(h['action']==dict(type='option',index=0) for h in hits)
    print('通过：按区域筛选、同名卡分开、一卡多效果、翻页收起返回、额外召唤和连锁确认')


def tuner_tests():
    state, db, ui = scene()
    for stats in ({}, {0:(101,0x21,2), 3:(202,0x1021,2), 2:(101,0x1021,2)}):
        ui.monster_stats = stats
        ui.render(state, db)
        fields = {r['key']:r for r in ui.inspection['regions']}
        marked = {k for k,r in fields.items() if r.get('tuner') and k.startswith('field:')}
        expected = {'field:0:4:1','field:1:4:0','field:1:4:1', 'field:0:4:3' if stats else 'field:0:4:0'}
        assert marked == expected, marked
        assert fields['field:1:4:2']['code']==0
        assert fields['field:0:4:2']['code']==101 and not fields['field:0:4:2'].get('tuner')
    print('通过：表侧攻守、双方盖放、同名卡和临时获得或失去调整身份')


def grid_tests():
    for seat in (0,1):
        state, db, ui = scene(seat)
        for zone in (2,16,32,64):
            cards = [(101,seat+(zone<<8)),(101,seat+0x0400)]
            for typ in (proto.SELECT_CARD,proto.SELECT_UNSELECT_CARD,proto.SELECT_TRIBUTE):
                pr = prompt(state,db,typ,min=2,max=2,cancelable=1,select=cards[:1],unselect=cards[1:],
                            cards=cards if typ!=proto.SELECT_TRIBUTE else [(101,seat,z,0,0) for z in (zone,4)])
                ui.on_new_prompt(pr)
                _, hits, _ = ui.render(state,db,pr)
                opts = [h for h in hits if h['kind']=='option']
                assert [h['action']['index'] for h in opts]==[1,0]
                assert len(ui.inspection['regions'])==2 and not ui.inspection['menus']
                assert not any(h['kind'] in ('card','inspect') for h in hits)
                assert opts[0]['selected']==(typ==proto.SELECT_UNSELECT_CARD)
                assert any(h['action']['type']=='cancel' for h in hits)
                if pr.multi:
                    pr.selected.update([0,1])
                    _, hits, _ = ui.render(state,db,pr)
                    assert sum(h.get('selected',False) for h in hits if h['kind']=='option')==2
        # Twelve copies, including a hidden opposing field card and an own set.
        cards = [(101,seat+0x1000+(i<<16)) for i in range(10)]+[(101,1-seat+0x020400),(101,seat+0x020400)]
        pr = prompt(state,db,proto.SELECT_CARD,cards=cards,min=1,max=1,cancelable=0)
        ui.on_new_prompt(pr)
        seen = []
        for page in range(2):
            _, hits, _ = ui.render(state,db,pr)
            seen.extend(h['action']['index'] for h in hits if h['kind']=='option')
            if page==0:
                a,b = ui.inspection['regions'][:2]
                assert not a['code'] and b['code']==101 and not b.get('tuner')
                assert ui.apply(next(h['action'] for h in hits if h['label']=='下一页'),pr)
        assert seen==[10,11]+list(range(10))
        assert ui.apply(next(h['action'] for h in hits if h['label']=='收起选卡'),pr)
        _,hits,_=ui.render(state,db,pr)
        assert not any(h['action']['type'] in ('option','confirm','cancel') for h in hits)
        assert any(r['key'].startswith('field:') for r in ui.inspection['regions'])
        assert ui.apply(next(h['action'] for h in hits if h['label']=='继续选卡'),pr)
        _,hits,_=ui.render(state,db,pr)
        assert ui.sel_page==1 and [h['action']['index'] for h in hits if h['kind']=='option']==[8,9]
        assert all(pr.options[i]['response']==('bytes',bytes([1,i])) for i in seen)
        pr = prompt(state,db,proto.SELECT_CARD,cards=[(101,seat+0x400)],min=1,max=1,cancelable=0)
        ui.on_new_prompt(pr)
        _,hits,_ = ui.render(state,db,pr)
        assert any(h['kind']=='card' and h['action']==dict(type='option',index=0) for h in hits)
    print('通过：多区域同名候选、多选、取消重选、解放、跨页、背景禁点及纯场上选择')


def click_tests():
    from host_pvp import PvPHost
    from types import SimpleNamespace
    state, db, ui = scene()
    host = PvPHost.__new__(PvPHost)
    host.log = lambda *_: None
    import pvp_direct
    host._pvp_direct = SimpleNamespace(DIRECT_ACTIONS=pvp_direct.DIRECT_ACTIONS+('fold_selector','resume_selector'))
    replies = []
    engine = SimpleNamespace(respond=lambda response, label: replies.append(response))
    for loc in (0x200, 0x1000):
        pr = prompt(state,db,proto.SELECT_CARD,cards=[(202,loc),(101,0x400),(101,0x10400)],
                    min=2,max=2,cancelable=0)
        ui.on_new_prompt(pr)
        seat = SimpleNamespace(pending=pr, viewer=0, direct=ui, frame_seq=1, human_answers=0)
        def redraw():
            _,seat.hotspots,_ = ui.render(state,db,pr)
        def click(rect):
            return host._handle_click(seat,engine,'CLICK %d %d 0' % (rect['x1']+5,rect['y1']+5))
        redraw()
        bg = next(r for r in ui._regions if r['key']=='field:0:4:0')
        assert click(bg)=='ignore' and not pr.selected
        for index, selected in [(1,{1}), (1,set()), (2,{2}), (0,{0,2})]:
            cell = next(h for h in seat.hotspots if h['kind']=='option' and h['action']['index']==index)
            assert click(cell)=='changed' and pr.selected==selected
            redraw()
        for label in ('收起选卡','继续选卡'):
            assert click(next(h for h in seat.hotspots if h['label']==label))=='changed'
            redraw()
            assert pr.selected=={0,2} and not replies and click(bg)=='ignore'
        confirm = next(h for h in seat.hotspots if h['action']['type']=='confirm')
        assert confirm['enabled'] and click(confirm)=='submit'
        assert replies.pop()==('bytes',bytes([2,0,2]))
    print('通过：点击背景无效，窗口内点选、撤选、换同名卡后确认返回正确的两张素材')


if __name__=='__main__':
    trigger_tests()
    pile_effect_tests()
    tuner_tests()
    grid_tests()
    click_tests()
