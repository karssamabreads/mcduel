package com.mcduel.client;

import com.mcduel.card.*;
import com.mcduel.network.RuleWire;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.network.PacketDistributor;
import java.util.*;

/** OP-only workspace. The live table is never mutated by an unconfirmed click. */
final class RuleEditor extends TerminalPanel {
    private final boolean rarity;
    private final List<String> labels;
    private final Map<Integer,Integer> groups, baseline=RuleClient.values;
    private final List<Integer> pool;
    private final List<Integer> shown=new ArrayList<>();
    private final SequencedSet<Integer> previews=new LinkedHashSet<>();
    private record Edit(int id,int value) {}
    private final Map<Integer,Edit> edits=new LinkedHashMap<>();
    private EditBox search;
    private final SearchScope scope=new SearchScope();
    private CardFilterDialog dialog;
    private CardFilter filter=new CardFilter();
    private String query="", status="";
    private boolean pending,discard,onlyChanged;
    private int page,pages;

    RuleEditor(boolean rarity,Map<Integer,Integer> groups) {
        super(rarity?"罕贵度设置":"禁限卡表编撰",null);
        this.rarity=rarity; this.groups=groups;
        labels=rarity?CardRules.RARITIES:CardRules.LIMITS;
        pool=groups.keySet().stream().sorted().toList();
    }
    @Override protected void init() {
        var hint=Component.literal("搜索卡名或卡号");
        search=new EditBox(font,0,0,110,17,hint);
        search.setMaxLength(64); search.setValue(query); search.setHint(hint);
        search.setResponder(s->{query=s;page=0;refresh();}); refresh();
    }
    private int key(int id) { return rarity?id:groups.get(id); }
    private int original(int id) {
        int bits=baseline.getOrDefault(id,3);
        return rarity?bits>>2:bits&3;
    }
    private int value(int id) {
        var edit=edits.get(key(id));
        return edit!=null?edit.value:original(id);
    }
    int limit(int id) { return rarity?RuleClient.limit(id):value(id); }
    int tier(int id) { return rarity?value(id):RuleClient.rarity(id); }
    private void refresh() {
        shown.clear(); clearTargets();
        var match=scope.search(query);
        var local=CardStore.snapshot();
        for (int id:pool) {
            if (onlyChanged && !edits.containsKey(key(id))) continue;
            if (!filter.accepts(limit(id),tier(id))) continue;
            var info=local.details.get(id);
            int type=info==null?0:info.type();
            if (filter.matches(type,info) && match.test(id,local.names.getOrDefault(id,""),type,info)) shown.add(id);
        }
    }
    private void change(int id,int next) {
        int key=key(id);
        if (next==original(id)) edits.remove(key);
        else if (edits.containsKey(key) || edits.size()<CardRules.MAX_CHANGES) edits.put(key,new Edit(id,next));
        else { status="单次修改已达上限，请先保存";return; }
        status=""; refresh();
    }
    private void save() {
        int[] data=new int[edits.size()*3]; int i=0;
        for (var e:edits.values()) {
            data[i++]=e.id; data[i++]=original(e.id); data[i++]=e.value;
        }
        pending=true; clearTargets();
        PacketDistributor.sendToServer(new RuleWire.Save(rarity,data));
    }
    void saved(String error) {
        pending=false;
        if (!error.isEmpty()) { status=error; return; }
        String file=rarity?CardConfig.RARITIES_FILE:CardConfig.LIMITS_FILE;
        minecraft.player.displayClientMessage(Component.literal("已保存 "+edits.size()+" 项修改至 config/mcduel/"+file+"，已同步全服"),false);
        super.onClose();
    }
    @Override public void render(GuiGraphics g,int x,int y,float dt) {
        begin(g,x,y,dt,670,440);
        if (dialog!=null || discard || pending) mx=my=-1;
        text(g,title.getString(),left+9,top+9,WHITE);
        text(g,"匹配 "+shown.size()+" / "+pool.size(),left+82,top+9,SOFT);
        button(g,right-112,top+5,62,17,"保存 "+edits.size(),true,edits.isEmpty()?null:this::save);
        button(g,right-46,top+5,39,17,"关闭",false,this::onClose);
        int bar=top+31;
        search.setPosition(left+9,bar); search.setWidth(right-left-178);
        if (dialog==null && !discard) search.render(g,mx,my,dt);
        button(g,right-164,bar,52,17,filter.count()==0?"筛选":"筛选 "+filter.count(),filter.count()>0,()->{
            dialog=new CardFilterDialog(font,filter,f->{filter=f;dialog=null;page=0;refresh();},this::onClose);
        });
        button(g,right-108,bar,61,17,"仅看修改",onlyChanged,()->{onlyChanged=!onlyChanged;page=0;refresh();});
        button(g,right-43,bar,36,17,"清空",false,()->{onlyChanged=false;filter=new CardFilter();scope.reset();search.setValue("");page=0;refresh();});
        scope.draw(g,font,left+9,bar+19,right-left-18,mx,my,this::hit,()->{page=0;refresh();search.setFocused(true);});
        int cols=right-left>=522?2:1, cell=(right-left-12)/cols;
        int listTop=bar+37, view=bottom-listTop-42, rows=Math.max(1,view/49), step=rows*cols, rh=view/rows;
        pages=Math.max(1,Math.ceilDiv(shown.size(),step)); page=Math.clamp(page,0,pages-1);
        String hint=rarity?"每个卡号单独设置，默认 R":"同名卡共用禁限，主卡、额外和副卡合计";
        for (int i=0;i<step && page*step+i<shown.size();i++) {
            int id=shown.get(page*step+i), lx=left+7+i%cols*cell, ty=listTop+i/cols*rh;
            boolean hover=inside(lx,ty,cell-3,rh-3), changed=edits.containsKey(key(id));
            box(g,lx,ty,lx+cell-3,ty+rh-3,changed?GOLD:hover?CYAN:EDGE,hover?0xff1b3751:PANEL);
            int ah=rh-9, aw=ah*7/10, ax=lx+4, ay=ty+3;
            previews.addLast(id); CollectionArt.ensurePreview(id);
            var tex=CollectionArt.texture(id);
            if (tex!=null) g.blit(tex,ax,ay,aw,ah,0f,0f,1,1,1,1);
            else { g.fill(ax,ay,ax+aw,ay+ah,INK);center(g,"?",ax+aw/2,ay+ah/2-4,SOFT); }
            CardBadges.draw(g,font,ax,ay,aw,ah,limit(id),tier(id));
            int start=ax+aw+6, w=lx+cell-8-start, n=value(id);
            String number="#"+id, name=CardStore.hasCard(id)?CardStore.name(id):"本地缺卡";
            Runnable inspect=()->minecraft.setScreen(new CollectionScreen(this,id));
            // Left click on the picture or name only. Right click anywhere on the row to inspect.
            hit(ax,ay,aw,ah,inspect);
            hit(start,ty+3,w,rh-28,inspect);
            hit(lx,ty,cell-3,rh-3,1,inspect);
            boolean inspectHover=inside(ax,ay,aw,ah) || inside(start,ty+3,w,rh-28);
            if (inspectHover) g.renderOutline(ax-1,ay-1,aw+2,ah+2,CYAN);
            text(g,fit(name,w-font.width(number)-6),start,ty+7,inspectHover?CYAN:WHITE);
            text(g,number,start+w-font.width(number),ty+7,changed?GOLD:SOFT);
            int bw=(w+3)/labels.size();
            for (int j=0;j<labels.size();j++) {
                int choice=j, bx=start+bw*j, by=ty+rh-25;
                int accent=rarity?CardBadges.color(j):j==3?CYAN:0xffff9391;
                boolean over=inside(bx,by,bw-3,17);
                box(g,bx,by,bx+bw-3,by+17,over?WHITE:n==j?accent:EDGE,n==j?accent:over?0xff245272:INK);
                center(g,labels.get(j),bx+(bw-3)/2,by+5,n==j?INK:SOFT);
                hit(bx,by,bw-3,17,()->change(id,choice));
            }
            if (hover) hint=(inspectHover?"点击查看详情":"右键查看详情")+"   ·   "+CardRules.LIMITS.get(limit(id))+"  ·  "+CardRules.RARITIES.get(tier(id))+"   "+name;
        }
        while (previews.size()>48) CollectionArt.releasePreview(previews.removeFirst());
        if (shown.isEmpty()) center(g,pool.isEmpty()?"主机尚未导入卡包":onlyChanged?"没有匹配的修改":"没有匹配的卡片",width/2,listTop+view/2,SOFT);
        center(g,fit(status.isEmpty()?hint:status,right-left-18),width/2,bottom-38,status.isEmpty()?SOFT:GOLD);
        button(g,width/2-96,bottom-23,48,17,"上一页",false,page>0?()->page--:null);
        center(g,(page+1)+" / "+pages,width/2,bottom-18,CYAN);
        button(g,width/2+48,bottom-23,48,17,"下一页",false,page+1<pages?()->page++:null);
        if (dialog!=null || discard || pending) {
            clearTargets(); mx=x; my=y; g.fill(0,0,width,height,0xd0030914);
            if (dialog!=null) dialog.render(g,width,height,x,y,dt);
            else if (pending) center(g,"正在保存…",width/2,height/2,CYAN);
            else {
                int cx=width/2,cy=height/2;
                box(g,cx-122,cy-37,cx+122,cy+37,EDGE,PANEL);
                center(g,"放弃 "+edits.size()+" 项未保存的修改？",cx,cy-20,GOLD);
                button(g,cx-102,cy+4,96,19,"继续编辑",true,this::onClose);
                button(g,cx+6,cy+4,96,19,"放弃修改",false,super::onClose);
            }
        }
    }
    @Override public void onClose() {
        clearTargets();
        if (pending) return;
        if (dialog!=null) dialog=null;
        else if (discard || !edits.isEmpty()) discard=!discard;
        else super.onClose();
    }
    @Override public boolean mouseScrolled(double x,double y,double dx,double dy) {
        if (dialog!=null) return dialog.scroll(dy);
        if (!pending && !discard && dy!=0) {page=Math.clamp(page+(dy<0?1:-1),0,Math.max(0,pages-1));clearTargets();}
        return true;
    }
    @Override public boolean mouseClicked(double x,double y,int button) {
        if (pending) return true;
        if (dialog!=null) return dialog.click(x,y,button);
        search.setFocused(!discard && search.isMouseOver(x,y));
        if (search.isFocused()) return search.mouseClicked(x,y,button);
        return super.mouseClicked(x,y,button);
    }
    @Override public boolean keyPressed(int key,int scan,int mods) {
        if (dialog!=null) return dialog.key(key,scan,mods);
        if (search.isFocused()) {
            if (key==256 || key==257 || key==335) search.setFocused(false); else search.keyPressed(key,scan,mods);
            return true;
        }
        return super.keyPressed(key,scan,mods);
    }
    @Override public boolean charTyped(char c,int mods) {
        return dialog!=null?dialog.typed(c,mods):search.isFocused() && search.charTyped(c,mods);
    }
    @Override public void removed() { previews.forEach(CollectionArt::releasePreview); previews.clear(); }
}
