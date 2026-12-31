package com.mcduel.client;

import com.mcduel.network.BoosterWire;
import com.mcduel.card.StructureDeck;
import java.util.List;
import java.util.ArrayList;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;

/** Both terminal and reverse lookup use the host catalogue. Keep the caller and scroll position. */
final class PackLookup extends TerminalPanel {
    private final int card;
    private int revision=-1,offset,capacity;
    private final ArrayList<BoosterWire.Header> matches=new ArrayList<>();
    private String status="",pending="";
    private boolean structures;
    private int structureOffset;
    private List<StructureDeck.Hit> decks;

    void refreshStructures() {
        if (!structures) return;
        decks=null;
        BoosterClient.request(BoosterWire.STRUCTURES,"",card);
    }
    void receive(BoosterWire.Structures result) {
        if (structures && result.card()==card) decks=result.hits();
    }

    PackLookup(Screen parent) { this(parent,0); }
    PackLookup(Screen parent,boolean structures) { this(parent,0); this.structures=structures; }
    PackLookup(Screen parent,int card) { super(card==0?"主机图鉴":"卡片来源",parent); this.card=card; }
    @Override protected void init() {
        clearTargets();
        refreshStructures();
        if (revision==BoosterClient.revision) return;
        revision=BoosterClient.revision;
        matches.clear(); pending="";
        if (card==0) {
            matches.addAll(BoosterClient.packs.values());
            status=matches.isEmpty()?"主机尚未配置卡包":"";
        } else {
            status="正在查询主机卡包…";
            BoosterClient.request(BoosterWire.LOOKUP,"",card);
        }
    }
    @Override public void tick() { if (revision!=BoosterClient.revision) init(); }
    private void open(BoosterWire.Header pack) {
        if (!pending.isEmpty()) return;
        pending=pack.id(); status="正在读取卡包…";
        BoosterClient.request(BoosterWire.CONTENTS,pending,0);
    }
    void receive(BoosterWire.Reply reply) {
        if (reply.action()==BoosterWire.CONTENTS) {
            if (pending.isEmpty() || !pending.equals(reply.id())) return;
            if (revision!=BoosterClient.revision) { init(); return; }
            var pack=BoosterClient.packs.get(pending);
            pending=""; status=reply.message();
            if (!status.isEmpty()) return;
            // All host IDs have already arrived in the paged rule sync. Avoid a second, unbounded reply.
            int[] cards=pack!=null && pack.fullPool()?RuleClient.library().stream().mapToInt(Integer::intValue).toArray():reply.data();
            if (pack==null || pack.size()!=cards.length) { status="卡包已更新，请重新查询"; return; }
            minecraft.setScreen(new CollectionScreen(this,pack,cards));
            return;
        }
        if (card==0 || !reply.id().equals(Integer.toString(card))) return;
        matches.clear();
        revision=BoosterClient.revision;
        var headers=new ArrayList<>(BoosterClient.packs.values());
        for (int index:reply.data()) if (index>=0 && index<headers.size()) matches.add(headers.get(index));
        status=!reply.message().isBlank()?reply.message():matches.isEmpty()?"没有任何卡包收录该卡":"";
    }
    @Override public void render(GuiGraphics g,int x,int y,float dt) {
        begin(g,x,y,dt,485,440);
        text(g,title.getString(),left+11,top+9,CYAN);
        button(g,left+68,top+5,65,16,card==0?"卡包图鉴":"收录卡包",!structures,()->structures=false);
        button(g,left+137,top+5,65,16,card==0?"预组图鉴":"收录预组",structures,pending.isEmpty()?()->{
            structures=true; refreshStructures();
        }:null);
        button(g,right-49,top+5,40,16,"返回",false,this::onClose);
        String label=card==0?(structures?"全部预组  ·  只读":"全部卡包"):CardNames.name(card)+"   #"+card;
        text(g,fit(label,right-left-90),left+12,top+35,GOLD);
        int size=structures?(decks==null?0:decks.size()):matches.size();
        String count=structures && decks==null?"查询中…":"共 "+size+(structures?" 套":" 包");
        text(g,count,right-12-font.width(count),top+35,SOFT);
        capacity=Math.max(1,(bottom-top-73)/49);
        int start=Math.clamp(structures?structureOffset:offset,0,Math.max(0,size-capacity));
        if (structures) {
            if (decks!=null) structureOffset=start;
        } else offset=start;
        if (size==0) center(g,structures?(decks==null?"正在查询主机预组…":card==0?"主机尚未配置预组":"没有任何预组收录该卡"):status,width/2,height/2,WHITE);
        for (int i=0;i<capacity && i+start<size;i++) {
            if (structures) {
                structureRow(g,decks.get(i+start),top+50+i*49);
                continue;
            }
            var p=matches.get(i+offset);
            int row=top+50+i*49, w=right-left-20;
            boolean hover=inside(left+10,row,w,46) && pending.isEmpty();
            box(g,left+10,row,right-10,row+46,hover?CYAN:EDGE,hover?0xff193953:PANEL);
            BoosterRenderer.front(g,p.cover(),left+15,row+3,20,40);
            text(g,fit(p.name(),w-106),left+43,row+10,WHITE);
            String line=(p.fullPool()?"全卡池 · ":"")+p.size()+" 种卡片  ·  "+(p.problem().isEmpty()?"每包 5 张":p.problem());
            text(g,fit(line,w-106),left+43,row+27,p.problem().isEmpty()?SOFT:GOLD);
            box(g,right-77,row+14,right-17,row+32,hover?WHITE:CYAN,0xff104459);
            center(g,p.id().equals(pending)?"读取中…":"查看卡片",right-47,row+19,hover?WHITE:CYAN);
            if (pending.isEmpty()) hit(left+10,row,w,46,()->open(p));
        }
        if (size>capacity) {
            int span=capacity*49-3, thumb=Math.max(8,span*capacity/size);
            int pos=top+50+(span-thumb)*start/(size-capacity);
            g.fill(right-7,pos,right-4,pos+thumb,CYAN);
        }
        String hint=structures || status.isEmpty() || matches.isEmpty()?"滚轮浏览   ·   右键或 Esc 返回":status;
        center(g,fit(hint,right-left-16),width/2,bottom-15,SOFT);
    }
    private void structureRow(GuiGraphics g,StructureDeck.Hit deck,int y) {
        boolean hover=inside(left+10,y,right-left-20,46);
        box(g,left+10,y,right-10,y+46,hover?CYAN:EDGE,hover?0xff193953:PANEL);
        var art=CollectionArt.GRID.texture(deck.cover());
        g.blit(art==null?BoosterPanel.BACK:art,left+15,y+4,26,38,0f,0f,1,1,1,1);
        String amount=(card==0?"共 ":"收录 × ")+deck.total()+" 张";
        text(g,fit(deck.name(),right-left-136-font.width(amount)),left+49,y+10,WHITE);
        text(g,amount,right-84-font.width(amount),y+10,GOLD);
        String zones="主卡组 "+deck.main()+"   ·   额外 "+deck.extra()+"   ·   副卡组 "+deck.side();
        text(g,fit(zones,right-left-130),left+49,y+27,SOFT);
        box(g,right-77,y+14,right-17,y+32,hover?WHITE:0xff467367,0xff133f39);
        center(g,"查看卡片",right-47,y+19,hover?WHITE:0xff93f3bc);
        hit(left+10,y,right-left-20,46,()->minecraft.setScreen(new StructurePreview(this,deck)));
    }
    @Override public boolean mouseScrolled(double x,double y,double dx,double dy) {
        if (structures) structureOffset-=(int)Math.signum(dy); else offset-=(int)Math.signum(dy);
        clearTargets(); return true;
    }
    @Override public boolean mouseClicked(double x,double y,int button) {
        if (button==1) { onClose(); return true; }
        return super.mouseClicked(x,y,button);
    }
}
