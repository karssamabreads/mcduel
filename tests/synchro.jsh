import com.mcduel.amfx.FxScene;
import com.mcduel.client.vfx.*;
import com.mcduel.world.Board;
import java.util.*;
import java.io.*;
import java.nio.file.*;
void ensure(boolean b){if(!b)throw new AssertionError();}
void run() throws Exception {
    var path="/assets/mcduel/amfx/"+SynchroVfx.KEY+".vfx.json";
    var scene=FxScene.parse(SynchroVfx.class.getResourceAsStream(path).readAllBytes());
    ensure(scene.duration==3 && scene.id.equals(SynchroVfx.KEY));
    var dst=Files.createDirectories(Path.of("build/review"));
    for(int level:new int[]{1,2,3,4,6,8,12}) {
        var e=new Board.Event("SYNCHRO",3,-1,55,5,new int[]{11,22,11,33,44},null,new int[]{0,1,0,0,level-1});
        var fx=new SynchroVfx(Board.JSON.fromJson(Board.JSON.toJson(e),Board.Event.class),0,0);
        for(int i=0;i<181;i++) {
            double t=i/60.;
            var pos=new ArrayList<double[]>();
            fx.cards(t,(code,x,y,z,h,r,l)->{
                ensure(h>0 && Double.isFinite(x+y+z+r+h+l));
                if(t>=.14 && t<.35) ensure((code==22 || code==44 && level>1)==(x>0));
                if(t>=.85 && t<1.31) ensure(Math.hypot(x,y-4.6)<2.1 && code!=22);
                if(t<1.31)for(var p:pos)ensure(Math.hypot(x-p[0],y-p[1])>.59*(h+p[2]));
                if(t>=2.1)ensure(code==55 && (t<2.95 || l>.9));
                pos.add(new double[]{x,y,h});
            });
            if(t>.145 && t<.35)ensure(pos.size()==5);
            if(t>.86 && t<1.3)ensure(pos.size()==(level==1?4:3));
            if(t>=2.1 && t<3)ensure(pos.size()==1);
            if(t>=3)ensure(pos.isEmpty());
            var bands=new ArrayList<SynchroVfx.Band>();fx.bands(t,bands::add);
            if(t>=.94 && t<1.34)ensure(bands.size()==level);
            if(t>=2.15)ensure(bands.isEmpty());
        }
        if(level==4) for(double t:new double[]{.26,.7,1.03,1.49,1.94,2.45}) {
            try(var f=new PrintWriter(dst.resolve("sync-"+Math.round(t*100)+".draw").toFile())) {
                double u=fx.zoom(t)*32;
                fx.sparks(t,(x,y,s,c)->f.println("p "+x*u+" "+(y-fx.cameraY(t))*u+" "+s*u+" "+c));
                fx.cards(t,(id,x,y,z,h,r,l)->f.println("c "+x*u+" "+(fx.screenY(y,z)-fx.cameraY(t))*u+" "+h*u+" "+id+" "+r));
            }
        }
    }
    System.out.println("通过：原文件读取、调整星级合计、多张素材间距、入环、落卡、结束清理");
}
boolean ok=false;
try{run();ok=true;}catch(Throwable t){t.printStackTrace();}
/exit ok?0:1
