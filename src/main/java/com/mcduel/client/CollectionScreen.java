package com.mcduel.client;

import com.mcduel.card.CardConfig;
import com.mcduel.card.CardFilter;
import com.mcduel.card.CardOrder;
import com.mcduel.card.CardRules;
import com.mcduel.card.CardStore;
import com.mcduel.network.BoosterWire;
import com.mcduel.network.CollectionSyncPayload.Entry;
import net.minecraft.Util;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import java.util.LinkedHashSet;
import java.util.List;

/** The gallery and its detail view share one server snapshot, but have independent scroll positions. */
public final class CollectionScreen extends TerminalPanel {
    private static final int COLS=5;
    private List<Entry> owned=List.of(), cards=List.of();
    private EditBox search;
    private final SearchScope scope=new SearchScope();
    private String query="";
    private CardFilter filter=new CardFilter();
    private CardFilterDialog dialog;
    private final LinkedHashSet<Integer> previews=new LinkedHashSet<>();
    private int total, hidden, selected, copies, ownership;
    private static final String[] OWNERSHIP={"全部","已拥有","未拥有"};
    private List<Integer> directory=List.of();
    private BoosterWire.Header pack;
    private int packRevision;
    private CardStore.Snapshot snapshot;
    private boolean directoryMode() { return zone==null && !banlist; }
    private double galleryScroll, detailScroll;
    private int galleryMax, detailMax, step;

