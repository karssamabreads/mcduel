from pathlib import Path
import sys
from types import SimpleNamespace
sys.path.insert(0, str(Path(__file__).resolve().parents[1]/'src/main/resources/mcduel'))
from world_bridge import MaterialSummon, Chain, event, optional_pass, field, SeatPipe


def ritual():
    db={1:dict(type=0x21),2:dict(type=0x81),3:dict(type=0x1081)}
    for seat in range(2):
        for mode in ('one','many','revive','cancel','other','hidden_result','lost'):
            s=MaterialSummon()
            def feed(name,**kw): return s.apply(dict(name=name,**kw),set(db),db)
            def offer(code,src,dst):
                feed('MOVE',code=code,reason=0x100008,to=dst+seat,**{'from':src+seat})
            if mode!='revive':
                offer(1,0x02000200,0x01001000)  # hand to public grave
            if mode=='many':
                offer(1,0x01010400,0x01002000)
                offer(3,0x02000200,0x08002000)  # hidden at both ends
                offer(99,0x01020400,0x01001000) # outside the duel's card set
                offer(1,0x01008400,0x01001000)  # detached overlay
            if mode=='lost': feed('CHAIN_END')
            code=1 if mode=='other' else 2
            loc=(0x08030400 if mode=='hidden_result' else 0x01030400)+seat
            feed('MOVE',code=code,reason=0x10,to=loc,**{'from':(0x01001000 if mode=='revive' else 0x02000200)+seat})
            start=feed('SPSUMMONING',code=code,location=loc)
            if mode=='cancel': feed('CHAINING',chain_count=1)
            result=feed('SPSUMMONED')
            if mode in ('one','many'):
                expected=[1,1,0,0] if mode=='many' else [1]
                assert not start and result==dict(kind='RITUAL_SUMMON',src=seat*15+3,dst=-1,code=2,
                                                  count=len(expected),materials=expected)
            else:
                assert not result
            assert not feed('SPSUMMONED')
    print('通过：双方仪式召唤、重复及隐藏素材、取消、苏生、连锁结束和重复确认')


def synchro():
    db={1:dict(type=0x1021,level=0x05050002), 2:dict(type=0x21,level=3), 3:dict(type=0x2021,level=8)}
    for mode in ('normal','changed','revived','cancel','other','hidden'):
        s=MaterialSummon()
        def feed(name,**kw):return s.apply(dict(name=name,**kw), set(db), db)
        if mode=='changed':
            s.monster_stats={0:(1,0x1021,4),1:(2,0x1021,2)}
        for i,c in enumerate([1,2,2]):
            feed('MOVE',code=c,reason=0x80008,to=0x01001000,**{'from':0x01000400+(i<<16)})
        if mode=='hidden':
            feed('MOVE',code=1,reason=0x80008,to=0x08002000,**{'from':0x02000200})
        feed('MOVE',code=3,reason=0x10,to=0x01010400,**{'from':0x01001000 if mode=='revived' else 0x02004000})
        start=feed('SPSUMMONING',code=2 if mode=='other' else 3,location=0x01010400)
        if mode=='cancel':feed('CHAINING',chain_count=1)
        result=feed('SPSUMMONED')
        if mode in ('revived','other','cancel'):
            assert not result
        else:
            assert start is None and result['kind']=='SYNCHRO'
            assert result['materials']==[1,2,2]+([0] if mode=='hidden' else [])
            assert result['tunerLevels']==([4,2,0] if mode=='changed' else [2,0,0]+([0] if mode=='hidden' else []))
        assert not feed('SPSUMMONED')
    print('通过：同调确认、星级变化、双调整、同名卡、隐藏素材、取消和苏生')


def link():
    db={1:{'type':0x21}, 2:{'type':0x4000021,'level':2,'def':0x05},
        3:{'type':0x4000021,'level':3,'def':0x142}, 4:{'type':0x4000021,'level':4,'def':0xaa}}
    for mode in ('split','reverse','twoLinks','duplicate','hidden','cancel','revive','noCost','wrong','overlay'):
        s=MaterialSummon()
        def feed(name,**kw): return s.apply(dict(name=name,**kw), set(db),db)
        ids={'reverse':[1,2], 'twoLinks':[2,2], 'duplicate':[1,1,1], 'noCost':[]}.get(mode,[2,1])
        target=4 if mode=='twoLinks' else 3
        for i,code in enumerate(ids):
            hidden=mode=='hidden' and not i
            feed('MOVE',code=code,reason=0x10000008,to=0x08002000 if hidden else 0x01001000,
                 **{'from':0x02000200 if hidden else 0x01000401+(i<<16)})
        if mode=='overlay':feed('MOVE',code=1,reason=0x10000008,to=0x01001000,**{'from':0x01008401})
        feed('MOVE',code=target,reason=0x10,to=0x01050401,**{'from':0x01001001 if mode=='revive' else 0x02004001})
        start=feed('SPSUMMONING',code=target,location=0x01040401 if mode=='wrong' else 0x01050401)
        if mode=='cancel':feed('CHAINING',chain_count=1)
        r=feed('SPSUMMONED')
        if mode in ('cancel','revive','noCost','wrong'):
            assert not r
        else:
            assert not start and r['kind']=='LINK' and r['src']==20 and r['count']==len(ids)
            assert r['materials']==([0,1] if mode=='hidden' else ids)
            assert r['linkPattern']==dict(markers=db[target]['def'],weights=[] if mode=='hidden' else ids)
        assert not feed('SPSUMMONED')
    print('通过：连接箭头、分流、重复素材、隐藏卡、取消、苏生、错位和叠放素材')


