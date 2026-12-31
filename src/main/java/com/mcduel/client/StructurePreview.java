package com.mcduel.client;

import com.mcduel.card.StructureDeck;
import java.util.*;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;

/** A public recipe snapshot, deliberately independent of the editable deck and inventory. */
final class StructurePreview extends TerminalPanel {
    private static final String[] ZONES={"主卡组","额外卡组","副卡组"};
    private final StructureDeck.Hit recipe;
    private final List<List<Map.Entry<Integer,Integer>>> cards=new ArrayList<>();
    private final int[] scroll=new int[3];
    private int zone, max;

    StructurePreview(Screen parent,com.mcduel.card.DeckBook.Entry entry) {
        this(parent,new StructureDeck.Hit(entry.name(),entry.cover(),entry.deck(),0));
    }
    StructurePreview(Screen parent,StructureDeck.Hit recipe) {
        super(recipe.name(),parent);
        this.recipe=recipe;
        int first=-1;
        for (int i=0;i<3;i++) {
            var counts=new LinkedHashMap<Integer,Integer>();
            for (int id:recipe.deck().zone(i)) counts.merge(id,1,Integer::sum);
            var items=new ArrayList<>(counts.entrySet());
            if (recipe.card()>0 && counts.containsKey(recipe.card()))
                items.sort(Comparator.comparing(e->e.getKey()!=recipe.card()));
            if (first<0 && (recipe.card()==0?!items.isEmpty():counts.containsKey(recipe.card()))) first=i;
            cards.add(items);
        }
        zone=Math.max(0,first);
    }
    @Override protected void init() { clearTargets(); }
    @Override public void render(GuiGraphics g,int x,int y,float dt) {
        begin(g,x,y,dt,538,432);
        int w=right-left;
        text(g,fit(recipe.name(),w-114),left+10,top+9,WHITE);
        text(g,"只读",right-80,top+9,GOLD);
        button(g,right-49,top+5,40,16,"返回",false,this::onClose);
        int tab=(w-16)/3;
        for (int i=0;i<3;i++) {
            int target=i;
            var ids=recipe.deck().zone(i);
            String label=ZONES[i]+"  "+ids.size();
            if (recipe.card()>0 && ids.contains(recipe.card())) label+=" ◆";
            button(g,left+9+i*tab,top+32,tab-3,18,label,zone==i,()->zone=target);
        }
        var list=cards.get(zone);
        int cols=Math.max(1,(w-20)/69), rows=Math.max(1,(bottom-top-83)/100);
        int step=(w-20)/cols, start=top+58;
        max=Math.max(0,(list.size()+cols-1)/cols-rows);
        int offset=scroll[zone]=Math.clamp(scroll[zone],0,max);
        if (list.isEmpty()) center(g,"此分区没有卡片",width/2,height/2,SOFT);
        String hint=recipe.card()==0?"点击卡片查看详情   ·   滚轮浏览   ·   右键返回":"金框标出查询卡片   ·   点击查看详情   ·   右键返回";
        for (int i=0;i<rows*cols && i+offset*cols<list.size();i++) {
            var entry=list.get(i+offset*cols);
            int id=entry.getKey(), cx=left+10+i%cols*step+step/2, cy=start+i/cols*100;
            boolean hover=inside(cx-30,cy,60,96), match=id==recipe.card();
            int tint=match?GOLD:hover?CYAN:EDGE;
            box(g,cx-29,cy,cx+29,cy+83,tint,PANEL);
            var art=CollectionArt.GRID.texture(id);
            g.blit(art==null?BoosterPanel.BACK:art,cx-27,cy+2,54,79,0f,0f,1,1,1,1);
            String copies="×"+entry.getValue();
            int span=font.width(copies)+8;
            box(g,cx+29-span,cy+68,cx+29,cy+83,tint,INK);
            center(g,copies,cx+29-span/2,cy+72,match?GOLD:WHITE);
            String name=CardNames.name(id);
            center(g,fit(name,step-4),cx,cy+86,hover?CYAN:match?GOLD:SOFT);
            if (hover) hint=name+"   #"+id+"   ·   "+entry.getValue()+" 张";
            hit(cx-30,cy,60,96,()->minecraft.setScreen(new CollectionScreen(this,id)));
        }
        if (max>0) {
            int bar=rows*100-4, thumb=bar*rows/(rows+max), pos=start+(bar-thumb)*offset/max;
            g.fill(right-7,pos,right-4,pos+thumb,CYAN);
        }
        center(g,fit(hint,w-16),width/2,bottom-16,SOFT);
    }
    @Override public boolean mouseScrolled(double x,double y,double dx,double dy) {
        scroll[zone]=Math.clamp(scroll[zone]-(int)Math.signum(dy),0,max);
        clearTargets(); return true;
    }
    @Override public boolean mouseClicked(double x,double y,int button) {
        if (button==1) { onClose(); return true; }
        return super.mouseClicked(x,y,button);
    }
}
