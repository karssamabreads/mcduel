package com.mcduel.client.vfx;

import com.mcduel.amfx.FxScene;
import com.mcduel.world.Board;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.nio.file.*;
import java.util.Arrays;
import javax.imageio.ImageIO;

/** Headless checks use the actual front-view vertices, not a second timeline. */
public final class LinkCheck {
    private static void check(boolean ok,String msg) { if (!ok) throw new AssertionError(msg); }
    private static LinkVfx effect(FxScene scene,int mask,int... weights) {
        int[] ids=new int[weights.length];
        Arrays.fill(ids,21);
        Board.Event e=new Board.Event("LINK",20,-1,42,ids.length,ids,null,null,new Board.LinkPattern(mask,weights));
        return new LinkVfx(Board.JSON.fromJson(Board.JSON.toJson(e),Board.Event.class),0,0,scene);
    }
    private static int lit(LinkVfx fx,double t) {
        int[] mask={0};
        fx.foreground(t,(x,y,z,c)->{
            check(Double.isFinite(x+y+z),"无效的特效顶点");
            if (c!=0xffff1236) return;
            double v=y-LinkVfx.Y;
            int column=x>1?2:x< -1?0:1, row=v>1?2:v< -1?0:1;
            mask[0]|=1<<(row*3+column);
        });
        return mask[0];
    }
    public static void main(String[] args) throws Exception {
        DuelDisplayCheck.run();
        PendulumCheck.run();
        RitualCheck.run();
        checkCombat();
        String file="/assets/mcduel/amfx/"+LinkVfx.KEY+".vfx.json";
        FxScene scene;
        try (var input=LinkCheck.class.getResourceAsStream(file)) { scene=FxScene.parse(input.readAllBytes()); }
        check(scene.duration==4 && scene.id.equals(LinkVfx.KEY),"错误的连接召唤资源");
        var split=effect(scene,0x142,2,1);
        check(scene.layers.length==28,"样例箭头或固定三张素材残留");
        for (int mask=1;mask<512;mask++) {
            if ((mask&16)!=0) continue;
            int[] weights=new int[Integer.bitCount(mask)];
            Arrays.fill(weights,1);
            LinkVfx fx=effect(scene,mask,weights);
            check(lit(fx,3.5)==mask,"连接箭头方向错误："+mask);
            double[] last={-10}; int[] n={0};
            fx.cards(.53,(id,x,y,z,h,r,l)->{
                check(id==21 && h>0 && x-last[0]>.69*h,"素材重叠");
                n[0]++; last[0]=x;
            });
            check(n[0]==weights.length,"实际素材数错误");
        }
        check(lit(split,1.45)==0 && lit(split,1.7)==0x42 && lit(split,2.35)==0x142,"分流时序或不同对局串色");
        check(lit(effect(scene,1,1,1),3.4)==1,"额外素材多点亮了箭头");
        for (int i=0;i<=240;i++) {
            double t=i/60.; int[] n={0};
            split.cards(t,(id,x,y,z,h,r,land)->{
                check(Double.isFinite(x+y+z+h+r+land) && h>0 && (id==42)==(t>=3.02),"登场顺序");
                if (t>3.96) check(land>.95,"未落卡");
                n[0]++;
            });
            if (t>.45 && t<.78) check(n[0]==2,"两张素材不能变成三张");
            if (t>3.12 && t<4) check(n[0]==1,"结果卡数量");
            if (t>=4) check(n[0]==0,"播放结束未清理");
        }
        preview(split,effect(scene,0x21,1,1),effect(scene,0xaa,1,1,1,1));
        System.out.println("通过：连接召唤资源、255 种方向组合、分流时序、实际素材数及落卡");
    }

    private static void checkCombat() {
        var card=Board.JSON.fromJson("""
                {"slot":17,"code":40044918,"defense":true,
                 "combat":{"attack":2300,"defense":100,"printedAttack":1800,"printedDefense":300}}
                """,Board.Card.class);
        var line=com.mcduel.client.CombatText.format(card.combat(),true);
        check(line.getString().equals("2300 / 100") && card.defense(),"守备表示与守备数值混淆");
        check(line.getSiblings().get(0).getStyle().getColor().getValue()==0x5ff491,"加攻应显示绿色");
        check(line.getSiblings().get(2).getStyle().getColor().getValue()==0xff6770,"减守应显示红色");
        var link=new Board.Card(5,42,false,false,false,null,new Board.Combat(1500,null,1500,-1));
        var restored=Board.JSON.fromJson(Board.JSON.toJson(link),Board.Card.class);
        var attack=com.mcduel.client.CombatText.format(restored.combat(),true);
        check(attack.getString().equals("攻 1500") && attack.getSiblings().getFirst().getStyle().getColor().getValue()==0x66b7ff,
                "连接怪兽应只显示未变化的蓝色攻击力");
        check(new Board.Card(17,0,true,true,false,null,card.combat()).combat()==null,"里侧不能公开攻守");
        check(new Board.Card(7,42,false,false,false,null,card.combat()).combat()==null,"魔陷区不能显示攻守");
        System.out.println("通过：观战攻守同步、三种颜色、连接及里侧卡显示");
    }

    // Diagnostic contact sheet. Card-sized rectangles stand in for private player art.
    private static void preview(LinkVfx... rows) throws Exception {
        double[] times={.55,1.04,1.38,2.10,2.52,3.43};
        var image=new BufferedImage(300*times.length,300*rows.length,BufferedImage.TYPE_INT_RGB);
        Graphics2D g=image.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING,RenderingHints.VALUE_ANTIALIAS_ON);
        for (int row=0;row<rows.length;row++) for (int col=0;col<times.length;col++) {
            LinkVfx fx=rows[row]; double t=times[col];
            int cx=col*300+150,cy=row*300+150;
            g.setClip(cx-149,cy-149,298,298);
            g.setColor(new Color(0x080d21)); g.fillRect(cx-150,cy-150,300,300);
            LinkVfx.Vertex mesh=new LinkVfx.Vertex() {
                int i; final int[] xs=new int[4],ys=new int[4];
                public void put(double x,double y,double z,int color) {
                    xs[i]=cx+(int)Math.round(28*x); ys[i++]=cy-(int)Math.round(28*(y-LinkVfx.Y));
                    if(i==4) {g.setColor(new Color(color,true));g.fillPolygon(xs,ys,4);i=0;}
                }
            };
            fx.backdrop(t,mesh);
            fx.sparks(t,(x,y,s,c)->{
                int r=Math.max(1,(int)Math.round(s*14));
                g.setColor(new Color(c,true));g.fillRect(cx+(int)(x*28)-r,cy-(int)((y-LinkVfx.Y)*28)-r,r*2,r*2);
            });
            fx.foreground(t,mesh);
            fx.cards(t,(id,x,y,z,h,r,land)->{
                int w=(int)(9.6*h),v=(int)(14*h),u=cx+(int)(x*28);
                g.setColor(new Color(id==42?0x2458b0:0xae682d));g.fillRect(u-w,cy-v,2*w,2*v);
                g.setColor(Color.WHITE);g.drawRect(u-w,cy-v,2*w,2*v);g.drawRect(u-w+4,cy-v+6,2*w-8,2*w-8);
            });
        }
        g.dispose();
        Path dst=Files.createDirectories(Path.of("build/review"));
        ImageIO.write(image,"png",dst.resolve("link-check.png").toFile());
    }
}
