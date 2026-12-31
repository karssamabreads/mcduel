import com.mcduel.amfx.FxScene;
import com.mcduel.client.vfx.*;
import com.mcduel.world.Board;
import java.util.*;
import java.io.*;
import java.nio.file.*;
void check(boolean ok) { if (!ok) throw new AssertionError(); }
void verify() throws Exception {
    var path="/assets/mcduel/amfx/"+XyzVfx.KEY+".vfx.json";
    var scene=FxScene.parse(XyzVfx.class.getResourceAsStream(path).readAllBytes());
    check(scene.duration==SummonVfx.DURATION && scene.layers.length==28 && scene.id.equals(XyzVfx.KEY));
    var core=Arrays.stream(scene.layers).filter(g->g.id.equals("orbitCore")).findFirst().orElseThrow();
    var machine=new FxScene.Machine();
    double[] signals=new double[8];
    for (int n:new int[]{1,2,3,5,12,60}) {
        var materials=new int[n];
        Arrays.fill(materials,89631139);
        if(n>2) materials[n-1]=0;
        var source=new Board.Event("XYZ",20,-1,63767246,n,materials);
        var fx=new XyzVfx(Board.JSON.fromJson(Board.JSON.toJson(source),Board.Event.class),0,0);
        for (int frame=-1;frame<=181;frame++) {
            double t=frame/60.;
            var ids=new ArrayList<Integer>();
            fx.cards(t,(code,x,y,z,h,roll,land)->{
                check(Double.isFinite(x+y+z+h+roll+land) && h>0 && land>=0 && land<=1);
                if(n==2 && t>=.98 && t<=1.37) {
                    machine.run(core,t,scene.duration,ids.size(),signals);
                    check(Math.abs(machine.a[0]+x)<1e-5 && Math.abs(machine.a[1]-y-SummonVfx.CENTER_Y)<1e-5);
                    check(Math.abs(machine.a[2]-z+.18)<1e-5);
                }
                if(t>=2.9) check(land>.8);
                ids.add(code);
            });
            if (t>=.45 && t<=1.78) check(ids.equals(Arrays.stream(materials).boxed().toList()));
            if (t>=2.1 && t<3) check(ids.equals(List.of(source.code())));
            if (t<0 || t>=3 || t>1.95 && t<2.06) check(ids.isEmpty());
            fx.sparks(t,(x,y,s,c)->check(Double.isFinite(x+y+s) && Math.abs(x)<5.8 && Math.abs(y)<4.12 && s>0));
        }
    }
    var out=Files.createDirectories(Path.of("build/review"));
    var fx=new XyzVfx(new Board.Event("XYZ",2,-1,63767246,2,new int[]{89631139,38517737}),0,0);
    for(double t:new double[]{.48,1.1,1.56,1.86,2.18,2.52,2.89}) {
        try(var f=new PrintWriter(out.resolve("xyz-"+Math.round(100*t)+".draw").toFile())) {
            for(var group:scene.layers) for(int i=0;i<group.count;i++) {
                machine.run(group,t,scene.duration,i,signals);
                var a=machine.a;
                if (a[3]<.004) continue;
                f.print(group.kind+" "+machine.color(group));
                for(double v:a) f.print(" "+v);
                f.println();
            }
            fx.sparks(t,(x,y,s,c)->f.println("p "+x+" "+y+" "+s+" "+c));
            fx.cards(t,(id,x,y,z,h,r,l)->f.println("c "+id+" "+x+" "+y+" "+z+" "+h+" "+r+" "+l+" "+fx.screenY(y,z)));
        }
    }
    System.out.println("PASS: 原特效读取、光核与卡片轨迹匹配、多素材、出卡落位和结束清理");
}
boolean passed=false;
try {verify();passed=true;} catch (Throwable t) {t.printStackTrace();}
/exit passed?0:1
