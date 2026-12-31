package com.mcduel.client;

import com.mcduel.card.CardFilter;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;

/** Optional search fields, local to one screen and independent of advanced filters. */
final class SearchScope {
    private boolean categories, descriptions;

    CardFilter.Search search(String query) {
        return new CardFilter.Search(query,categories,descriptions);
    }
    boolean expanded() { return categories || descriptions; }
    void reset() { categories=descriptions=false; }

    interface Targets {
        void add(int x,int y,int width,int height,Runnable click);
    }
    void draw(GuiGraphics g,Font font,int x,int y,int width,int mx,int my,Targets hits,Runnable refresh) {
        String types="类别/种族/属性", text="效果文本", prefix="同时搜索";
        int gap=10, labelWidth=font.width(types)+font.width(text)+28+gap;
        if (width>=labelWidth+font.width(prefix)+8) {
            g.drawString(font,prefix,x,y+4,TerminalPanel.SOFT,false);
            x+=font.width(prefix)+8;
        } else if (width<labelWidth) types="类别";
        check(g,font,x,y,mx,my,types,categories,hits,()->{categories=!categories; refresh.run();});
        check(g,font,x+font.width(types)+14+gap,y,mx,my,text,descriptions,hits,()->{descriptions=!descriptions; refresh.run();});
    }
    private void check(GuiGraphics g,Font font,int x,int y,int mx,int my,String label,boolean checked,Targets hits,Runnable click) {
        int w=14+font.width(label);
        boolean hover=mx>=x && mx<x+w && my>=y && my<y+15;
        int color=hover?TerminalPanel.WHITE:checked?TerminalPanel.CYAN:TerminalPanel.SOFT;
        g.fill(x,y+2,x+11,y+13,checked?TerminalPanel.CYAN:TerminalPanel.PANEL);
        g.renderOutline(x,y+2,11,11,hover?TerminalPanel.WHITE:color);
        if (checked) {
            for (int i=0;i<3;i++) g.fill(x+2+i,y+7+i,x+3+i,y+9+i,TerminalPanel.INK);
            for (int i=1;i<=4;i++) g.fill(x+4+i,y+9-i,x+5+i,y+11-i,TerminalPanel.INK);
        }
        g.drawString(font,label,x+14,y+4,color,false);
        hits.add(x,y,w,15,click);
    }
}
