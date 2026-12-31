package com.mcduel.client;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import java.util.ArrayList;
import java.util.List;

/** Shared palette, panel chrome and hit testing for the terminal and album. */
abstract class TerminalPanel extends Screen {
    static final int INK=0xff091423, PANEL=0xff102137, EDGE=0xff294764,
            WHITE=0xffedf6ff, SOFT=0xffa6bfd7, CYAN=0xff61e3ec, GOLD=0xffffcf79;
    final Screen parent;
    int left, right, top, bottom, mx, my;
    private record Hit(int x,int y,int w,int h,int button,Runnable action) {}
    private final List<Hit> hits=new ArrayList<>();

    TerminalPanel(String title, Screen parent) {
        super(Component.literal(title));
        this.parent=parent;
    }
    @Override public boolean isPauseScreen() { return false; }
    @Override public void onClose() { minecraft.setScreen(parent); }
    @Override public void renderBackground(GuiGraphics g,int x,int y,float dt) {
        g.fill(0,0,width,height,0xb2060e1c);
    }
    void begin(GuiGraphics g,int x,int y,float dt,int maxW,int maxH) {
        hits.clear(); mx=x; my=y;
        renderBackground(g,x,y,dt);
        left=Math.max(5,(width-maxW)/2); right=width-left;
        top=Math.max(5,(height-maxH)/2); bottom=height-top;
        g.fill(left-2,top+2,right+2,bottom+3,0x88020810);
        box(g,left,top,right,bottom,EDGE,INK);
        g.fill(left+1,top+1,right-1,top+26,PANEL);
        g.fill(left,top,left+32,top+2,CYAN);
    }
    void box(GuiGraphics g,int x,int y,int r,int b,int border,int fill) {
        g.fill(x,y,r,b,border); g.fill(x+1,y+1,r-1,b-1,fill);
    }
    void text(GuiGraphics g,String s,int x,int y,int color) { g.drawString(font,s,x,y,color,false); }
    void center(GuiGraphics g,String s,int cx,int y,int color) { text(g,s,cx-font.width(s)/2,y,color); }
    String fit(String s,int w) { return font.width(s)<=w?s:font.plainSubstrByWidth(s,w-font.width("…"))+"…"; }
    boolean inside(int x,int y,int w,int h) { return mx>=x && mx<x+w && my>=y && my<y+h; }
    void clearTargets() { hits.clear(); }
    void hit(int x,int y,int w,int h,Runnable action) { hit(x,y,w,h,0,action); }
    void hit(int x,int y,int w,int h,int button,Runnable action) { hits.add(new Hit(x,y,w,h,button,action)); }
    void button(GuiGraphics g,int x,int y,int w,int h,String label,boolean accent,Runnable action) {
        boolean active=action!=null, hover=active && inside(x,y,w,h);
        int edge=hover?WHITE:accent && active?CYAN:EDGE;
        box(g,x,y,x+w,y+h,edge,hover?0xff245272:accent && active?0xff104459:0xff172e47);
        center(g,label,x+w/2,y+(h-8)/2,!active?0xff71869e:accent&&!hover?CYAN:WHITE);
        if (active) hit(x,y,w,h,action);
    }
    @Override public boolean mouseClicked(double x,double y,int button) {
        for (var h:hits) {
            if (button==h.button && x>=h.x && x<h.x+h.w && y>=h.y && y<h.y+h.h) {
                hits.clear();
                com.mcduel.client.vfx.DuelAudio.tap();
                h.action.run(); return true;
            }
        }
        return super.mouseClicked(x,y,button);
    }
}