    private final String zone;
    private final int fieldCard;
    private final java.util.function.BooleanSupplier live;
    private boolean materials,banlist;
    private int revision=-1;
    CollectionScreen(Screen parent) { this(parent,false); }
    CollectionScreen(Screen parent,boolean banlist) {
        super(banlist?"禁限卡表":"卡片目录",parent); zone=null; fieldCard=0; live=null;
        this.banlist=banlist;
    }
    /** A pack is a fixed host-supplied subset, not the player's owned cards or the full library. */
    CollectionScreen(PackLookup parent,BoosterWire.Header pack,int[] contents) {
        this(parent,false);
        this.pack=pack;
        packRevision=BoosterClient.revision;
        directory=java.util.Arrays.stream(contents).boxed().toList();
    }
    /** Reuse the spectator detail page without inventory actions or a public pile. */
    CollectionScreen(TerminalPanel editor,int id) {
        super("卡片详情",editor);
        zone=editor.getTitle().getString(); fieldCard=selected=id; live=null;
    }
    /** A read-only snapshot, built exclusively from the redacted public board. */
    private java.util.function.Supplier<com.mcduel.world.Board.Card> currentCard;
    public CollectionScreen(String zone,int fieldCard,int[] ids,java.util.function.BooleanSupplier live,
                            java.util.function.Supplier<com.mcduel.world.Board.Card> currentCard) {
        super(zone,null);
        this.currentCard=currentCard;
        this.zone=zone; this.fieldCard=selected=fieldCard; this.live=live;
        owned=cards=java.util.Arrays.stream(ids).filter(id->id>0).mapToObj(id->new Entry(id,1)).toList();
    }
    @Override public void tick() {
        if (pack!=null && packRevision!=BoosterClient.revision) super.onClose();
        else if (live!=null && !live.getAsBoolean()) super.onClose();
        else if (revision!=RuleClient.revision) onSync();
    }
    @Override protected void init() {
        var hint=Component.literal("搜索卡名或卡号");
        search=new EditBox(font,0,0,120,17,hint);
        search.setMaxLength(64);
        search.setValue(query);
        search.setHint(hint);
        search.setResponder(s->{query=s;refilter(true);});
        onSync();
        if (zone==null && !banlist) CollectionClient.request();
    }
    public void onSync() {
        boolean rebuild=revision!=RuleClient.revision || snapshot!=CardStore.snapshot();
        revision=RuleClient.revision;
        if (zone!=null) { refilter(false); return; }
        if (banlist) {
            owned=RuleClient.values.keySet().stream().filter(id->RuleClient.limit(id)<3)
                    .sorted(java.util.Comparator.comparingInt((Integer id)->RuleClient.limit(id)).thenComparingInt(id->id))
                    .map(id->new Entry(id,1)).toList();
            refilter(false); return;
        }
        if (rebuild) {
            snapshot=CardStore.snapshot();
            if (pack!=null) {
                directory=CardOrder.ordered(directory,snapshot.rules,snapshot.details,snapshot.names,RuleClient::rarity);
            } else {
                var ids=new LinkedHashSet<>(RuleClient.values.keySet());
                if (ids.isEmpty() && !RuleClient.synced) ids.addAll(snapshot.names.keySet());
                var sorted=new java.util.ArrayList<Integer>();
                for (int id:CardOrder.catalogue(snapshot.rules,snapshot.details,snapshot.names))
                    if (ids.remove(id)) sorted.add(id);
                sorted.addAll(ids.stream().sorted().toList());
                directory=List.copyOf(sorted);
            }
            hidden=(int)directory.stream().filter(id->!CardStore.hasCard(id)).count();
        }
        var counts=new java.util.HashMap<Integer,Integer>();
        for (var e:CollectionClient.entries()) counts.put(e.cardId(),e.count());
        owned=directory.stream().map(id->new Entry(id,counts.getOrDefault(id,0))).toList();
        copies=counts.getOrDefault(selected,0);
        refilter(false);
    }
    private boolean filtering() { return ownership!=0 || !query.isBlank() || filter.count()!=0; }
    private void refilter(boolean resetScroll) {
        if (resetScroll) galleryScroll=0;
        clearTargets();
        var local=CardStore.snapshot();
        var text=scope.search(query);
        cards=!filtering()?owned:owned.stream().filter(entry->{
            if (ownership==1 && entry.count()==0 || ownership==2 && entry.count()>0) return false;
            int id=entry.cardId();
            var info=local.details.get(id);
            int type=info==null?0:info.type();
            return filter.accepts(RuleClient.limit(id),RuleClient.rarity(id)) && filter.matches(type,info)
                    && text.test(id,local.names.getOrDefault(id,""),type,info);
        }).toList();
        total=cards.stream().mapToInt(Entry::count).sum();
    }
    @Override public void removed() {
        previews.forEach(CollectionArt::releasePreview);
        previews.clear();
    }
    @Override public void onClose() {
        clearTargets();
        if (dialog!=null) { dialog=null; return; }
        if (selected!=0 && (fieldCard==0 || materials)) selected=0;
        else if (materials) { materials=false; selected=fieldCard; detailScroll=0; }
        else super.onClose();
    }
    @Override public void render(GuiGraphics g,int x,int y,float dt) {
        begin(g,x,y,dt,610,456);
        if (dialog!=null) { mx=-1; my=-1; }
        if (selected==0) gallery(g,dt); else detail(g);
        if (dialog!=null) {
            clearTargets();
            g.fill(0,0,width,height,0xd0030914);
            dialog.render(g,width,height,x,y,dt);
        }
    }
    private void gallery(GuiGraphics g,float dt) {
        if (zone!=null) {
            text(g,fit((materials?"超量素材":zone)+"   ·   公开 "+cards.size()+" 张",right-left-62),left+10,top+9,CYAN);
        } else if (banlist) {
            text(g,"禁限卡表   ·   "+cards.size()+" 种",left+10,top+9,WHITE);
            for (int i=0;i<3;i++) {
                int bit=1<<i;
                button(g,right-175+i*43,top+5,40,16,com.mcduel.card.CardRules.LIMITS.get(i),(filter.limits&bit)!=0,()->{
                    filter.limits^=bit;refilter(true);
                });
            }
        } else if (pack!=null) packHeader(g);
        else libraryHeader(g);
        searchBar(g,dt);
        button(g,right-40,top+5,34,16,parent==null && !materials?"关闭":"返回",false,this::onClose);
        paintGrid(g);
    }
    private void packHeader(GuiGraphics g) {
        int x=right-45-4*32;
        text(g,fit(pack.name(),x-left-50),left+10,top+9,GOLD);
        text(g,"罕贵度",x-34,top+9,SOFT);
        // Quick buttons edit the same mask as the deck builder's advanced filter.
        button(g,x,top+5,30,16,"全部",filter.rarities==0,()->{filter.rarities=0;refilter(true);});
        for (int i=0;i<CardRules.RARITIES.size();i++) {
            int bit=1<<i;
            button(g,x+32*(i+1),top+5,30,16,CardRules.RARITIES.get(i),(filter.rarities&bit)!=0,()->{
                filter.rarities^=bit; refilter(true);
            });
        }
    }
    private void libraryHeader(GuiGraphics g) {
        text(g,"卡片目录",left+10,top+9,WHITE);
        boolean small=right-left<380;
        String count=(filtering()&&!small?"匹配 ":"")+cards.size()+" 种 / "+total+" 张";
        int deckX=right-(small?154:174);
        text(g,fit(count,deckX-left-60),left+56,top+9,filtering()?GOLD:CYAN);
        button(g,deckX,top+5,34,16,"组卡",false,()->minecraft.setScreen(new DeckScreen(this)));
        button(g,deckX+38,top+5,small?34:54,16,small?"目录":"卡包目录",false,()->{
            CardConfig.initialize(); Util.getPlatform().openPath(CardStore.root());
        });
        button(g,right-78,top+5,34,16,"刷新",false,()->{
            CardNames.reload(); CollectionArt.reload(); previews.clear(); onSync(); CollectionClient.request();
        });
    }
    private void searchBar(GuiGraphics g,float dt) {
        int y=top+30, clearX=right-45, filterX=clearX-60, typeX=filterX-114;
        boolean quick=right-left>=(directoryMode()?485:380);
        int end=quick?typeX:filterX;
        if (directoryMode()) {
            end-=112;
            for (int i=0;i<3;i++) {
                int n=i;
                button(g,end+37*i,y,35,17,OWNERSHIP[i],ownership==i,()->{ ownership=n; refilter(true); });
            }
        }
        search.setPosition(left+10,y);
        search.setWidth(end-left-15);
        // Do not paint the input's raised hint over the modal.
        if (dialog==null) search.render(g,mx,my,dt);
        if (quick) for (int i=0;i<CardFilter.TYPES.length;i++) {
            int bit=1<<i;
            button(g,typeX+i*38,y,34,17,CardFilter.TYPES[i],(filter.types&bit)!=0,()->{
                filter.types^=bit; refilter(true);
            });
        }
        int n=filter.count();
        button(g,filterX,y,56,17,n==0?"筛选":"筛选 "+n,n>0,()->{
            dialog=new CardFilterDialog(font,filter,next->{
                filter=next; dialog=null; refilter(true);
            },this::onClose);
        });
        scope.draw(g,font,left+10,y+19,right-left-20,mx,my,this::hit,()->{refilter(true); search.setFocused(true);});
        button(g,clearX,y,35,17,"清空",false,filtering() || !query.isEmpty() || scope.expanded()?()->{
            ownership=0; filter=new CardFilter(); scope.reset();
            if (query.isEmpty()) refilter(true); else search.setValue("");
        }:null);
    }
    private int packSidebar(GuiGraphics g,int start,int end) {
        int w=Math.clamp((right-left)/5,70,120), x=left+7, cx=x+w/2;
        box(g,x,start,x+w,end-3,EDGE,PANEL);
        int artW=Math.min(w-16,(end-start-51)/2);
        int artY=start+7+(end-start-51-artW*2)/2;
        BoosterRenderer.front(g,pack.cover(),cx-artW/2,artY,artW,artW*2);
        g.fill(x+7,end-38,x+w-7,end-37,EDGE);
        center(g,"共 "+pack.size()+" 种",cx,end-32,SOFT);
        center(g,"匹配 "+cards.size(),cx,end-18,CYAN);
        return x+w;
    }
    private void paintGrid(GuiGraphics g) {
        int start=top+67, end=bottom-21, view=end-start;
        int gridLeft=pack==null?left:packSidebar(g,start,end);
        int cols=pack==null?COLS:Math.clamp((right-gridLeft-20)/67,3,COLS);
        int cell=(right-gridLeft-20)/cols, origin=(gridLeft+right-cols*cell)/2-2;
        int row=Math.min(Math.min(145,(cell-12)*72/50+29),view/2);
        int artH=row-30, artW=artH*50/72;
        int rows=(cards.size()+cols-1)/cols;
        galleryMax=Math.max(0,row*rows-view);
        galleryScroll=Math.clamp(galleryScroll,0,galleryMax);
        step=row/2;
        int offset=(int)galleryScroll;
        String focus=null;
        g.enableScissor(gridLeft+2,start,right-6,end);
        for (int i=offset/row*cols; i<cards.size(); i++) {
            int y=start+(i/cols)*row-offset;
            if (y>=end) break;
            Entry entry=cards.get(i);
            int id=entry.cardId(), x=origin+i%cols*cell, cx=x+cell/2;
            int lo=Math.max(start,y), hi=Math.min(end,y+row-3);
            boolean hover=inside(x+2,lo,cell-4,hi-lo);
            box(g,x+2,y,x+cell-2,y+row-3,hover?CYAN:EDGE,hover?0xff193953:PANEL);
            art(g,id,cx-artW/2,y+3,artW,artH,true);
            if (directoryMode() && (pack==null || entry.count()>0)) {
                if (entry.count()==0 && !hover) g.fill(cx-artW/2,y+3,cx-artW/2+artW,y+3+artH,0x69071524);
                String badge=entry.count()==0?"未拥有":entry.count()>99?"99+":"×"+entry.count();
                g.fill(x+3,y+2,x+font.width(badge)+7,y+14,0xee0b1728);
                text(g,badge,x+5,y+4,GOLD);
            }
            String name=CardNames.name(id);
            if (hover) focus=live!=null?name:name+"  ·  #"+id+"  ·  "+RuleClient.label(id)+(zone==null && !banlist?"  ·  收藏 ×"+entry.count():"");
            int labelW=cell-10, labelY=y+artH+6;
            String first=font.plainSubstrByWidth(name,labelW);
            String rest=name.substring(first.length()).stripLeading();
            center(g,first,cx,labelY+(rest.isEmpty()?5:0),hover?CYAN:WHITE);
            if (!rest.isEmpty()) center(g,fit(rest,labelW),cx,labelY+10,hover?CYAN:WHITE);
            hit(x+2,lo,cell-4,hi-lo,()->{
                selected=id; copies=entry.count(); detailScroll=0;
                if (previews.remove(id)) CollectionArt.releasePreview(id);
            });
        }
        if (cards.isEmpty()) {
            String empty=filtering()?"没有符合条件的卡片，点击「清空」重试":banlist?(!RuleClient.error.isEmpty()?RuleClient.error:"当前主机未设置禁限卡"):zone!=null?"这个区域没有公开卡片":!CollectionClient.loaded()?"正在同步收藏…":CardStore.poolSize()==0?"尚未安装卡包，点击右上角的卡包目录导入":
                    !owned.isEmpty()?"没有符合条件的卡片，点击「清空」查看全部收藏":
                    hidden>0?"本地缺少对应卡包，收藏仍然保留":"收藏为空，可用 /mcduel collection seed 领取初始卡牌";
            center(g,fit(empty,right-gridLeft-20),(gridLeft+right)/2,start+view/2-4,SOFT);
        }
        g.disableScissor();
        scrollBar(g,start,view,offset,galleryMax);
        String hint=focus!=null?focus:"滚轮浏览   ·   点击卡片查看详情"+(hidden>0?"   ·   缺少 "+hidden+" 种本地卡片":"");
        footer(g,hint);
    }
    private void art(GuiGraphics g,int id,int x,int y,int w,int h,boolean thumb) {
        // Keep only a small window of pictures when scrolling thousands of cards.
        previews.remove(id); previews.add(id);
        while (previews.size()>48) CollectionArt.releasePreview(previews.removeFirst());
        if (thumb) CollectionArt.ensurePreview(id); else CollectionArt.ensure(id);
        var tex=CollectionArt.texture(id);
        if (tex!=null) {
            int aw=CollectionArt.width(id), ah=CollectionArt.height(id);
            g.blit(tex,x,y,w,h,0,0,aw,ah,aw,ah);
        } else {
            box(g,x,y,x+w,y+h,0xff496385,INK);
            box(g,x+3,y+3,x+w-3,y+h-3,EDGE,PANEL);
            center(g,CollectionArt.failed(id)?"缺图":"载入中",x+w/2,y+h/2-4,SOFT);
        }
        if (live!=null) return;
        if (parent instanceof RuleEditor editor) CardBadges.draw(g,font,x,y,w,h,editor.limit(id),editor.tier(id));
        else CardBadges.draw(g,font,id,x,y,w,h);
    }
    private void scrollBar(GuiGraphics g,int y,int h,int offset,int max) {
        if (max<=0) return;
        int size=Math.max(12,h*h/(h+max)), pos=y+(h-size)*offset/max;
        g.fill(right-7,y,right-4,y+h,EDGE);
        g.fill(right-7,pos,right-4,pos+size,CYAN);
    }
    private void footer(GuiGraphics g,String hint) {
        String status=zone==null && !banlist?CollectionClient.status():"";
        boolean show=!status.isBlank();
        center(g,fit(show?status:hint,right-left-16),width/2,bottom-14,show?GOLD:SOFT);
    }
    private int paragraph(GuiGraphics g,String s,int x,int y,int w,int color) {
        for (var line:font.split(Component.literal(s),w)) {
            g.drawString(font,line,x,y,color,false); y+=12;
        }
        return y;
    }
    private static String stat(int value) { return value<0?"?":String.valueOf(value); }
    private void detail(GuiGraphics g) {
        text(g,"卡片详情",left+10,top+9,WHITE);
        text(g,"#"+selected,left+58,top+9,SOFT);
        String count=banlist?"主机禁限卡表":zone==null?(copies==0?"未拥有":"已拥有 ×"+copies):fit(materials?"超量素材":zone,right-left-146);
        text(g,count,right-10-font.width(count),top+9,GOLD);
        int start=top+33, end=bottom-48, view=end-start;
        int split=left+(right-left)*45/100, x=split+10, w=right-x-14;
        int artH=Math.min(view-2,(split-left-16)*72/50), artW=artH*50/72;
        int ax=(left+split-artW)/2, ay=start+(view-artH)/2;
        box(g,ax-2,ay-2,ax+artW+2,ay+artH+2,EDGE,PANEL);
        var field=currentCard!=null && !materials && fieldCard==selected ? currentCard.get() : null;
        var token=field==null?null:field.token();
        if (token!=null && (!CardStore.hasCard(selected) || CollectionArt.texture(selected)==null))
            g.blit(FieldInfo.TOKEN,ax,ay,artW,artH,0f,0f,1,1,1,1);
        else art(g,selected,ax,ay,artW,artH,false);
        g.fill(split,start,split+1,end,EDGE);
        g.enableScissor(x,start,right-9,end);
        int initial=start-(int)detailScroll;
        int y=paragraph(g,token==null?CardNames.name(selected):token.name(),x,initial+2,w,GOLD)+3;
        if (field!=null && field.counters()!=null && field.counters().length>0)
            y=paragraph(g,FieldInfo.counters(field.counters()),x,y,w,FieldInfo.COUNTER_COLOR)+3;
        if (live==null) {
            int limit=parent instanceof RuleEditor editor?editor.limit(selected):RuleClient.limit(selected);
            int tier=parent instanceof RuleEditor editor?editor.tier(selected):RuleClient.rarity(selected);
            y=paragraph(g,CardRules.LIMITS.get(limit)+"  ·  "+CardRules.RARITIES.get(tier),x,y,w,CardBadges.color(tier))+3;
        } else if (field!=null && field.combat()!=null) {
            var line=Component.literal("当前  ").append(CombatText.format(field.combat(),false));
            for (var part:font.split(line,w)) { g.drawString(font,part,x,y,WHITE,false); y+=12; }
            y+=3;
        }
        var info=CardStore.snapshot().details.get(selected);
        if (token!=null) {
            y=paragraph(g,FieldInfo.level(token)+(token.tuner()?"  ·  调整":""),x,y,w,CYAN);
            y=paragraph(g,FieldInfo.traits(token),x,y,w,GOLD);
            if (info!=null && !info.description().isBlank()) y=paragraph(g,info.description(),x,y+6,w,WHITE);
        } else if (info==null) {
            y=paragraph(g,"本地卡包仅提供卡名，暂无详细资料。",x,y,w,SOFT);
        } else {
            int t=info.type(); boolean monster=(t&1)!=0, link=(t&0x4000000)!=0;
            y=paragraph(g,"类别  "+CardFilter.category(t),x,y,w,CYAN);
            if (monster) {
                String attr=CardFilter.label(info.attribute(),CardFilter.ATTRS);
                String race=CardFilter.label(info.race(),CardFilter.RACES);
                y=paragraph(g,info.levelText(0)+"     属性  "+(attr.isBlank()?"—":attr),x,y,w,GOLD);
                y=paragraph(g,"种族  "+(race.isBlank()?"—":race),x,y,w,WHITE);
                y=paragraph(g,(field!=null?"卡面  ":"")+"攻击  "+stat(info.attack())+(link?"":"     防御  "+stat(info.defense())),x,y,w,GOLD);
            }
            g.fill(x,y+2,x+w,y+3,EDGE);
            text(g,monster && (t&0x20)==0?"卡片说明":"卡片效果",x,y+9,CYAN);
            y=paragraph(g,info.description().isBlank()?"卡包未提供说明。":info.description(),x,y+23,w,WHITE);
        }
        g.disableScissor();
        detailMax=Math.max(0,y-initial-view);
        detailScroll=Math.min(detailScroll,detailMax);
        scrollBar(g,start,view,(int)detailScroll,detailMax);
        if (parent instanceof BoosterPanel || pack!=null) {
            footer(g,"滚轮阅读   ·   右键返回卡包");
            button(g,width/2-51,bottom-41,102,19,"返回卡包",true,this::onClose);
            return;
        }
        if (parent instanceof StructurePreview) {
            footer(g,"预组只读   ·   滚轮阅读   ·   右键返回预组");
            button(g,width/2-51,bottom-41,102,19,"返回预组",true,this::onClose);
            return;
        }
        if (parent instanceof RuleEditor) {
            footer(g,"预览当前设置   ·   滚轮阅读   ·   右键返回");
            button(g,width/2-51,bottom-41,102,19,"返回编辑",true,this::onClose);
            return;
        }
        if (banlist) {
            footer(g,"仅供查阅   ·   同名卡在主卡、额外和副卡组合计计算");
            button(g,width/2-51,bottom-41,102,19,"返回禁限卡表",true,this::onClose);
            return;
        }
        if (zone!=null) {
            boolean attached=fieldCard>0 && !materials && !owned.isEmpty();
            footer(g,"观战只读   ·   滚轮阅读   ·   仅显示公开卡片");
            button(g,width/2-(attached?106:51),bottom-41,102,19,"关闭详情",false,this::onClose);
            if (attached) button(g,width/2+4,bottom-41,102,19,"超量素材  "+cards.size(),true,()->{ materials=true; selected=0; });
            return;
        }
        footer(g,copies==0?"未拥有 · 可查询卡包和预组，不能物品化":"滚轮阅读   ·   物品化会消耗一张收藏");
        int b=Math.min(112,(right-left-32)/3), first=width/2-(3*b+12)/2;
        button(g,first,bottom-41,b,19,"关闭详情",false,this::onClose);
        button(g,first+b+6,bottom-41,b,19,"卡包与预组",true,()->minecraft.setScreen(new PackLookup(this,selected)));
        button(g,first+2*b+12,bottom-41,b,19,CollectionClient.pending()?"处理中…":copies==0?"未拥有":"物品化",true,
                copies>0 && !CollectionClient.pending()?()->CollectionClient.materialize(selected):null);
    }
    private boolean browsing() { return selected==0 && dialog==null; }
    @Override public boolean mouseClicked(double x,double y,int button) {
        if ((parent instanceof RuleEditor || parent instanceof StructurePreview || parent instanceof BoosterPanel || pack!=null) && button==1) { onClose(); return true; }
        if (dialog!=null) return dialog.click(x,y,button);
        if (browsing()) {
            boolean edit=button==0 && search.isMouseOver(x,y);
            search.setFocused(edit);
            if (edit) { search.mouseClicked(x,y,button); return true; }
        }
        return super.mouseClicked(x,y,button);
    }
    @Override public boolean keyPressed(int key,int scan,int mods) {
        if (dialog!=null) return dialog.key(key,scan,mods);
        if (browsing()) {
            if (key==70 && hasControlDown()) { search.setFocused(true); return true; }
            if (search.isFocused()) {
                if (key==256 || key==257 || key==335) search.setFocused(false);
                else search.keyPressed(key,scan,mods);
                return true;
            }
        }
        return super.keyPressed(key,scan,mods);
    }
    @Override public boolean charTyped(char c,int mods) {
        if (dialog!=null) return dialog.typed(c,mods);
        return browsing() && search.isFocused() && search.charTyped(c,mods);
    }
    @Override public boolean mouseScrolled(double x,double y,double dx,double dy) {
        if (dialog!=null) return dialog.scroll(dy);
        if (x<left || x>=right || y<top || y>=bottom) return false;
        if (selected==0) galleryScroll=Math.clamp(galleryScroll-dy*step,0,galleryMax);
        else detailScroll=Math.clamp(detailScroll-dy*24,0,detailMax);
        return true;
    }
}
