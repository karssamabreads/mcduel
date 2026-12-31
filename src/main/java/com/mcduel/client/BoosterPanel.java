package com.mcduel.client;

import com.mcduel.card.CardStore;
import com.mcduel.network.BoosterWire;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.resources.ResourceLocation;

abstract class BoosterPanel extends TerminalPanel {
    static final ResourceLocation BACK=ResourceLocation.fromNamespaceAndPath("mcduel","textures/arena/card_back.png");
    int amount=1;
    String status="",hover="";
    boolean waiting;
    BoosterPanel(String title) { super(title,null); }
    abstract void receive(BoosterWire.Reply msg);
    void request(int action,String id,int value) {
        waiting=true; clearTargets(); status="";
        BoosterClient.request(action,id,value);
    }
    void inspect(int id) { minecraft.setScreen(new CollectionScreen(this,id)); }
    String cardName(int id) { return CardStore.name(id); }
    void picture(GuiGraphics g,int id,int x,int y,int w,int h) {
        var tex=(h>144?CollectionArt.HELD:CollectionArt.GRID).texture(id);
        if (tex!=null) g.blit(tex,x,y,w,h,0f,0f,1,1,1,1);
        else {
            box(g,x,y,x+w,y+h,EDGE,PANEL);
            if (w>=18) center(g,fit(cardName(id),w-4),x+w/2,y+h/2-5,WHITE);
            if (w>=64) center(g,"#"+id,x+w/2,y+h/2+8,SOFT);
        }
    }
    void quantity(GuiGraphics g,int x,int y,int max) {
        amount=Math.clamp(amount,1,Math.max(1,max));
        int extra=max>=100?12:0;
        button(g,x,y,17,17,"-",false,amount>1?()->amount=Math.max(1,amount-stride()):null);
        center(g,"×"+amount,x+31+extra/2,y+5,GOLD); x+=extra;
        button(g,x+45,y,17,17,"+",false,amount<max?()->amount=Math.min(max,amount+stride()):null);
        button(g,x+65,y,23,17,"10",amount==10,max>=10?()->amount=10:null);
        button(g,x+91,y,28,17,"最多",amount==max,max>0?()->amount=max:null);
    }
    private int stride() { return hasControlDown()?100:hasShiftDown()?10:1; }
    void waitOverlay(GuiGraphics g) {
        clearTargets(); g.fill(left,top,right,bottom,0xcc060e1c);
        center(g,"正在等待主机…",width/2,height/2-4,CYAN);
    }
    static class Page {
        int index,last;
        int start(int count,int capacity) {
            last=Math.max(0,Math.ceilDiv(count,capacity)-1); turn(0); return index*capacity;
        }
        void turn(int n) { index=Math.clamp(index+n,0,last); }
        void draw(BoosterPanel p,GuiGraphics g,int cx,int y) {
            p.button(g,cx-61,y,26,16,"<",false,index>0?()->turn(-1):null);
            p.center(g,(index+1)+" / "+(last+1),cx,y+4,SOFT);
            p.button(g,cx+35,y,26,16,">",false,index<last?()->turn(1):null);
        }
    }
}
