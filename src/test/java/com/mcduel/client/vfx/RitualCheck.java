package com.mcduel.client.vfx;

import com.mcduel.amfx.FxScene;
import com.mcduel.client.DuelClip;
import org.joml.Matrix4f;
import com.mcduel.world.Board;
import java.awt.*;
import java.awt.geom.Path2D;
import java.awt.image.BufferedImage;
import java.nio.file.*;
import javax.imageio.ImageIO;

final class RitualCheck {
    private static void check(boolean ok) { if (!ok) throw new AssertionError("仪式召唤时间轴或素材错误"); }
    private static RitualVfx make(FxScene scene,int n) {
        int[] ids=new int[n];
        for (int i=0;i<n;i++) ids[i]=i%3==2?0:21;
        return new RitualVfx(new Board.Event("RITUAL_SUMMON",17,-1,42,n,ids),0,0,scene);
    }
    static void run() throws Exception {
        FxScene scene;
        try (var in=RitualCheck.class.getResourceAsStream("/assets/mcduel/amfx/"+RitualVfx.KEY+".vfx.json")) {
            scene=FxScene.parse(in.readAllBytes());
        }
        check(scene.duration==4 && scene.id.equals(RitualVfx.KEY));
        for (int n=1;n<=12;n++) {
            var fx=make(scene,n);
            check(fx.duration()==scene.duration);
            for (int i=0;i<=240;i++) {
                double t=i/60.;
                for (boolean screen:new boolean[]{true,false}) {
                    int[] count={0};
                    SummonVfx.CardSink out=(id,x,y,z,h,roll,land)->{
                        check(h>0 && Double.isFinite(x+y+z+h+roll+land));
                        if (t<.6) {
                            check(id==fx.event().materials()[count[0]] && land==0);
                            if (screen) check((Math.abs(x)+.36*h)*fx.zoom(t)*32<191);
                        } else check(t>=2.75 && id==42 && (t<3.97 || land>.97));
                        count[0]++;
                    };
                    if (screen) fx.screenCards(t,out); else fx.cards(t,out);
                    if (t<.5) check(count[0]==n);
                    if (t>=.6 && t<2.75 || t>=4) check(count[0]==0);
                    if (t>=2.8 && t<4) check(count[0]==1);
                }
            }
        }
        var fx=make(scene,1);
        for (int i=0;i<=80;i++) {
            int[] count={0};
            fx.altar(i*.05,(x,y,z,c)->{check(Double.isFinite(x+y+z));count[0]++;});
            check(count[0]%4==0 && (i!=80 || count[0]==0));
            if (i>10 && i<70) check(count[0]>100);
        }
        // Table smaller than the GUI, pillarboxed, and letterboxed. A raw
        // scissor at (542,293) cut through the circle at larger GUI sizes.
        for (int[] size:new int[][]{{427,240},{854,445},{960,540},{640,480},{1147,480}}) {
            int w=size[0],h=size[1];
            double s=Math.min(w/640.,h/360.);
            int bw=(int)(640*s),bh=(int)(360*s),dx=(w-bw)/2,dy=(h-bh)/2;
            var clip=DuelClip.FIELD.transform(new Matrix4f().translation(dx,dy,0).scale(bw/640f,bh/360f,1));
            check(clip.left()==dx+155*bw/640 && clip.top()==dy+17*bh/360);
            check(clip.right()==dx+(542*bw+639)/640 && clip.bottom()==dy+(293*bh+359)/360);
        }
        preview(scene);
        System.out.println("通过：仪式召唤原文件、双视角、1 至 12 张素材、登场和四秒落卡");
    }
    static LinkVfx.Vertex mesh(Graphics2D g,double scale) {
        return new LinkVfx.Vertex() {
            int n;
            final Path2D path=new Path2D.Double();
            public void put(double x,double y,double z,int argb) {
                if (n==0) path.moveTo(x*scale,-y*scale); else path.lineTo(x*scale,-y*scale);
                if (++n==4) { g.setColor(new Color(argb,true)); g.fill(path); path.reset(); n=0; }
            }
        };
    }
    private static void preview(FxScene scene) throws Exception {
        var img=new BufferedImage(387*3,276*3,BufferedImage.TYPE_INT_RGB);
        double[] times={.23,.33,.51,1.06,1.96,2.3,2.69,3.28,3.86};
        for (int i=0;i<times.length;i++) {
            var g=img.createGraphics();
            g.translate((i%3)*387,(i/3)*276);
            g.setClip(1,1,385,274);
            g.setColor(new Color(0x081123)); g.fillRect(0,0,387,276);
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING,RenderingHints.VALUE_ANTIALIAS_ON);
            var fx=make(scene,i==0?1:3);
            double t=times[i],unit=32*fx.zoom(t);
            g.setColor(Color.WHITE); g.drawString(t+" s",10,18);
            g.translate(192,144+unit*fx.cameraY(t));
            fx.altar(t,mesh(g,unit));
            fx.screenCards(t,(id,x,y,z,h,r,land)->{
                var p=(Graphics2D)g.create();
                p.translate(unit*x*(1-land),-unit*y*(1-land)+(52-unit*fx.cameraY(t))*land);
                p.rotate(-r);
                double height=h*unit*(1-land)+52*land;
                fx.frame(t,mesh(p,height));
                // Stand-ins for external card art; dark for a concealed card.
                p.scale(height/86,height/86);
                p.setColor(new Color(id==42?0x5085c4:id==0?0x211325:0xceb89e)); p.fillRect(-29,-43,59,86);
                p.setColor(Color.DARK_GRAY); p.drawRect(-28,-42,56,84); p.drawRect(-24,-29,48,48);
                p.dispose();
            });
            g.dispose();
        }
        ImageIO.write(img,"png",Files.createDirectories(Path.of("build/review")).resolve("ritual.png").toFile());
    }
}
