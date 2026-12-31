// Run with the built mod and Gson after tests/world_bridge_test.py
import com.mcduel.world.Board;
import com.mcduel.world.DuelOpening;
import java.nio.file.*;
import java.util.*;
void check(boolean yes) { if (!yes) throw new AssertionError(); }
Object call(Object obj,String key,Class<?>[] types,Object... args) throws Exception {
    var method=obj.getClass().getDeclaredMethod(key,types);method.setAccessible(true);return method.invoke(obj,args);
}
Object get(Object obj,String key) throws Exception { return call(obj,key,new Class<?>[0]); }
void verify() throws Exception {
    var read=Class.forName("com.mcduel.client.SeatView").getDeclaredMethod("read",byte[].class);read.setAccessible(true);
    for(int seat=0;seat<=1;seat++) {
        byte[] png=Files.readAllBytes(Path.of("build/review/seat"+seat+"-C2.png"));
        var view=read.invoke(null,(Object)png);
        check((int)get(view,"seat")==seat);
        var lists=(Map<?,?>)get(view,"zones");
        check(Arrays.equals((int[])lists.get("field:0:4:0"),new int[]{89631139,38517737}));
        check(Arrays.equals((int[])lists.get(seat==0?"opp_removed":"removed"),new int[]{seat==0?0:-55144522,39701395}));
        check(Arrays.equals((int[])lists.get("opp_extra"),new int[]{6853254}));
        check(((int[])lists.get("extra")).length>=14);
        for (var k:List.of("grave","opp_grave","removed","opp_removed","extra","opp_extra","field:0:4:0")) {
            boolean found=false;
            for(Object region:(Object[])get(view,"regions")) if (k.equals(get(region,"key"))) {
                double x=(int)get(region,"x")+10.,y=(int)get(region,"y")+10.;
                var hit=call(view,"hit",new Class<?>[]{double.class,double.class},x,y);
                check(k.equals(get(hit,"key"))); found=true;
            }
            check(found);
        }
    }
    var idle=read.invoke(null,(Object)Files.readAllBytes(Path.of("build/review/idle.png")));
    var click=new Class<?>[]{double.class,double.class,int.class};
    check(call(idle,"inspectAt",click,340.,500.,0)==null);
    check("extra".equals(call(idle,"inspectAt",click,340.,500.,1)));
    check(call(idle,"inspectAt",click,430.,390.,0)==null);
    check("field:0:4:0".equals(call(idle,"inspectAt",click,474.,470.,0)));
    check("opp_removed".equals(call(idle,"inspectAt",click,340.,300.,0)));
    check(call(idle,"inspectAt",click,1030.,500.,1)==null);
    var ctor=Class.forName("com.mcduel.client.vfx.FieldCards").getDeclaredConstructor();ctor.setAccessible(true);
    var field=ctor.newInstance();
    for (int seat=0;seat<=1;seat++) {
        int slot=seat*15+9,code=seat==0?18144506:63356631;
        var set=new Board.Card(slot,0,true,false);
        var front=new Board.Card(slot,code,false,false);
        var event=new Board.Event("CHAINING",slot,-1,code,1);
        var link=new Board.Link(1,slot,code,seat,0,"","pending",true);
        int t=0;
        for (var cards:List.of(new Board.Card[]{set},new Board.Card[]{front},new Board.Card[0],new Board.Card[]{set})) {
            var state=new Board.State(new int[]{8000,8000},1,seat,"",-1,0,cards,t==1?new Board.Event[]{event}:new Board.Event[0],t==2?new Board.Link[]{link}:null,null,null);
            call(field,"update",new Class<?>[]{Board.State.class,long.class},state,(long)t*80);
            var actual=call(field,"at",new Class<?>[]{int.class,long.class},slot,(long)t*80+1);
            check(actual.equals(t==0||t==3?set:front));t++;
        }
    }
    var before=Board.State.before(new DuelOpening(()->4).view());
    var test=new Board("world",0,0,0,0,1,1,"A","B",before.resting());
    var copy=Board.JSON.fromJson(new String(test.bytes()),Board.class);
    check(copy.state().opening().stage()==DuelOpening.Stage.WAIT);
    var piles=new Board.Piles[]{new Board.Piles(30,12,0,38120068),new Board.Piles(35,15,2,6853254)};
    var p=Board.JSON.fromJson(Board.JSON.toJson(piles),Board.Piles[].class);
    check(p[0].graveTop()==0 && p[1].graveTop()==6853254);
    System.out.println("PASS: both clients read exact frame hitboxes, private/visible lists, world activation, late link, fresh set, opening and grave tops");
}
boolean passed=false;
try { verify(); passed=true; } catch(Throwable t) { t.printStackTrace(); }
/exit passed?0:1
