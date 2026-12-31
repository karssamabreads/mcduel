package com.mcduel.client;

import com.mcduel.card.CardRules;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;

/** Draw at the right edge of the actual picture, independent of installed symbol fonts. */
final class CardBadges {
    private static final int RED=0xffda1833, PAPER=0xfffffaf0;
    static int color(int rarity) { return switch (rarity) {
        case 1 -> 0xffedb5ff; case 2 -> 0xffffcf55; default -> 0xffafe5ff;
    }; }
    static void draw(GuiGraphics g,Font f,int id,int x,int y,int w,int h) {
        if (id>0 && RuleClient.error.isEmpty()) draw(g,f,x,y,w,h,RuleClient.limit(id),RuleClient.rarity(id));
    }
    static void draw(GuiGraphics g,Font f,int x,int y,int w,int h,int limit,int rarity) {
        float scale=w<=13?.45f:w<24?.62f:w<40?.78f:w>=95?1.2f:1f;
        g.pose().pushPose();
        g.pose().translate(x+w,y,0);
        g.pose().scale(scale,scale,1);
        if (limit!=3) {
            disc(g,7,0xff491623); disc(g,6,RED); disc(g,5,PAPER);
            if (limit==0) {
                for (int i=0;i<9;i++) g.fill(-12+i,3+i,-9+i,5+i,RED);
            } else {
                String n=Integer.toString(limit);
                g.drawString(f,n,-7-f.width(n)/2,3,RED,false);
            }
        }
        int end=Math.round(h/scale), tint=color(rarity);
        String label=CardRules.RARITIES.get(rarity);
        int left=-f.width(label)-4;
        g.fill(left,end-11,0,end,0xff091124);
        g.fill(left,end-1,0,end,tint);
        g.drawString(f,label,left+2,end-10,tint,false);
        g.pose().popPose();
    }
    private static void disc(GuiGraphics g,int r,int color) {
        for (int i=0;i<r;) {
            int dx=span(r,i), next=i+1;
            while (next<r && span(r,next)==dx) next++;
            g.fill(-7-dx,7-next,-7+dx,7-i,color);
            g.fill(-7-dx,7+i,-7+dx,7+next,color);
            i=next;
        }
    }
    private static int span(int r,int row) { return (int)Math.round(Math.sqrt(r*r-(row+.5)*(row+.5))); }
}