def chain():
    timeline=Chain()
    class DB(dict):
        def text(self, desc):return ''
    for i,zone in enumerate([1,2,16,32,64,2],1):
        pos=1 if zone in (16,32,64) else 2
        loc=0x01001000 if i==6 else (pos<<24)|(zone<<8)|1
        m=dict(name='CHAINING',code=77,location=loc,trig_controller=1,trig_location=zone,chain_count=i)
        item=event(m,{77})
        assert item['code']==77 and item['src']==-1
        timeline.apply(item,m,DB({77:{}}))
        row=timeline.snapshot()[0]
        assert row['owner']==1 and row['zone']==zone
    for n in range(6,0,-1):
        timeline.apply(dict(kind='CHAIN_SOLVED',count=n),{},None)
        timeline.retire(n)
        assert len(timeline.snapshot())==n-1 and len(timeline.snapshot(world=True))==6
    timeline.apply(dict(kind='CHAIN_END',count=0),{},None)
    assert not timeline.snapshot(world=True)
    for zone in (32,64):
        m=dict(name='CHAINING',code=77,location=(8<<24)|(zone<<8)|1,trig_controller=1,trig_location=zone,chain_count=1)
        assert event(m,{77})['code']==0
    print('通过：卡组、手牌、墓地、除外、额外、支付代价后的来源、整条连锁结束清理')


def timing():
    a,b=SeatPipe(0),SeatPipe(1)
    a.timing=False
    assert b.timing
    p=SimpleNamespace(msg=dict(name='SELECT_CHAIN',chains=[(0,0)]),actions=[dict(enabled=True,response=('int',-1))],options=[dict(response=('int',0))])
    assert optional_pass(p)==('int',-1)
    p.msg['chains'].append((1,1))
    assert not optional_pass(p)
    p.msg['name']='SELECT_EFFECTYN'
    assert optional_pass(p)==('int',0)
    for name in ('SELECT_YESNO','SELECT_POSITION','SELECT_BATTLECMD','SELECT_IDLECMD','SELECT_CARD','SELECT_OPTION','SELECT_SUM'):
        p.msg['name']=name
        assert not optional_pass(p)
    player=dict(mzone=[(1,1,0)],mzone_codes=[77],szone=[(1,8)],szone_codes=[88])
    cards=field([player],{77,88},{0:77,7:88})
    assert cards[0]['disabled'] and not cards[1].get('disabled')
    assert not field([player],{77,88},{0:99})[0].get('disabled')
    print('通过：双方时点独立、可选响应自动放弃、强制操作不跳过、无效标记不继承')


def pendulum():
    from world_bridge import PendulumWatch
    for seat in range(2):
        watch=PendulumWatch()
        players=[dict(mzone=[],szone=[],szone_codes=[]) for _ in range(2)]
        players[seat].update(szone=[(1,1),(0,0),(0,0),(0,0),(1,1)],szone_codes=[21,0,0,0,22])
        def hint(desc):
            return watch.apply(dict(name='HINT',hint_type=9,player=seat,description=desc),{12,13,21,22},players)
        hint(0x50441000); hint(0x5044340c)
        for col,code in [(0,12),(4,13),(6,99)]:
            watch.apply(dict(name='SPSUMMONING',location=0x01000400+(col<<16)+seat,code=code),{12,13},players)
        assert not hint(0x50450002)
        group=hint(0x50450051)
        assert group['materials']==[12,13] and group['pendulum']['slots']==[seat*15,seat*15+4]
        assert [c['scale'] for c in group['pendulum']['pillars']]==[0,12]
        assert not hint(0x50450051)
        from types import SimpleNamespace
        cmd=('int',65537)
        idle=SimpleNamespace(kind='idle',options=[dict(response=cmd,op='sp_summon',direct=(seat,8,0),code=21)])
        def begin(): return watch.begin(seat,idle,cmd,players,{12,13,21,22})
        assert not watch.begin(seat,idle,('int',1),players,{21,22})
        assert begin()['kind']=='PENDULUM_OPEN'
        watch.query(dict(name='SELECT_IDLECMD'))
        assert watch.gate is None
        assert begin()['materials']==[]
        for name in ('SELECT_UNSELECT_CARD','SELECT_PLACE','SELECT_POSITION'):
            watch.query(dict(name=name)); assert watch.gate==seat
        for col,pos,source in [(6,4,64),(0,1,2)]:
            loc=(pos<<24)+(col<<16)+0x400+seat
            drop=watch.apply(dict(name='MOVE',code=12,to=loc,**{'from':source*256+seat}),{12},players)
            assert drop['kind']=='PENDULUM_DROP' and drop['pendulum']['slots']==[seat*15+col]
            assert drop['pendulum']['defense']==(pos==4) and drop['materials']==[12]
            assert not watch.apply(dict(name='SPSUMMONING',code=12,location=loc),{12},players)
        watch.apply(dict(name='SPSUMMONED'),set(),players)
        assert watch.gate is None and not hint(0x50450041)
    print('通过：双方灵摆开场、等待、取消、同名卡逆序投送、攻守位置、隐藏卡过滤和去重')


if __name__=='__main__':
    ritual();synchro();link();pendulum();chain();timing()
