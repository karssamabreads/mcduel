package com.mcduel.client;

import com.mcduel.card.*;
import com.mcduel.network.BoosterWire;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.network.PacketDistributor;
import java.util.*;

/** Two independent grids: the left is a set, not a weighted deck. */
final class BoosterEditor extends BoosterPanel {
    private List<Integer> library;
    private final List<Integer> shown=new ArrayList<>();
    private boolean fullPool;
    private final LinkedHashSet<Integer> selected=new LinkedHashSet<>();
    private List<Integer> chosen=List.of();
    private final int[] counts=new int[3],available=new int[3];
    private final Comparator<Integer> byRarity=Comparator.comparingInt(RuleClient::rarity).thenComparingInt(Integer::intValue);
    private int poolTab=-1,libraryTab=-1,divider,hoverCard,previousCard;
    private long pointedAt;
    private boolean compact=true;
    private final Page list=new Page(),pool=new Page(),catalogue=new Page();
    private EditBox name,search;
    private final SearchScope scope=new SearchScope();
    private String id="",titleText="",query="";
    private boolean editing,chooseCover,dirty,onlyUnlisted;
    private enum Confirm { DISCARD, CLEAR_POOL }
    private Confirm confirm;
    private final Set<Integer> unlisted=new HashSet<>();
    private int unlistedVersion=-1;
    private CardFilter filter=new CardFilter();
    private CardFilterDialog dialog;
    private BoosterWire.Header deleting;
    private int deleteRevision;
    private int cover,version,ruleVersion;
    BoosterEditor() { super("卡包工坊"); }
    private Collection<Integer> poolCards() { return fullPool?library:selected; }
    private EditBox field(String hint,String value,int max) {
        var label=Component.literal(hint); var box=new EditBox(font,0,0,100,17,label);
        box.setMaxLength(max); box.setHint(label); box.setValue(value); return box;
    }
    @Override protected void init() {
        name=field("输入卡包名称",titleText,Boosters.NAME);
        name.setResponder(s->{titleText=s;dirty=true;status="";});
        search=field("卡名或卡号",query,64);
        search.setResponder(s->{query=s;catalogue.index=0;refresh();});
        refresh();
    }
    private void refresh() {
        library=RuleClient.library();
        clearTargets(); shown.clear(); var match=scope.search(query); var local=CardStore.snapshot();
        Arrays.fill(available,0);
        for (int card:library) {
            if (onlyUnlisted && (!unlisted.contains(card) || (!fullPool && selected.contains(card)))) continue;
            int rarity=RuleClient.rarity(card);
            if (!filter.accepts(RuleClient.limit(card),rarity)) continue;
            var info=local.details.get(card);
            int type=info==null?0:info.type();
            if (!filter.matches(type,info) || !match.test(card,local.names.getOrDefault(card,""),type,info)) continue;
            available[rarity]++;
            if (libraryTab<0 || rarity==libraryTab) shown.add(card);
        }
        shown.sort(byRarity);
        ruleVersion=RuleClient.revision; recount();
    }
    private void recount() {
        Arrays.fill(counts,0);
        for (int card:poolCards()) counts[RuleClient.rarity(card)]++;
        chosen=poolCards().stream().filter(c->poolTab<0 || RuleClient.rarity(c)==poolTab).sorted(byRarity).toList();
    }
    private void start(String key,int[] cards) {
        var h=BoosterClient.packs.get(key);
        id=key; editing=true; version=BoosterClient.revision; selected.clear();
        fullPool=h!=null && h.fullPool();
        // Keep the manual draft intact until save. Reopening a saved full pack starts from today's pool.
        if (fullPool) selected.addAll(RuleClient.library());
        else for (int card:cards) selected.add(card);
        cover=fullPool?(selected.isEmpty()?0:selected.getFirst()):h==null?0:h.cover();
        titleText=h==null?"":h.name(); query=""; scope.reset();
        filter=new CardFilter(); pool.index=catalogue.index=0; poolTab=libraryTab=-1; chooseCover=dirty=onlyUnlisted=false; status=""; init();
    }
    private void toggleUnlisted() {
        if (version!=BoosterClient.revision) { status="目录已变化，请返回重开"; return; }
        status="";
        catalogue.index=0;
        if (!onlyUnlisted && unlistedVersion!=version) {
            unlisted.clear();
            request(BoosterWire.UNLISTED,"",0);
            return;
        }
        onlyUnlisted=!onlyUnlisted;
        refresh();
    }
    private void addAllCards() {
        if (version!=BoosterClient.revision) { status="目录已变化，请返回重开"; return; }
        // Use the entire host library, not the current search, rarity tab or page.
        long added=library.stream().filter(card->!selected.contains(card)).count();
        if (added==0) { status="卡池已包含全部卡片"; return; }
        if (selected.size()+added>Boosters.MAX_CARDS) {
            status="超过上限 "+Boosters.MAX_CARDS+" 种，未加入"; return;
        }
        selected.addAll(library);
        if (cover==0) cover=selected.getFirst();
        poolChanged("新增 "+added+" 种，卡池共 "+selected.size()+" 种");
    }
    private void clearPool() {
        confirm=null;
        selected.clear(); cover=0;
        poolChanged("卡池已清空，请重新加卡");
    }
    private void poolChanged(String message) {
        dirty=true; chooseCover=false; poolTab=-1; pool.index=0;
        status=message;
        if (onlyUnlisted) { catalogue.index=0; refresh(); } else recount();
    }
    private void save() {
        if (version!=BoosterClient.revision) { status="目录已变化，请返回重开"; return; }
        if (titleText.isBlank()) { status="请先输入卡包名称"; return; }
        if (fullPool) {
            waiting=true; clearTargets();
            PacketDistributor.sendToServer(new BoosterWire.Request(BoosterWire.SAVE_FULL,version,id,titleText,0,0,true,new int[0]));
            return;
        }
        if (selected.size()>Boosters.MAX_CARDS) { status="手动卡池最多 "+Boosters.MAX_CARDS+" 种"; return; }
        if (!selected.contains(cover)) { status="请先加卡并选择标志卡"; return; }
        // Tabs only change the view. Always persist the complete pool, including hidden rarities.
        int[] data=selected.stream().mapToInt(Integer::intValue).toArray();
        waiting=true; clearTargets();
        for (int i=0;i<data.length;i+=BoosterWire.PAGE) {
            int end=Math.min(i+BoosterWire.PAGE,data.length);
            PacketDistributor.sendToServer(new BoosterWire.Request(BoosterWire.SAVE,version,id,titleText,cover,i,end==data.length,Arrays.copyOfRange(data,i,end)));
        }
    }
    @Override void receive(BoosterWire.Reply msg) {
        if (msg.action()==BoosterWire.UNLISTED_PART || msg.action()==BoosterWire.UNLISTED) {
            if (!editing || !waiting) return;
            if (version!=BoosterClient.revision || !msg.id().equals(Integer.toString(version))) {
                waiting=false; status="目录已变化，请返回重开"; return;
            }
            for (int card:msg.data()) unlisted.add(card);
            if (msg.action()==BoosterWire.UNLISTED_PART) return;
            waiting=false; unlistedVersion=version; onlyUnlisted=true;
            refresh(); return;
        }
        waiting=false; status=msg.message();
        if (msg.action()==BoosterWire.LOAD) start(msg.id(),msg.data());
        if (msg.action()==BoosterWire.SAVE) {
            editing=dirty=false;
            int row=new ArrayList<>(BoosterClient.packs.keySet()).indexOf(msg.id());
            list.index=Math.max(0,row/Math.max(1,(bottom-top-67)/49));
        }
    }
    @Override public void render(GuiGraphics g,int x,int y,float dt) {
        begin(g,x,y,dt,editing?1080:485,editing?640:440); hover=""; hoverCard=0;
        if (waiting || confirm!=null || dialog!=null || deleting!=null) mx=my=-1;
        if (editing && onlyUnlisted && version!=BoosterClient.revision) {
            onlyUnlisted=false; status="目录已变化，请返回重开"; refresh();
        }
        if (ruleVersion!=RuleClient.revision) refresh();
        if (editing) editor(g,dt); else directory(g);
        if (waiting) waitOverlay(g);
        if (dialog!=null || confirm!=null || deleting!=null) {
            clearTargets(); mx=x; my=y; g.fill(0,0,width,height,0xe0060e1c);
            if (deleting!=null) confirmDelete(g);
            else if (dialog!=null) dialog.render(g,width,height,x,y,dt);
            else if (confirm==Confirm.CLEAR_POOL) {
                int cx=width/2,cy=height/2;
                box(g,cx-124,cy-44,cx+124,cy+44,EDGE,PANEL);
                center(g,"清空卡池中的全部 "+selected.size()+" 种卡片？",cx,cy-31,GOLD);
                center(g,"标志卡也会移除，卡包名称保留。",cx,cy-14,WHITE);
                center(g,"只修改当前草稿，不会删除卡包。",cx,cy,SOFT);
                button(g,cx-98,cy+16,92,18,"取消",true,this::onClose);
                danger(g,cx+6,cy+16,92,"确认清空",this::clearPool);
            } else {
                int cx=width/2,cy=height/2;
                box(g,cx-111,cy-34,cx+111,cy+34,EDGE,PANEL);
                center(g,"放弃未保存的卡包修改？",cx,cy-19,GOLD);
                button(g,cx-98,cy+4,92,18,"继续编辑",true,this::onClose);
                button(g,cx+6,cy+4,92,18,"放弃修改",false,()->{confirm=null;editing=dirty=false;status="";});
            }
        }
    }
    private void danger(GuiGraphics g,int x,int y,int w,String label,Runnable action) {
        boolean hot=inside(x,y,w,18);
        box(g,x,y,x+w,y+18,hot?0xffffb3af:0xff984653,hot?0xff9e3243:0xff391f30);
        center(g,label,x+w/2,y+5,hot?WHITE:0xffff928f);
        hit(x,y,w,18,action);
    }
    private void confirmDelete(GuiGraphics g) {
        int cx=width/2,cy=height/2;
        box(g,cx-132,cy-55,cx+132,cy+55,EDGE,PANEL);
        center(g,"确定删除这个卡包？",cx,cy-43,WHITE);
        center(g,fit(deleting.name(),244),cx,cy-26,GOLD);
        center(g,"删除后，已有的卡包和卡盒右键时会销毁。",cx,cy-7,WHITE);
        center(g,"已开出的卡片不受影响。此操作无法撤销。",cx,cy+7,SOFT);
        button(g,cx-106,cy+26,98,18,"取消",true,()->deleting=null);
        danger(g,cx+8,cy+26,98,"确认删除",()->{
            var target=deleting; deleting=null;
            if (BoosterClient.revision!=deleteRevision) { status="目录已变化，请重新确认删除"; return; }
            request(BoosterWire.DELETE,target.id(),0);
        });
    }
    private void reward(BoosterWire.Header h) {
        if (BoosterClient.packs.get(h.id())!=h || editing && version!=BoosterClient.revision) {
            status="目录已变化，请返回重开"; return;
        }
        minecraft.setScreen(new RewardScreen(this,UUID.fromString(h.id()),h.number(),h.name(),com.mcduel.item.RewardItem.PACK));
    }
    private void directory(GuiGraphics g) {
        int revision=BoosterClient.revision;
        var all=List.copyOf(BoosterClient.packs.values());
        text(g,"卡包工坊   /   "+all.size(),left+9,top+9,WHITE);
        button(g,right-121,top+5,69,17,"＋ 新增卡包",true,()->start("",new int[0]));
        button(g,right-47,top+5,40,17,"关闭",false,this::onClose);
        int rows=Math.max(1,(bottom-top-67)/49),start=list.start(all.size(),rows);
        if (all.isEmpty()) {
            int cy=(top+bottom)/2;
            BoosterRenderer.front(g,0,width/2-16,cy-58,32,63);
            center(g,"还没有卡包，点击右上角新增",width/2,cy+16,WHITE);
            center(g,"卡池沿用主机的罕贵度表",width/2,cy+31,SOFT);
        }
        for (int i=0;i<rows && i+start<all.size();i++) {
            var h=all.get(start+i); int y=top+30+49*i;
            boolean ok=h.problem().isEmpty();
            box(g,left+7,y,right-7,y+46,EDGE,PANEL);
            BoosterRenderer.front(g,h.cover(),left+12,y+3,20,40);
            text(g,fit(h.name(),right-left-205),left+40,y+10,WHITE);
            String summary=ok?h.size()+" 种卡片  ·  每包 5 张":h.problem();
            text(g,fit((h.fullPool()?"全卡池 · ":"")+summary,right-left-205),left+40,y+27,ok?h.fullPool()?CYAN:SOFT:GOLD);
            button(g,right-159,y+4,106,18,"编号 "+h.number()+" · NBT",false,()->reward(h));
            button(g,right-49,y+4,36,18,"编辑",false,()->request(BoosterWire.LOAD,h.id(),0));
            button(g,right-159,y+24,51,18,"领 "+amount+" 包",ok,ok?()->request(BoosterWire.GIVE,h.id(),amount):null);
            button(g,right-104,y+24,51,18,"领 "+amount+" 盒",ok,ok?()->request(BoosterWire.GIVE_BOX,h.id(),amount):null);
            danger(g,right-49,y+24,36,"删除",()->{deleting=h;deleteRevision=revision;});
            if (inside(right-159,y+4,106,18)) hover="查看并复制卡包和卡盒的编号、指令及 NBT";
            if (ok && inside(right-104,y+24,51,18)) hover=amount+" 盒共 "+(amount*com.mcduel.item.BoosterBoxItem.SIZE)+" 包 · 右键放置，手持潜行右键拆盒";
        }
        String hint=hover.isEmpty()?status:hover;
        center(g,fit(hint.isEmpty()?"每盒 30 包   ·   左下角调整领取数量":hint,right-left-16),width/2,bottom-36,hint.isEmpty()?SOFT:GOLD);
        quantity(g,left+9,bottom-23,64); list.draw(this,g,right-71,bottom-23);
    }
    private void poolSwitch(GuiGraphics g,int x,int y) {
        boolean over=inside(x,y,69,15);
        int ink=over?WHITE:fullPool?CYAN:SOFT;
        box(g,x,y+2,x+11,y+13,over?WHITE:fullPool?CYAN:SOFT,fullPool?CYAN:PANEL);
        if (fullPool) {
            for (int i=0;i<3;i++) g.fill(x+2+i,y+7+i,x+3+i,y+9+i,INK);
            for (int i=1;i<=4;i++) g.fill(x+4+i,y+9-i,x+5+i,y+11-i,INK);
        }
        text(g,"全卡池卡包",x+15,y+3,ink);
        if (over) hover=fullPool?"取消勾选可恢复手动编辑":"跟随主机增删卡片，展示窗自动轮换";
        hit(x,y,69,15,()->{
            if (version!=BoosterClient.revision) { status="目录已变化，请返回重开"; return; }
            fullPool=!fullPool;
            onlyUnlisted=false; catalogue.index=0;
            dirty=true; chooseCover=false; poolTab=-1; pool.index=0; status="";
            refresh();
        });
    }
    private void editor(GuiGraphics g,float dt) {
        divider=left+Math.max(150,(right-left)*38/100);
        int mid=divider,a=left+5,b=mid-2,c=mid+2,d=right-5;
        name.setPosition(a,top+5); name.setWidth(b-a-69); name.render(g,mx,my,dt);
        button(g,b-66,top+5,32,17,"保存",true,this::save);
        button(g,b-32,top+5,32,17,"返回",false,this::onClose);
        search.setPosition(c,top+5); search.setWidth(d-c-80); search.render(g,mx,my,dt);
        button(g,d-77,top+5,43,17,filter.count()==0?"筛选":"筛选 "+filter.count(),filter.count()>0,()->{
            dialog=new CardFilterDialog(font,filter,f->{filter=f;dialog=null;libraryTab=-1;catalogue.index=0;refresh();},this::onClose);
        });
        button(g,d-32,top+5,32,17,"重置",false,()->{onlyUnlisted=false;filter=new CardFilter();scope.reset();libraryTab=-1;search.setValue("");catalogue.index=0;refresh();});
        scope.draw(g,font,c,top+24,d-c,mx,my,this::hit,()->{catalogue.index=0;refresh();search.setFocused(true);});
        int preview=BoosterRenderer.front(g,fullPool?Boosters.ROTATING:cover,a,top+25,16,32);
        if (inside(a,top+25,16,32)) {
            hoverCard=preview;
            hover=preview>0?(fullPool?"自动轮换":"标志卡")+"  ·  "+cardName(preview):fullPool?"主机卡库为空":"尚未选择标志卡";
        }
        var saved=BoosterClient.packs.get(id);
        int labelWidth=b-a-93;
        text(g,fit((labelWidth<66?"共":"卡池  ")+poolCards().size()+" 种",labelWidth),a+20,top+(saved==null?37:28),WHITE);
        if (saved!=null) button(g,a+20,top+42,Math.min(78,labelWidth),15,labelWidth<62?"编号/NBT":"编号 / NBT",false,()->reward(saved));
        poolSwitch(g,b-69,top+25);
        button(g,b-69,top+42,69,15,fullPool?"自动轮换":chooseCover?"取消选择":"选标志卡",chooseCover,fullPool?null:()->{ chooseCover=!chooseCover;status=""; });
        boolean narrow=d-c<202;
        int switchX=d-(narrow?36:57), filterX=switchX-(narrow?57:77);
        text(g,fit("卡库  "+shown.size(),filterX-c-5),c+2,top+45,CYAN);
        button(g,filterX,top+41,switchX-filterX-3,15,narrow?"仅未收录":"仅看未收录",onlyUnlisted,this::toggleUnlisted);
        if (inside(filterX,top+41,switchX-filterX-3,15)) hover=fullPool?"只看普通卡包未收录的卡，全卡池卡包不计入":"不计全卡池卡包，隐藏普通卡包和当前草稿已收录的卡";
        button(g,switchX,top+41,d-switchX,15,(narrow?"":"切换")+(compact?"大图":"紧凑"),false,()->{compact=!compact; pool.index=catalogue.index=0;});
        tabs(g,a,b,true); tabs(g,c,d,false);
        grid(g,a,b,chosen,pool,true); grid(g,c,d,shown,catalogue,false);
        magnify(g);
        int y=bottom-17, w=54, space=d-a-2*w-10;
        button(g,a,y,w,15,"清空卡池",false,fullPool || selected.isEmpty()?null:()->confirm=Confirm.CLEAR_POOL);
        button(g,d-w,y,w,15,"全部加入",true,fullPool || library.isEmpty()?null:this::addAllCards);
        if (inside(a,y,w,15)) hover=fullPool?"取消全卡池后可清空":selected.isEmpty()?"卡池为空":"移除全部卡片和标志卡，不删除卡包";
        if (inside(d-w,y,w,15)) hover=fullPool?"已自动包含主机全部卡片":library.isEmpty()?"卡库为空":"忽略筛选，加入全库 "+library.size()+" 种卡";
        String hint=fullPool?"自动同步主机卡库  ·  右键详情":chooseCover?"点击任意卡片设为封面，同时加入卡池":space<240?"左侧移除 · 右侧加入 · 右键详情":"左侧移除  ·  右侧加入  ·  右键详情  ·  滚轮翻页";
        if (!hover.isEmpty()) hint=hover;
        center(g,fit(status.isEmpty()?hint:status,space),width/2,y+4,status.isEmpty()?SOFT:GOLD);
    }
    private void tabs(GuiGraphics g,int x,int r,boolean mine) {
        int[] values=mine?counts:available;
        int y=top+59;
        for (int i=0;i<4;i++) {
            int rarity=i-1, ax=x+(r-x)*i/4, w=x+(r-x)*(i+1)/4-ax-1;
            boolean active=(mine?poolTab:libraryTab)==rarity, over=inside(ax,y,w,15);
            int tint=rarity<0?CYAN:CardBadges.color(rarity);
            String tab=rarity<0?"全部":CardRules.RARITIES.get(rarity);
            String title=rarity<0?tab:tab+" "+values[rarity];
            box(g,ax,y,ax+w,y+15,active?tint:over?WHITE:EDGE,active?tint:over?0xff234767:PANEL);
            center(g,font.width(title)<=w-3?title:tab,ax+w/2,y+4,active?INK:tint);
            if (over && rarity>=0) hover=tab+"  ·  "+values[rarity]+" 种卡片";
            hit(ax,y,w,15,()->{
                if (mine) { poolTab=rarity; pool.index=0; recount(); }
                else { libraryTab=rarity; catalogue.index=0; refresh(); }
                status="";
            });
        }
    }
    private void magnify(GuiGraphics g) {
        long now=net.minecraft.Util.getMillis();
        if (previousCard!=hoverCard) { previousCard=hoverCard; pointedAt=now; }
        if (hoverCard<=0 || now-pointedAt<220) return;
        // Keep the enlarged card on the opposite side of the divider so it cannot cover the pointer.
        int h=Math.min(204,bottom-top-92),w=h*59/86;
        int x=mx<divider?right-w-10:left+10,y=top+65;
        g.pose().pushPose(); g.pose().translate(0,0,110);
        box(g,x-4,y-4,x+w+4,y+h+18,CardBadges.color(RuleClient.rarity(hoverCard)),INK);
        picture(g,hoverCard,x,y,w,h);
        center(g,fit(cardName(hoverCard),w),x+w/2,y+h+5,WHITE);
        g.pose().popPose();
    }
    private void grid(GuiGraphics g,int x,int r,List<Integer> cards,Page page,boolean mine) {
        int y=top+76,w=r-x,h=bottom-37-y;
        box(g,x,y,r,y+h,EDGE,mine?0xff111e32:0xff0d1a2b);
        // Keep the two simultaneously visible grids below the shared 192-thumbnail cache.
        int pitch=compact?24:38;
        while (Math.max(1,(right-left)/pitch)*Math.max(1,(h-4)/(pitch*86/59))>176) pitch++;
        int cols=Math.max(1,(w-4)/pitch),rows=Math.max(1,(h-4)/(pitch*86/59)),cw=(w-4)/cols,ch=(h-4)/rows;
        int ah=Math.min(ch-4,(cw-4)*86/59),aw=ah*59/86;
        int cap=cols*rows,start=page.start(cards.size(),cap);
        if (cards.isEmpty()) center(g,fullPool && library.isEmpty()?"主机卡库为空":mine && poolCards().isEmpty()?"从右侧加入卡片":"本分类没有匹配卡片",(x+r)/2,y+h/2-4,SOFT);
        for (int i=0;i<cap && i+start<cards.size();i++) {
            int card=cards.get(start+i),ax=x+(w-cols*cw)/2+cw*(i%cols)+(cw-aw)/2,ay=y+(h-rows*ch)/2+ch*(i/cols)+(ch-ah)/2;
            boolean over=inside(ax,ay,aw,ah),in=fullPool || selected.contains(card),featured=!fullPool && card==cover;
            g.renderOutline(ax-2,ay-2,aw+4,ah+4,over?WHITE:featured?GOLD:!mine && in?CYAN:EDGE);
            picture(g,card,ax,ay,aw,ah); CardBadges.draw(g,font,card,ax,ay,aw,ah);
            if (featured || !mine && in) {
                g.fill(ax,ay,ax+12,ay+11,featured?GOLD:CYAN);
                center(g,featured?"封":"+",ax+6,ay+2,INK);
            }
            if (over) { hoverCard=card; hover=cardName(card)+"   #"+card+"   ·   "+RuleClient.label(card); }
            if (!fullPool) hit(ax,ay,aw,ah,()->select(card,mine));
            hit(ax,ay,aw,ah,1,()->inspect(card));
        }
        page.draw(this,g,(x+r)/2,bottom-36);
    }
    private void select(int card,boolean mine) {
        status="";
        if (chooseCover || hasShiftDown()) {
            selected.add(card); cover=card; chooseCover=false;
        } else if (mine) {
            selected.remove(card); if (cover==card) cover=selected.isEmpty()?0:selected.getFirst();
        } else {
            if (!selected.add(card)) { status="卡池中已有此卡，不重复增加出率"; return; }
            if (cover==0) cover=card;
        }
        dirty=true;
        if (onlyUnlisted) refresh(); else recount();
    }
    @Override public void onClose() {
        clearTargets();
        if (waiting) return;
        if (deleting!=null) deleting=null;
        else if (dialog!=null) dialog=null;
        else if (confirm!=null) confirm=null;
        else if (!editing) super.onClose();
        else if (dirty) confirm=Confirm.DISCARD;
        else { editing=false; status=""; }
    }
    @Override public boolean mouseScrolled(double x,double y,double dx,double dy) {
        if (dialog!=null) return dialog.scroll(dy);
        if (!waiting && confirm==null && deleting==null && dy!=0) { (!editing?list:x<divider?pool:catalogue).turn(dy<0?1:-1); clearTargets(); }
        return true;
    }
    @Override public boolean mouseClicked(double x,double y,int b) {
        if (waiting) return true;
        if (dialog!=null) return dialog.click(x,y,b);
        for (var field:List.of(name,search)) field.setFocused(editing && confirm==null && field.isMouseOver(x,y));
        if (name.isFocused()) return name.mouseClicked(x,y,b);
        if (search.isFocused()) return search.mouseClicked(x,y,b);
        return super.mouseClicked(x,y,b);
    }
    @Override public boolean keyPressed(int key,int scan,int mods) {
        if (dialog!=null) return dialog.key(key,scan,mods);
        for (var field:List.of(name,search)) if (field.isFocused()) {
            if (key==256 || key==257 || key==335) field.setFocused(false); else field.keyPressed(key,scan,mods);
            return true;
        }
        return super.keyPressed(key,scan,mods);
    }
    @Override public boolean charTyped(char c,int mods) {
        if (dialog!=null) return dialog.typed(c,mods);
        return name.isFocused()?name.charTyped(c,mods):search.isFocused() && search.charTyped(c,mods);
    }
}
