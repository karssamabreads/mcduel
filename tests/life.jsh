import com.mcduel.client.vfx.LifeChanges;
import com.mcduel.world.Board;
import java.util.*;
Board.State frame(int a,int b,Board.Event... events) { return new Board.State(new int[]{a,b},1,0,"",-1,0,new Board.Card[0],events,null,null,null); }
List<String> values(LifeChanges c,long now) {var result=new ArrayList<String>();c.draw(now,(p,row,t)->result.add(p.side()+p.cause()+p.number()));return result;}
void run() {
 var changes=new LifeChanges();
 changes.update(frame(5200,7100),0);
 if (!values(changes,0).isEmpty()) throw new AssertionError("首次观战不应扣血");
 changes.update(frame(3000,7400,new Board.Event("DAMAGE",2,-1,0,1200),new Board.Event("PAY_LPCOST",2,-1,0,500),new Board.Event("LPUPDATE",2,-1,0,3000),new Board.Event("RECOVER",17,-1,0,300)),50);
 changes.update(frame(3000,7400),51);
 if (!values(changes,1400).equals(List.of("0伤害-1200","0支付-500","0变化-500","1回复+300"))) throw new AssertionError(values(changes,1400));
 changes.prune(4000);changes.update(frame(3000,0),4100);
 if (!values(changes,4200).equals(List.of("1变化-7400"))) throw new AssertionError("直接设置LP");
 System.out.println("通过：入场基准、伤害、支付、回复、连续变动、直接归零及防重复显示");
}
boolean ok=false;
try{run();ok=true;}catch(Throwable t){t.printStackTrace();}
/exit ok?0:1
