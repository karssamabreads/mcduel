import com.mcduel.world.Board;
import com.mcduel.client.vfx.FusionVfx;
import java.nio.file.*;
import java.util.*;
import java.io.*;
void check(boolean ok) { if (!ok) throw new AssertionError(); }
void verify() throws Exception {
    var source=new Board.Event("FUSION",2,-1,84433295,5,new int[]{3717252,77723643,30328508,4939890,37445295});
    var event=Board.JSON.fromJson(Board.JSON.toJson(source),Board.Event.class);
    check(Arrays.equals(event.materials(),source.materials()));
    var fx=new FusionVfx(event,0,0);
    var out=Files.createDirectories(Path.of("build/review"));
    for (double time:new double[]{.45,1.22,1.75,2.1,2.50,2.88,3.1}) {
        var ids=new ArrayList<Integer>();
        try (var file=new PrintWriter(out.resolve("fusion-"+Math.round(time*100)+".draw").toFile())) {
            fx.sparks(time,(x,y,s,c)->file.println("p "+x+" "+y+" "+s+" "+c));
            fx.cards(time,(id,x,y,z,h,r,l)->{
                check(h>0 && Double.isFinite(x+y+z+r+h+l));
                check(time<2.06?id!=source.code():id==source.code());
                if(time==.45) check(Math.hypot(x,y)>2.4);
                if(time==1.75) check(Math.hypot(x,y)<.5);
                if(time==2.88) check(l>.7 && l<1);
                ids.add(id);
                file.println("c "+id+" "+x+" "+y+" "+z+" "+h+" "+r+" "+l);
            });
        }
        if (time<=1.22) check(ids.equals(Arrays.stream(source.materials()).boxed().toList()));
        if (time>=2.5) check(ids.size()==(time>3?0:1));
    }
    System.out.println("PASS: 五张素材同步、向心轨迹、出卡、落位和结束清理");
}
boolean passed=false;
try {verify();passed=true;} catch (Throwable t) {t.printStackTrace();}
/exit passed?0:1
