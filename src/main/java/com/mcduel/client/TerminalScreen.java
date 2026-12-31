package com.mcduel.client;

import com.mcduel.card.CardRules;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.resources.ResourceLocation;

/** Portrait home screen. All statistics come from the host, not the local card pack. */
final class TerminalScreen extends TerminalPanel {
    private static final ResourceLocation DECK=icon("gui/deck_box"), COLLECTION=icon("item/card"), STRUCTURE=icon("item/structure_box_0");
    private static final int CORAL=0xffff8994;
    private final int[] counts=new int[3];
    private int revision=-1;
    private static ResourceLocation icon(String path) { return ResourceLocation.fromNamespaceAndPath("mcduel","textures/"+path+".png"); }
    TerminalScreen() { super("决斗者信息终端",null); }
    private void round(GuiGraphics g,int x,int y,int r,int b,int c) {
        g.fill(x+5,y,r-5,y+2,c); g.fill(x+2,y+2,r-2,y+5,c);
        g.fill(x,y+5,r,b-5,c); g.fill(x+2,b-5,r-2,b-2,c); g.fill(x+5,b-2,r-5,b,c);
    }
    @Override public void render(GuiGraphics g,int x,int y,float dt) {
        clearTargets(); mx=x; my=y; renderBackground(g,x,y,dt);
        if (revision!=RuleClient.revision) {
            revision=RuleClient.revision; java.util.Arrays.fill(counts,0);
            for (int bits:RuleClient.values.values()) if ((bits&3)<3) counts[bits&3]++;
        }
        int cx=width/2;
        left=cx-112; right=cx+112; top=Math.max(7,(height-314)/2); bottom=height-top;
        int h=bottom-top;
        round(g,left-3,top-2,right+3,bottom+4,0xff050914);
        round(g,left-2,top-2,right+2,bottom+2,0xff567493);
        round(g,left-1,top-1,right+1,bottom+1,0xff050b17);
        round(g,left+2,top+2,right-2,bottom-2,0xff101d37);
        g.fillGradient(left+2,top+9,right-2,bottom-10,0xff163955,0xff10172d);
        // Angular light bands echo the terminal's beveled blue shell.
        for (int i=0;i<55;i++) {
            int end=right-3-i*2;
            g.fill(Math.max(left+3,end-78),top+24+i*2,end,top+26+i*2,0x1812edff);
            g.fill(end-3,top+24+i*2,end,top+26+i*2,0x2951f5ff);
        }
        int minutes=minecraft.level==null?0:(int)((minecraft.level.getDayTime()+6000)%24000)*60/1000;
        text(g,String.format(java.util.Locale.ROOT,"%02d:%02d",minutes/60,minutes%60),left+14,top+10,WHITE);
        g.fill(cx-17,top+9,cx+17,top+13,INK); g.fill(cx+21,top+9,cx+25,top+13,0xff82dce9);
        for (int i=0;i<4;i++) g.fill(right-29+4*i,top+15-i*2,right-26+4*i,top+18,CYAN);
        int titleY=top+28+(h-226)/7;
        center(g,title.getString(),cx,titleY,WHITE);
        int iy=titleY+21+(h-226)/5;
        app(g,cx-78,iy,DECK,"组卡",CYAN,0xff113e59,()->minecraft.setScreen(new DeckScreen(this)));
        app(g,cx-26,iy,COLLECTION,"卡片目录",GOLD,0xff483524,()->minecraft.setScreen(new CollectionScreen(this)));
        app(g,cx+26,iy,null,"卡包图鉴",0xff93f3bc,0xff133f39,()->minecraft.setScreen(new PackLookup(this)));
        app(g,cx+78,iy,STRUCTURE,"预组图鉴",CORAL,0xff492538,()->minecraft.setScreen(new PackLookup(this,true)));
        int sy=bottom-97-(h-226)/6;
        boolean over=inside(left+13,sy,198,58);
        round(g,left+13,sy,right-13,sy+58,over?CYAN:EDGE);
        round(g,left+14,sy+1,right-14,sy+57,over?0xff12344b:INK);
        text(g,"主机禁限卡表",left+23,sy+8,WHITE);
        text(g,"查看  >",right-58,sy+8,CYAN);
        if (RuleClient.error.isEmpty()) {
            for (int i=0;i<3;i++) {
                int axis=cx+61*(i-1);
                if (i!=0) g.fill(axis-31,sy+25,axis-30,sy+50,EDGE);
                center(g,Integer.toString(counts[i]),axis,sy+24,i==0?CORAL:i==1?GOLD:CYAN);
                center(g,CardRules.LIMITS.get(i),axis,sy+39,SOFT);
            }
        } else center(g,"主机规则文件格式错误",cx,sy+32,CORAL);
        hit(left+13,sy,198,58,this::banlist);
        boolean close=inside(cx-45,bottom-31,90,28);
        center(g,"关闭",cx,bottom-27,close?WHITE:SOFT);
        g.fill(cx-26,bottom-12,cx+26,bottom-9,close?CYAN:WHITE);
        hit(cx-45,bottom-31,90,28,this::onClose);
    }
    private void banlist() { minecraft.setScreen(new CollectionScreen(this,true)); }
    private void app(GuiGraphics g,int x,int y,ResourceLocation icon,String label,int tint,int surface,Runnable action) {
        boolean hover=inside(x-25,y-4,50,64);
        int ty=hover?y-2:y;
        round(g,x-22,ty+2,x+22,ty+46,0xff0b1729);
        round(g,x-22,ty,x+22,ty+44,hover?WHITE:tint);
        round(g,x-21,ty+1,x+21,ty+43,surface);
        if (icon==STRUCTURE) g.blit(icon,x-12,ty+4,24,36,460f,0f,326,500,1024,1024);
        else if (icon!=null) g.blit(icon,x-17,ty+5,34,34,0f,0f,64,64,64,64);
        else {
            int cover=BoosterClient.packs.isEmpty()?0:BoosterClient.packs.values().iterator().next().cover();
            BoosterRenderer.front(g,cover,x-9,ty+4,18,36);
        }
        center(g,label,x,y+50,hover?tint:WHITE);
        hit(x-25,y-4,50,64,action);
    }
}
