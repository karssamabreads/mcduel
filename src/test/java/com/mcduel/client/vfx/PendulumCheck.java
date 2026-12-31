package com.mcduel.client.vfx;

import com.mcduel.amfx.FxScene;
import com.mcduel.card.Deck;
import com.mcduel.client.DuelClip;
import com.mcduel.world.*;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.nio.file.*;
import java.util.Map;
import javax.imageio.ImageIO;
import static com.mcduel.world.ArenaFit.*;

public final class PendulumCheck {
    static void check(boolean pass) { if (!pass) throw new AssertionError(); }
    static void series(int bestOf,boolean swap) {
        var m=new MatchSeries(Deck.EMPTY,Deck.EMPTY,Map.of());
        for (int i=0;i<2;i++) check(m.choose(i,m.view(i).revision(),bestOf));
        m.start(swap);
        m.result(1);
        m.result(0); // Duplicate or simultaneous surrender cannot score twice.
        check(m.view(0).losses()==1 && m.view(1).wins()==1 && m.view(0).wins()==0);
        check(m.view(0).champion()==(bestOf==1?1:-1));
        if (bestOf==3) {
            for (int i=0;i<2;i++) check(m.choose(i,m.view(i).revision(),MatchSeries.CONFIRM));
            check(m.stage()==MatchSeries.Stage.SIDE);
            m.start(true); m.result(0);
            check(m.view(0).wins()==2 && m.view(1).champion()==0);
        }
    }
    static PendulumVfx make(FxScene scene,int owner,int... places) {
        int base=owner*15;
        int[] ids=new int[places.length];
        for (int i=0;i<ids.length;i++) { ids[i]=12+i%2; places[i]+=base; }
        var cards=new Board.Card[]{new Board.Card(base+7,21,false,false,false,0),new Board.Card(base+11,22,false,false,false,12)};
        var ev=new Board.Event("PENDULUM",places[0],-1,12,ids.length,ids,null,null,null,new Board.Pendulum(places,cards));
        ev=Board.JSON.fromJson(Board.JSON.toJson(ev),Board.Event.class);
        check(PendulumVfx.valid(ev));
        return new PendulumVfx(ev,0,scene);
    }
    private static void screenPreview(PendulumVfx open,PendulumVfx hold,PendulumVfx drop) throws Exception {
        var img=new BufferedImage(390*4,280*2,BufferedImage.TYPE_INT_RGB);
        var stages=new PendulumVfx[]{open,open,hold,drop};
        double[] times={1.05,2.84,120,.34};
        for (int row=0;row<2;row++) for (int col=0;col<4;col++) {
            int sign=row==0?1:-1;
            var fx=stages[col];
            var area=fx.waiting()?DuelClip.PORTAL:DuelClip.PENDULUM;
            var g=img.createGraphics();
            g.translate(col*390-153,row*280-16);
            g.setColor(new Color(0x071526));g.fillRect(154,17,388,277);
            g.setClip(area.left(),area.top(),area.right()-area.left(),area.bottom()-area.top());
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING,RenderingHints.VALUE_ANTIALIAS_ON);
            var mesh=RitualCheck.mesh(g,1);
            int[] sides=new int[2];
            fx.screenGeometry(times[col],sign,(x,y,z,c)->{
                if (x>=area.left() && x<=area.right() && y>=area.top() && y<=area.bottom()) {
                    if (Math.abs(x-347)>(fx.waiting()?36:110)) sides[x<347?0:1]++;
                }
                mesh.put(x,-y,z,c);
            });
            check(sides[0]>0 && sides[1]>0);
            g.dispose();
        }
        ImageIO.write(img,"png",Files.createDirectories(Path.of("build/review")).resolve("pendulum-seat.png").toFile());
    }
    static void run() throws Exception {
        for (boolean swap:new boolean[]{true,false}) { series(1,swap); series(3,swap); }
        FxScene scene;
        try (var in=PendulumCheck.class.getResourceAsStream("/assets/mcduel/amfx/"+PendulumVfx.KEY+".vfx.json")) {
            scene=FxScene.parse(in.readAllBytes());
        }
        check(scene.duration==9.4);
        for (int seat=0;seat<2;seat++) for (int mask=1;mask<128;mask++) {
            int bits=mask;
            var fx=make(scene,seat,java.util.stream.IntStream.range(0,7).filter(i->(bits&(1<<i))!=0).toArray());
            check(fx.duration()==4 && fx.owner()==seat);
            for (double scale:new double[]{.7,1,2.37,3.8}) {
                int[] n={0,0};
                fx.display(3.7,(code,slot,x,y,z,h,s)->{
                    if (s!=null) {
                        check(z==0 && (s==0 || s==12));
                        check(Math.abs((s==0?-2:2)*COLUMN*scale-x*scale)<1e-8); n[0]++;
                    } else {
                        int k=slot%15;
                        check((bits&(1<<k))!=0 && z==-ROW*(k<5?1:2));
                        check(Math.abs(x*scale-COLUMN*(k<5?k-2:k==5?-1:1)*scale)<1e-8); n[1]++;
                    }
                });
                check(n[0]==2 && n[1]==Integer.bitCount(mask));
                fx.display(4,(c,s,x,y,z,h,l)->check(false));
            }
        }
        var one=make(scene,0,3); var six=make(scene,1,0,1,2,3,4,5);
        for (var fx:new PendulumVfx[]{one,six}) for (int i=0;i<=80;i++) {
            int[] n={0};
            fx.geometry(i*.05,(x,y,z,c)->{check(Double.isFinite(x+y+z)); n[0]++;});
            check(n[0]%4==0 && (i!=80 || n[0]==0));
        }
        var open=new PendulumVfx(new Board.Event("PENDULUM_OPEN",0,-1,0,0,new int[0],null,null,null,
                new Board.Pendulum(new int[0],one.event().pendulum().pillars())),0,scene);
        var hold=new PendulumVfx(PendulumVfx.hold(0),0,scene);
        var drop=new PendulumVfx(new Board.Event("PENDULUM_DROP",6,-1,12,1,new int[]{12},null,null,null,
                new Board.Pendulum(new int[]{6},new Board.Card[0],true)),0,scene);
        for (var fx:new PendulumVfx[]{open,hold,drop}) check(PendulumVfx.valid(fx.event()));
        check(open.lift(0)==0 && open.lift(1)==1 && open.lift(2)==1 && open.lift(2.94)<.01);
        check(hold.waiting() && hold.duration()>3600 && drop.defense() && drop.replaces(6) && !drop.replaces(1));
        int[] landed={0};
        drop.display(1.35,(id,slot,x,y,z,h,s)->{
            check(id==12 && slot==6 && s==null && x==COLUMN && z==-2*ROW); landed[0]++;
        });
        check(landed[0]==1);
        screenPreview(open,hold,drop);
        var frames=new PendulumVfx[]{open,open,hold,drop,drop};
        var rows=new PendulumVfx[]{make(scene,0,0,3,6),one,six,open};
        double[] times={.65,1.24,2.13,2.85,3.49}, stages={.14,1.5,120,.36,.79};
        var img=new BufferedImage(360*times.length,285*rows.length,BufferedImage.TYPE_INT_RGB);
        var g=img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING,RenderingHints.VALUE_ANTIALIAS_ON);
        for (int r=0;r<rows.length;r++) for (int j=0;j<times.length;j++) {
            int cx=180+j*360,cy=237+r*285,sgn=r==2?-1:1;
            int unit=48; double t=r==3?stages[j]:times[j]; var fx=r==3?frames[j]:rows[r];
            if (r==3) {
                int[] counts={0,0};
                fx.geometry(t,(x,y,z,c)->counts[0]++);
                fx.display(t,(id,slot,x,y,z,h,s)->counts[1]++);
                check((j==0 || counts[0]>0) && counts[1]==(j<2?2:j==4?1:0));
            }
            g.setClip(cx-179,cy-236,358,283); g.setColor(new Color(0x071526)); g.fillRect(cx-180,cy-237,360,285);
            if (fx.waiting()) {
                var ring=new LinkVfx.Vertex(){
                    final int[] xs=new int[4],ys=new int[4];int n;
                    public void put(double x,double y,double z,int color) {
                        xs[n]=cx+(int)Math.round(x*21);ys[n++]=cy+(int)Math.round(z*4);
                        if(n==4){ g.setColor(new Color(color,true));g.fillPolygon(xs,ys,4);n=0; }
                    }
                };
                g.setClip(cx-59,cy-11,118,21); fx.geometry(t,ring);
                g.setClip(cx-179,cy-236,358,283);
            }
            for (int i=-2;i<=2;i++) for (int k=0;k<=2;k++) {
                if(k==2 && Math.abs(i)!=1) continue;
                g.setColor(new Color(0x1f485e));g.drawRoundRect(cx+(int)(i*COLUMN*unit)-17,cy-k*32-13,34,26,4,4);
            }
            fx.geometry(t,new LinkVfx.Vertex(){
                final int[] xs=new int[4],ys=new int[4];int n;
                public void put(double x,double y,double z,int color) {
                    xs[n]=cx+(int)Math.round(sgn*x*unit);ys[n++]=cy+(int)Math.round(z*28-44*y);
                    if(n==4){ g.setColor(new Color(color,true));g.fillPolygon(xs,ys,4);n=0; }
                }
            });
            fx.display(t,(id,slot,x,y,z,h,s)->{
                int u=cx+(int)Math.round(sgn*x*unit),v=cy+(int)Math.round(z*28-44*y),b=(int)(h*21),a=(int)(b*.68);
                if (s==null && fx.defense()) { int swap=a; a=b; b=swap; }
                g.setColor(new Color(s==null?0x785027:0x115563));g.fillRect(u-a,v-b,2*a,2*b);
                g.setColor(Color.WHITE);g.drawRect(u-a,v-b,2*a,2*b);g.drawRect(u-a+3,v-b+6,2*a-6,Math.min(2*a-6,2*b-10));
                if(s!=null) {g.setColor(new Color(0x071122));g.fillRect(u-16,v-b-23,32,21);g.setColor(new Color(PendulumVfx.scaleTint(slot)));g.setFont(new Font("SansSerif",1,18));g.drawString(""+s,u-(s<10?6:12),v-b-6);}
            });
            g.setColor(Color.WHITE);g.setFont(new Font("SansSerif",1,13));g.drawString(t+" s",cx-167,cy-214);
        }
        g.dispose(); ImageIO.write(img,"png",Files.createDirectories(Path.of("build/review")).resolve("pendulum.png").toFile());
        System.out.println("灵摆召唤：两侧刻度升降、等待120秒、单卡投送、延迟落场衔接和双方各127组卡位检查通过；单局与三局两胜结算通过");
    }
}
