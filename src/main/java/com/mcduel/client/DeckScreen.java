package com.mcduel.client;

import com.mcduel.card.CardFilter;
import com.mcduel.card.CardOrder;
import com.mcduel.card.CardStore;
import com.mcduel.card.Deck;
import com.mcduel.card.DeckBook;
import com.mcduel.network.DeckWire;
import com.mcduel.card.Ydk;
import java.nio.file.Path;
import java.io.IOException;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.network.PacketDistributor;

import java.util.*;
import java.util.function.IntConsumer;

/** Personal shelf and three-pane editor. Mouse and rendering use the same logical canvas. */
public final class DeckScreen extends Screen {
    private static final int TEXT=0xfff2f9ff,SOFT=0xffa5c0d5,LIME=0xffc4fa4f,CYAN=0xff5de8ea,
            GOLD=0xffffce79,RED=0xffff8986,EDGE=0xff416077,INK=0xff050d18,TEAL=0xff12384b;
    private static final String[] ZONES={"主卡组","额外卡组","副卡组"}, OWN={"全部","已拥有","未拥有"};
    private enum Mode { SHELF, EDIT, SETUP, FILTER, DELETE, DISCARD, IMPORT, SHARE }
    private boolean imported;
    private Deck incoming=Deck.EMPTY;
    private String incomingName="",transferNote="";
    private int lineOffset;
    private List<String> codeLines=List.of();
    private static int sequence;
    private final int session=++sequence;
    private final Screen parent;
    private final Map<Integer,Deck.Rule> rules=new LinkedHashMap<>();
    private final Map<Integer,Integer> owned=new HashMap<>(),used=new HashMap<>();
    private Map<Integer,Integer> others=Map.of(), reserved=Map.of();
    private final Set<UUID> missingPlans=new HashSet<>();
    private final List<Integer> results=new ArrayList<>();
    private List<Integer> catalogue=List.of();
    private final Map<Integer,Integer> ranks=new HashMap<>();
    private final Comparator<Integer> order=Comparator.comparingInt(id->ranks.getOrDefault(id,Integer.MAX_VALUE));
    private final Deque<Deck> history=new ArrayDeque<>();
    private final SequencedSet<Integer> cache=new LinkedHashSet<>();
    private final List<Hit> hits=new ArrayList<>();
    private final List<EditBox> boxes=new ArrayList<>();
    private record Hit(int x,int y,int w,int h,IntConsumer action) {
        boolean has(double a,double b) { return a>=x && a<x+w && b>=y && b<y+h; }
    }
    private DeckBook library=DeckBook.EMPTY;
    private DeckBook.Entry original;
    private Deck current=Deck.EMPTY;
    private String titleText="",status="正在同步个人卡组…",shelfQuery="",query="";
    private int cover,chosenCover,statusColor=SOFT,preview,scroll,scrollMax,ownership;
    private int revision=-1;
    @Override public void tick() {
        if (!loaded || revision==RuleClient.revision) return;
        revision=RuleClient.revision;
        rules.replaceAll((id,r)->new Deck.Rule(r.type(),r.group(),RuleClient.limit(id)));
        refilter(); hits.clear();
    }
    void inventoryChanged() {
        if (structures || !loaded || !required) return;
        owned.clear();
        for (var entry:CollectionClient.entries()) owned.put(entry.cardId(),entry.count());
        missingPlans.clear();
        for (var entry:library.entries()) if (entry.plan() &&
                !DeckBook.shortage(entry.deck(),reserved,id->owned.getOrDefault(id,0)).isEmpty()) missingPlans.add(entry.id());
        refilter(); hits.clear();
    }
    private boolean requested,loaded,required=true,pending;
    private Mode mode=Mode.SHELF;
    private CardFilter filter=new CardFilter();
    private CardFilterDialog dialog;
    private EditBox shelfSearch,search,name,focus;
    private final SearchScope scope=new SearchScope();
    private int w,h,mx,my,middle,right,shelfPage,shelfPages,poolPage,poolPages,coverPage,coverPages;
    private final int[] zoneTop=new int[4];
    private float scale;
    private List<Integer> candidates=List.of();
    private CardFilter coverFilter=new CardFilter();

    private final boolean structures;
    public DeckScreen(Screen parent) { this(parent,false); }
    DeckScreen(Screen parent,boolean structures) {
        super(Component.literal(structures?"预组制作":"我的卡组")); this.parent=parent; this.structures=structures;
    }
    @Override public boolean isPauseScreen() { return false; }
    private EditBox box(int x,int y,int width,String hint,String value,int length) {
        var b=new EditBox(font,x,y,width,16,Component.literal(hint));
        b.setMaxLength(length); b.setValue(value); b.setHint(Component.literal(hint));
        return b;
    }
    @Override protected void init() {
        scale=Math.min(width/654f,height/356f);
        w=(int)(width/scale); h=(int)(height/scale);
        middle=w*23/100; right=w*68/100;
        setBox(null); hits.clear(); boxes.clear();
        shelfSearch=box(w-194,h-23,181,"搜索卡组名称",shelfQuery,32);
        shelfSearch.setResponder(s->{shelfQuery=s;shelfPage=0;});
        search=box(right+7,49,w-right-74,"搜索卡名或卡号",query,64);
        search.setResponder(s->{query=s;refilter();});
        setupFields();
        if (!requested) { requested=true; send(DeckWire.LOAD); }
    }
    private void setupFields() {
        int x=(w-560)/2, y=(h-330)/2;
        name=box(x+83,y+35,458,"输入卡组名称",mode==Mode.SETUP && name!=null?name.getValue():titleText,32);
    }
    private UUID id() { return original==null?DeckBook.NONE:original.id(); }
    private void send(int op) {
        pending=true; setBox(null);
        PacketDistributor.sendToServer(new DeckWire.Request(session,op,id(),titleText,cover,current,structures));
    }
    private static final Map<UUID,Integer> structureNumbers=new HashMap<>();
    private void reward(DeckBook.Entry recipe) {
        int number=structureNumbers.getOrDefault(recipe.id(),0);
        if (number==0) { message("预组编号不可用，请重新加载目录",GOLD); return; }
        minecraft.setScreen(new RewardScreen(this,recipe,number));
    }
    public static void receive(DeckWire.Reply reply) {
        if (reply.op()==DeckWire.HEADERS) {
            structureNumbers.clear();
            var entries=reply.book().entries();
            for (int i=0;i<entries.size() && i<reply.page().length;i++)
                structureNumbers.put(entries.get(i).id(),reply.page()[i]);
            com.mcduel.item.StructureBoxItem.headers(reply.book());
            if (Minecraft.getInstance().screen instanceof PackLookup lookup) lookup.refreshStructures();
            return;
        }
        if (!(Minecraft.getInstance().screen instanceof DeckScreen s) || s.session!=reply.session()) return;
        int[] data=reply.page();
        for (int i=0;i+4<data.length;i+=5) {
            s.rules.put(data[i],new Deck.Rule(data[i+1],data[i+2],data[i+3]));
            s.owned.put(data[i],data[i+4]);
        }
        if (!reply.last()) return;
        s.pending=false; s.library=reply.book(); s.required=reply.required();
        s.reserved=s.library.reservations(DeckBook.NONE); s.missingPlans.clear();
        if (s.required) for (var e:s.library.entries()) if (e.plan() &&
                !DeckBook.shortage(e.deck(),s.reserved,id->s.owned.getOrDefault(id,0)).isEmpty()) s.missingPlans.add(e.id());
        if (reply.op()==DeckWire.LOAD) {
            s.loaded=reply.error().isEmpty();
            var local=CardStore.snapshot();
            s.catalogue=CardOrder.catalogue(s.rules,local.details,local.names);
            for (int i=0;i<s.catalogue.size();i++) s.ranks.put(s.catalogue.get(i),i);
        }
        if (!reply.error().isEmpty()) {
            if (s.mode==Mode.DELETE) s.switchTo(Mode.EDIT);
            s.refilter(); s.message(reply.error(),RED); return;
        }
        s.switchTo(Mode.SHELF);
        if (reply.op()!=DeckWire.LOAD) {
            s.shelfSearch.setValue("");
            s.shelfPage=reply.op()==DeckWire.DELETE?0:Math.max(0,(s.library.entries().indexOf(s.original==null?
                    s.library.entries().getLast():s.library.find(s.id()))+1)/18);
        }
        s.message(switch(reply.op()) {
            case DeckWire.GIVE -> "预组盒已放入背包，右键可开盒";
            case DeckWire.DELETE -> s.structures?"预组已删除":"卡组已删除，占用已释放";
            case DeckWire.APPLY -> "已保存，下一场决斗使用这个卡组";
            case DeckWire.IMPORT -> (s.original==null?s.library.entries().getLast():s.library.find(s.id())).plan()?
                    "已保存为草稿，不占用卡片，补齐并通过检查后可出战":"已保存到个人卡组库";
            case DeckWire.SAVE -> s.structures?"预组已保存，可分享主机的 config/mcduel/structure_decks.json":"已保存到个人卡组库";
            default -> "";
        },LIME);
    }
    private void switchTo(Mode next) { setBox(null); mode=next; hits.clear(); boxes.clear(); }
    private void message(String text,int color) { status=text; statusColor=color; }
    private void open(DeckBook.Entry entry) {
        if (!loaded || pending) return;
        if (entry==null && library.entries().size()>=DeckBook.MAX) { message("卡组库已满",RED); return; }
        if (entry!=null) {
            var d=entry.deck();
            entry=new DeckBook.Entry(entry.id(),entry.name(),entry.cover(),new Deck(d.main().stream().sorted(order).toList(),
                    d.extra().stream().sorted(order).toList(),d.side().stream().sorted(order).toList()),entry.plan());
        }
        original=entry; imported=entry!=null && entry.plan();
        titleText=entry==null?"新卡组 "+(library.entries().size()+1):entry.name();
        cover=entry==null?0:entry.cover();
        preview=cover; scroll=0; history.clear();
        others=library.reservations(id());
        change(entry==null?Deck.EMPTY:entry.deck());
        filter=new CardFilter(); ownership=0; scope.reset(); search.setValue(""); refilter();
        switchTo(Mode.EDIT);
    }
    private boolean changed() {
        return original==null?!current.equals(Deck.EMPTY):!original.deck().equals(current) || original.cover()!=cover || !original.name().equals(titleText);
    }
    private void refilter() {
        results.clear(); poolPage=0;
        var searchText=scope.search(query);
        var local=CardStore.snapshot();
        for (int id:catalogue) {
            var r=rules.get(id);
            if (!local.names.containsKey(id) || !filter.accepts(r.limit(),RuleClient.rarity(id))) continue;
            boolean have=!required || owned.getOrDefault(id,0)>0;
            if (ownership==1 && !have || ownership==2 && have) continue;
            var info=local.details.get(id);
            if (!filter.matches(r.type(),info)) continue;
            if (searchText.test(id,local.names.get(id),r.type(),info)) results.add(id);
        }
    }
    private String problem(Deck deck,boolean draft) {
        String error=deck.check(rules,draft);
        if (!error.isEmpty()) return error;
        for (int i=0;i<3;i++) for (int id:deck.zone(i)) if (!CardStore.hasCard(id)) return "本机缺少卡片资料，请导入对应卡包";
        return required?DeckBook.shortage(deck,others,card->owned.getOrDefault(card,0)):"";
    }
    private void save(boolean equip) {
        if (structures && equip) {
            if (original==null || changed()) { message("请先保存预组，再打开领取",GOLD);return; }
            String issue=problem(current,false);
            if (!issue.isEmpty()) { message(issue,RED);return; }
            send(DeckWire.GIVE);return;
        }
        if (!structures && imported && !equip && !current.equals(Deck.EMPTY)) { send(DeckWire.IMPORT); return; }
        String error=current.equals(Deck.EMPTY)?"请先加入卡片":problem(current,!equip);
        if (!error.isEmpty()) { message(error,RED);return; }
        send(equip?DeckWire.APPLY:DeckWire.SAVE);
    }
    private void change(Deck deck) {
        current=deck; used.clear(); DeckBook.addCounts(used,deck); message("",SOFT);
    }
    private void replace(Deck next) {
        if (history.size()>=100) history.removeFirst();
        history.addLast(current); change(next);
    }
    private int free(int id) { return Math.max(0,owned.getOrDefault(id,0)-others.getOrDefault(id,0)-used.getOrDefault(id,0)); }
    private void edit(int id,int zone,int index,int button) {
        if (!loaded || pending) return;
        preview=id;
        if (button==2) { minecraft.setScreen(new PackLookup(this,id)); return; }
        var parts=List.of(new ArrayList<>(current.main()),new ArrayList<>(current.extra()),new ArrayList<>(current.side()));
        if (zone>=0) parts.get(zone).remove(index);
        boolean remove=zone>=0 && button==0;
        int to=-1;
        if (!remove) {
            var r=rules.get(id);
            if (r==null || !CardStore.hasCard(id)) { message(CardStore.messageName(id)+"缺少组卡资料，左键可移除",RED);return; }
            if (r.limit()==0) { message(CardStore.messageName(id)+"是主机禁卡，不能加入卡组",RED);return; }
            if (zone<0 && required && free(id)==0) {
                String name=CardStore.messageName(id);
                message(owned.getOrDefault(id,0)==0?"还未拥有"+name:name+"可用张数不足，其他卡组占用 "+others.getOrDefault(id,0)+" 张",RED);return;
            }
            to=button==1 && zone!=2?2:r.extra()?1:0;
            parts.get(to).add(id); parts.get(to).sort(order);
        }
        var next=new Deck(parts.get(0),parts.get(1),parts.get(2));
        if (!remove) {
            String error=next.check(rules,true);
            if (!error.isEmpty()) { message(error,RED);return; }
        }
        replace(next);
        hits.clear();
    }
    private void beginImport() {
        if (!loaded || pending) return;
        if (library.entries().size()>=DeckBook.MAX) { message("卡组库已满",RED); return; }
        incoming=Deck.EMPTY; incomingName="导入卡组"; transferNote=""; lineOffset=0; codeLines=List.of();
        switchTo(Mode.IMPORT);
    }
    private void readCode(Path file) {
        try {
            incoming=file==null?Ydk.parse(minecraft.keyboardHandler.getClipboard()):Ydk.read(file);
            String filename=file==null?"":file.getFileName().toString();
            incomingName=file==null?"导入卡组 "+(library.entries().size()+1):Ydk.title(filename.substring(0,filename.length()-4));
            codeLines=Ydk.encode(incoming).lines().toList(); lineOffset=0; transferNote="";
        } catch (IOException | RuntimeException ex) {
            incoming=Deck.EMPTY; codeLines=List.of(); lineOffset=0;
            transferNote=ex instanceof IllegalArgumentException?ex.getMessage():"读取失败，请检查文件或剪贴板";
        }
    }
    @Override public void onFilesDrop(List<Path> files) {
        if (mode!=Mode.IMPORT || pending) return;
        if (files.size()!=1) { transferNote="请一次拖入一个 .ydk 文件"; incoming=Deck.EMPTY; codeLines=List.of(); return; }
        readCode(files.getFirst());
    }
    private void importDeck() {
        if (incoming.equals(Deck.EMPTY)) { transferNote="请先粘贴卡组码或拖入 .ydk 文件";return; }
        open(null); if (mode!=Mode.EDIT) return;
        titleText=incomingName; imported=true; change(incoming);
        preview=used.keySet().iterator().next();
        String issue=problem(current,false);
        message(issue.isEmpty()?"已读入，确认后请保存":(structures?"请检查 · ":"可保存草稿 · ")+issue,issue.isEmpty()?LIME:GOLD);
    }
    private void copyCode() {
        minecraft.keyboardHandler.setClipboard(Ydk.encode(current)); transferNote="卡组码已复制，可直接粘贴分享";
    }
    private void share() {
        if (current.equals(Deck.EMPTY)) { message("空卡组无法分享",RED); return; }
        switchTo(Mode.SHARE); codeLines=Ydk.encode(current).lines().toList(); lineOffset=0; copyCode();
    }
    private Path exportDir() { return minecraft.gameDirectory.toPath().resolve("mcduel").resolve("decks"); }
    private void exportDeck() {
        try { transferNote="已导出至 mcduel/decks/"+Ydk.export(exportDir(),titleText,current).getFileName(); }
        catch (IOException | RuntimeException e) { transferNote="导出失败，请检查游戏目录的写入权限"; }
    }
    private void transfer(GuiGraphics g) {
        boolean read=mode==Mode.IMPORT;
        int x=(w-420)/2,y=(h-258)/2;
        panel(g,x,y,420,258);
        center(g,read?"按卡组码创建  /  YDK":"分享卡组  /  YDK",x,y+5,420,LIME);
        button(g,x+353,y+22,54,"返回",false,this::onClose);
        text(g,read?"按 Ctrl+V 粘贴卡组码，或把 .ydk 文件拖到这里":"复制整份卡组码，或导出文件发给好友",x+15,y+27,330,TEXT);
        g.fill(x+14,y+46,x+406,y+169,INK);
        Deck d=read?incoming:current;
        if (d.equals(Deck.EMPTY)) {
            center(g,"拖入 .ydk 文件",x,y+94,420,CYAN);
            center(g,"或点击下方的「粘贴卡组码」",x,y+115,420,SOFT);
        } else {
            text(g,read?incomingName:titleText,x+186,y+63,211,LIME);
            text(g,"主卡 "+d.main().size()+"    额外 "+d.extra().size()+"    副卡 "+d.side().size(),x+186,y+85,211,TEXT);
            text(g,"滚轮查看  ·  "+(lineOffset+1)+" / "+codeLines.size()+" 行",x+186,y+117,211,SOFT);
            text(g,read?"导入不会获得卡片":"只分享卡号，不转移卡片",x+186,y+137,211,GOLD);
            for (int i=0;i<10 && lineOffset+i<codeLines.size();i++) {
                String line=codeLines.get(lineOffset+i);
                text(g,line,x+24,y+54+i*11,151,Character.isDigit(line.charAt(0))?TEXT:CYAN);
            }
        }
        center(g,transferNote,x+10,y+178,400,read?RED:CYAN);
        center(g,read?"确认后进入编辑界面，缺卡也可保存为草稿。":"文件保存在游戏目录下的 mcduel/decks，重名会自动编号。",x+6,y+197,408,SOFT);
        if (read) {
            button(g,x+65,y+222,135,"粘贴卡组码",false,()->readCode(null));
            button(g,x+220,y+222,135,"创建卡组",!incoming.equals(Deck.EMPTY),this::importDeck);
        } else {
            button(g,x+16,y+222,120,"复制卡组码",false,this::copyCode);
            button(g,x+150,y+222,120,"导出 .ydk",true,this::exportDeck);
            button(g,x+284,y+222,120,"打开文件夹",false,()->{
                try { net.minecraft.Util.getPlatform().openFile(java.nio.file.Files.createDirectories(exportDir()).toFile()); }
                catch (IOException | RuntimeException ex) { transferNote="无法打开文件夹，请手动打开 mcduel/decks"; }
            });
        }
    }
    @Override public void removed() {
        cache.forEach(CollectionArt::releasePreview); cache.clear(); super.removed();
    }
    @Override public void onClose() {
        if (pending && mode!=Mode.SHELF) return;
        if (mode==Mode.SHELF) minecraft.setScreen(parent);
        else if (mode==Mode.IMPORT) switchTo(Mode.SHELF);
        else if (mode!=Mode.EDIT) switchTo(Mode.EDIT);
        else { switchTo(changed()?Mode.DISCARD:Mode.SHELF); message("",SOFT); }
    }
    private void text(GuiGraphics g,String s,int x,int y,int width,int color) {
        if (font.width(s)>width) s=font.plainSubstrByWidth(s,Math.max(0,width-font.width("…")))+"…";
        g.drawString(font,s,x,y,color,false);
    }
    private void center(GuiGraphics g,String s,int x,int y,int width,int color) {
        text(g,s,x+Math.max(0,(width-font.width(s))/2),y,width,color);
    }
    private void tile(GuiGraphics g,int x,int y,int width,int height,int edge,int fill) {
        // Stepped opposing corners keep the shelf silhouette legible even at small GUI scales.
        for (int k=0;k<2;k++) {
            int c=k==0?edge:fill;
            g.fill(x+4,y,x+width,y+2,c); g.fill(x+2,y+2,x+width,y+4,c);
            g.fill(x,y+4,x+width,y+height-4,c);
            g.fill(x,y+height-4,x+width-2,y+height-2,c); g.fill(x,y+height-2,x+width-4,y+height,c);
            x++; y++; width-=2; height-=2;
        }
    }
    private void button(GuiGraphics g,int x,int y,int width,String label,boolean selected,Runnable action) {
        var hit=new Hit(x,y,width,17,b->{if(b==0)action.run();});
        boolean over=hit.has(mx,my) && !pending;
        tile(g,x,y,width,17,selected || over?LIME:EDGE,selected?0xffb8ed43:over?TEAL:INK);
        center(g,label,x+2,y+5,width-4,selected?INK:over?LIME:TEXT); hits.add(hit);
    }
    private void input(GuiGraphics g,EditBox b,float dt) { boxes.add(b); b.render(g,mx,my,dt); }
    private void art(GuiGraphics g,int id,int x,int y,int width,int height) {
        picture(g,id,x,y,width,height);
        CardBadges.draw(g,font,id,x,y,width,height);
    }
    private void picture(GuiGraphics g,int id,int x,int y,int width,int height) {
        cache.addLast(id); CollectionArt.ensurePreview(id);
        var tex=CollectionArt.texture(id);
        if (tex!=null) {
            int tw=CollectionArt.width(id),th=CollectionArt.height(id);
            g.blit(tex,x,y,width,height,0f,0f,tw,th,tw,th);
        } else {
            var rule=rules.get(id);
            g.fill(x,y,x+width,y+height,rule==null?EDGE:rule.extra()?0xff624c89:(rule.type()&2)!=0?0xff16716a:(rule.type()&4)!=0?0xff94496c:0xff825637);
            g.fill(x+1,y+1,x+width-1,y+height-1,0xff132338);
            center(g,CollectionArt.failed(id)?CardStore.name(id):"…",x+1,y+height/2-4,width-2,SOFT);
        }
    }
    @Override public void renderBackground(GuiGraphics g,int a,int b,float dt) { g.fill(0,0,width,height,INK); }
    @Override public void render(GuiGraphics g,int mouseX,int mouseY,float dt) {
        renderBackground(g,mouseX,mouseY,dt);
        g.pose().pushPose(); g.pose().scale(scale,scale,1);
        mx=(int)(mouseX/scale); my=(int)(mouseY/scale); hits.clear(); boxes.clear();
        g.fillGradient(0,0,w,h,0xff08131f,0xff10172c);
        if (mode==Mode.SHELF) shelf(g,dt);
        else {
            int a=mx,b=my;
            if (mode!=Mode.EDIT) { mx=-1; my=-1; }
            if (mode==Mode.IMPORT) shelf(g,dt); else editor(g,dt);
            if (mode!=Mode.EDIT) {
                mx=a; my=b; hits.clear(); boxes.clear();
                g.fill(0,0,w,h,0xcf02060e);
                if (mode==Mode.FILTER) dialog.render(g,w,h,mx,my,dt);
                else if (mode==Mode.SETUP) setup(g,dt);
                else if (mode==Mode.IMPORT || mode==Mode.SHARE) transfer(g);
                else confirm(g);
            }
        }
        if (pending) { g.fill(0,0,w,h,0xa4050d18);center(g,"正在同步…",0,h/2,w,CYAN); }
        while (cache.size()>192) CollectionArt.releasePreview(cache.removeFirst());
        g.pose().popPose();
    }
    private void shelf(GuiGraphics g,float dt) {
        for (int i=0;i<h;i+=3) g.fill(w/2-i,i,w-i,i+3,0x461f4565);
        g.fill(0,0,w,31,0xea050810);g.fill(0,30,w,31,EDGE);g.fill(0,29,135,31,LIME);
        button(g,10,7,40,"返回",false,this::onClose);
        text(g,structures?"预组制作":"我的卡组",61,12,83,TEXT);
        text(g,library.entries().size()+" / "+DeckBook.MAX,145,12,99,CYAN);
        var active=library.find(library.active());
        text(g,structures?"左键编辑 · 中键预览 · 右键奖励":active==null?"未设置出战卡组":"出战  /  "+active.name(),217,12,w-437,LIME);
        button(g,w-213,7,103,"卡组码导入",false,this::beginImport);
        text(g,required?"按持有张数组卡":"自由构筑",w-98,12,95,GOLD);
        String q=shelfQuery.strip().toLowerCase(Locale.ROOT);
        var list=library.entries().stream().filter(e->e.name().toLowerCase(Locale.ROOT).contains(q)).toList();
        int cw=(w-48)/6,ch=(h-70)/3,ox=(w-6*cw)/2;
        shelfPages=(list.size()+18)/18; shelfPage=Math.clamp(shelfPage,0,shelfPages-1);
        for (int i=0;i<18;i++) {
            int n=shelfPage*18+i-1; if (n>=list.size()) break;
            var e=n<0?null:list.get(n);
            int x=ox+(i%6)*cw+3,y=38+i/6*ch,tw=cw-6,th=ch-6;
            var hit=new Hit(x,y,tw,th,b->{
                if (b==0) open(e);
                else if (b==1 && structures && e!=null) reward(e);
                else if (b==2 && structures && e!=null) minecraft.setScreen(new StructurePreview(this,e));
            }); hits.add(hit);
            boolean over=hit.has(mx,my),equip=e!=null && e.id().equals(library.active());
            tile(g,x,y,tw,th,over||equip?LIME:0xff71849a,over?0xff143344:0xff050911);
            if (e==null) {
                int cx=x+tw/2,cy=y+th/2-6;
                g.fill(cx-12,cy-1,cx+12,cy+1,LIME);g.fill(cx-1,cy-12,cx+1,cy+12,LIME);
                center(g,structures?"新建预组":"新建卡组",x,y+th-14,tw,LIME);
            } else {
                int aw=Math.min((th-24)*7/10,tw-18),ah=aw*10/7;
                if (e.cover()!=0) art(g,e.cover(),x+(tw-aw)/2,y+5,aw,ah);
                if (structures && structureNumbers.getOrDefault(e.id(),0)>0) {
                    String badge="#"+structureNumbers.get(e.id());
                    g.fill(x+1,y+6,x+font.width(badge)+8,y+19,INK);
                    text(g,badge,x+4,y+9,tw-8,CYAN);
                }
                if (equip) { g.fill(x+1,y+6,x+23,y+18,LIME); text(g,"出战",x+3,y+8,20,INK); }
                if (e.plan()) {
                    boolean missing=missingPlans.contains(e.id());
                    g.fill(x+1,y+6,x+26,y+18,missing?RED:GOLD); text(g,missing?"缺卡":"草稿",x+3,y+8,23,INK);
                }
                center(g,e.name(),x+5,y+th-14,tw-10,equip?LIME:TEXT);
                if (over) {
                    String label=e.name()+"   主 "+e.deck().main().size()+"   额外 "+e.deck().extra().size()+"   副 "+e.deck().side().size();
                    text(g,label,13,h-17,w-368,CYAN);
                }
            }
        }
        if (!q.isEmpty() && list.isEmpty()) center(g,"没有匹配的卡组",0,h/2,w,SOFT);
        g.fill(0,h-29,w,h-28,EDGE);
        if (!status.isEmpty()) { g.fill(0,h-26,w-351,h,INK); text(g,status,13,h-17,w-367,statusColor); }
        else if (library.entries().isEmpty()) text(g,"点击 + 创建你的第一个卡组",13,h-17,w-367,SOFT);
        pager(g,w-332,h-24,117,shelfPage,shelfPages,i->shelfPage=i);
        input(g,shelfSearch,dt);
    }
    private void pager(GuiGraphics g,int x,int y,int width,int page,int pages,IntConsumer setter) {
        button(g,x,y,23,"<",false,()->setter.accept(Math.max(0,page-1)));
        center(g,(page+1)+" / "+pages,x+23,y+5,width-46,SOFT);
        button(g,x+width-23,y,23,">",false,()->setter.accept(Math.min(pages-1,page+1)));
    }
    private void panel(GuiGraphics g,int x,int y,int width,int height) {
        g.fill(x,y,x+width,y+height,EDGE);
        g.fillGradient(x+1,y+1,x+width-1,y+height-1,0xff113346,0xff071322);
        g.fill(x+1,y+1,x+width-1,y+17,0xff102131);
    }
    private void editor(GuiGraphics g,float dt) {
        g.fill(0,0,w,27,INK);
        button(g,6,5,42,"返回",false,this::onClose);
        boolean savedStructure=structures && original!=null;
        text(g,titleText+(changed()?" *":""),56,10,w-(savedStructure?520:449),TEXT);
        int bx=w-319;
        if (savedStructure) button(g,bx-138,5,67,"编号 / NBT",false,()->reward(original));
        button(g,bx-67,5,63,"分享卡组",false,this::share);
        button(g,bx,5,59,structures?"预组设置":"卡组设置",false,this::beginSetup);
        button(g,bx+63,5,39,"撤销",false,()->{ if(!history.isEmpty()) change(history.removeLast()); });
        button(g,bx+106,5,39,"清空",false,()->replace(Deck.EMPTY));
        if (original!=null) button(g,bx+149,5,39,"删除",false,()->switchTo(Mode.DELETE));
        button(g,bx+192,5,50,"保存",false,()->save(false));
        button(g,bx+246,5,67,structures?"领预组盒":"保存出战",true,()->save(true));
        int avail=h-53;
        zoneTop[0]=30; zoneTop[1]=30+avail*58/100; zoneTop[2]=30+avail*79/100; zoneTop[3]=h-23;
        for (int z=0;z<3;z++) zone(g,z);
        pool(g,dt); details(g);
        String error=problem(current,false);
        text(g,!status.isEmpty()?status:error.isEmpty()?"构筑通过  /  可出战":error,7,h-15,w-327,!status.isEmpty()?statusColor:error.isEmpty()?LIME:GOLD);
        text(g,"左键加入或移除 · 右键放副卡组或转区 · 中键查卡包与预组",w-309,h-15,304,SOFT);
    }
    private void zone(GuiGraphics g,int z) {
        int x=middle,y=zoneTop[z],width=right-middle-4,height=zoneTop[z+1]-3;
        height-=y;
        panel(g,x,y,width,height);
        int accent=z==0?CYAN:z==1?0xffcc9afa:GOLD;
        g.fill(x,y,x+2,y+17,accent);
        var cards=current.zone(z);
        text(g,ZONES[z]+"   "+cards.size()+" / "+(z==0?60:15),x+7,y+5,width-103,accent);
        // All three zones fit at their legal maximum; identical copies never collapse into a badge.
        int cols=z==0?(cards.size()>50?12:10):Math.max(10,cards.size());
        int rows=z==0?Math.max(4,(cards.size()+cols-1)/cols):1;
        int cell=(width-8)/cols,rh=(height-20)/rows;
        int aw=Math.min(cell-2,(rh-2)*7/10),ah=aw*10/7,step=cols*rows;
        if (z==0) text(g,"主卡至少 40 张",x+width-85,y+5,81,SOFT);
        for (int i=0;i<step;i++) {
            int pos=i,ax=x+(width-cell*cols)/2+i%cols*cell+(cell-aw)/2,ay=y+18+i/cols*rh+(rh-ah)/2;
            if (pos>=cards.size()) { g.fill(ax,ay,ax+aw,ay+ah,0x44040d1c);continue; }
            card(g,cards.get(pos),z,pos,ax,ay,aw,ah);
        }
    }
    private void pool(GuiGraphics g,float dt) {
        int x=right,width=w-5-x;
        panel(g,x,30,width,h-56);
        text(g,"卡片列表   "+results.size()+" 种",x+7,35,width-74,LIME);
        text(g,required?"角标：可用":"自由构筑",x+width-63,35,61,CYAN);
        // EditBox draws its hint above normal geometry. Never draw it behind a modal.
        if (mode==Mode.EDIT) input(g,search,dt);
        button(g,x+width-56,49,51,filter.count()==0?"筛选":"筛选 "+filter.count(),filter.count()>0,this::beginFilter);
        scope.draw(g,font,x+7,67,width-14,mx,my,
                (a,b,c,d,click)->hits.add(new Hit(a,b,c,d,key->{if (key==0) click.run();})),
                ()->{refilter(); setBox(search);});
        for (int i=0;i<3;i++) {
            int idx=i,cw=(width-10)/3;
            button(g,x+6+cw*i,84,cw-2,OWN[i],ownership==i,()->{ownership=idx;refilter();});
        }
        int gridTop=104,view=h-51-gridTop;
        int cols=5,cell=(width-9)/cols,rows=Math.clamp(view/49,3,6),rh=view/rows;
        int aw=Math.min(cell-3,(rh-3)*7/10),ah=aw*10/7,step=cols*rows;
        poolPages=Math.max(1,(results.size()+step-1)/step);
        poolPage=Math.clamp(poolPage,0,poolPages-1);
        for (int i=0;i<step && poolPage*step+i<results.size();i++) {
            int ax=x+(width-cell*cols)/2+i%cols*cell+(cell-aw)/2,ay=gridTop+i/cols*rh+(rh-ah)/2;
            card(g,results.get(poolPage*step+i),-1,-1,ax,ay,aw,ah);
        }
        if (results.isEmpty()) {
            center(g,"未找到符合条件的卡",x,h/2,width,SOFT);
            center(g,rules.isEmpty() || CardStore.poolSize()==0?"从卡片目录检查本地卡包":"试试清空搜索或筛选",x,h/2+15,width,SOFT);
        }
        pager(g,x+7,h-47,width-14,poolPage,poolPages,i->poolPage=i);
    }
    private void card(GuiGraphics g,int id,int zone,int pos,int x,int y,int width,int height) {
        var hit=new Hit(x,y,width,height,b->edit(id,zone,pos,b));hits.add(hit);
        boolean over=hit.has(mx,my);
        if (over && preview!=id) { preview=id; scroll=0; }
        if (over) g.fill(x-1,y-1,x+width+1,y+height+1,LIME);
        picture(g,id,x,y,width,height);
        if (zone<0 && required) {
            int n=free(id);
            if (n==0) g.fill(x,y,x+width,y+height,0x99060913);
            String label=n>99?"99+":""+n;
            g.fill(x,y+height-10,x+font.width(label)+2,y+height,INK);
            text(g,label,x+1,y+height-9,width,n>0?LIME:RED);
        }
        if (zone>=0 && required && used.getOrDefault(id,0)+others.getOrDefault(id,0)>owned.getOrDefault(id,0))
            g.fill(x,y+height-2,x+width,y+height,RED);
        CardBadges.draw(g,font,id,x,y,width,height);
    }
    private void details(GuiGraphics g) {
        int x=5,width=middle-9;
        panel(g,x,30,width,h-56); scrollMax=0;
        if (preview==0) {
            text(g,"卡片详情",x+6,35,width-12,CYAN);
            center(g,"指向卡片查看详情",x,109,width,TEXT);
            center(g,"同名卡三区合计最多 3 张",x,130,width-1,SOFT);
            center(g,"在卡组设置中指定封面",x,155,width,SOFT);return;
        }
        int id=preview; var info=CardStore.snapshot().details.get(id); var rule=rules.get(id);
        text(g,CardStore.name(id),x+5,35,width-10,TEXT);
        int ah=Math.min(136,(h-135)*46/100),aw=ah*7/10;
        art(g,id,x+(width-aw)/2,53,aw,ah);
        hits.add(new Hit(x+(width-aw)/2,53,aw,ah,b->{ if (b==2) minecraft.setScreen(new PackLookup(this,id)); }));
        int y=ah+59;
        text(g,"#"+id+"  "+(rule==null?"缺卡":CardOrder.label(rule.type())+" "+RuleClient.label(id)),x+6,y,width-12,GOLD); y+=13;
        if (info!=null && (info.type()&1)!=0) {
            boolean link=(info.type()&0x4000000)!=0;
            text(g,info.levelText(0)+"  "+CardFilter.label(info.attribute(),CardFilter.ATTRS)+"  "+CardFilter.label(info.race(),CardFilter.RACES),x+6,y,width-12,CYAN);
            text(g,"攻 "+(info.attack()<0?"?":info.attack())+(link?"":"    守 "+(info.defense()<0?"?":info.defense())),x+6,y+12,width-12,TEXT); y+=25;
        }
        if (required) {
            text(g,"持有 "+owned.getOrDefault(id,0)+"   可用 "+free(id),x+6,y,width-10,free(id)>0?LIME:GOLD); y+=12;
            text(g,"本组 "+used.getOrDefault(id,0)+"   其他组 "+others.getOrDefault(id,0),x+6,y,width-10,SOFT); y+=12;
        } else { text(g,"自由构筑 · 不限持有量",x+6,y,width-12,LIME);y+=13; }
        g.fill(x+5,y,x+width-5,y+1,EDGE); y+=6;
        if (info!=null) {
            var lines=font.split(Component.literal(info.description()),width-16);
            int rows=(h-30-y)/11; scrollMax=Math.max(0,lines.size()-rows); scroll=Math.clamp(scroll,0,scrollMax);
            for (int i=0;i<rows && i+scroll<lines.size();i++) g.drawString(font,lines.get(i+scroll),x+6,y+i*11,TEXT,false);
            if (scrollMax>0) {
                int sy=y+scroll*(rows*11-9)/scrollMax;
                g.fill(x+width-4,sy,x+width-2,sy+9,CYAN);
            }
        }
    }
    private void beginSetup() {
        var unique=new LinkedHashSet<Integer>();
        for (int i=0;i<3;i++) unique.addAll(current.zone(i));
        coverFilter=new CardFilter(); candidates=List.copyOf(unique); chosenCover=unique.contains(cover)?cover:0;
        coverPage=Math.max(0,candidates.indexOf(chosenCover)/20); name.setValue(titleText); switchTo(Mode.SETUP);
    }
    private void setup(GuiGraphics g,float dt) {
        int x=(w-560)/2,y=(h-330)/2;
        panel(g,x,y,560,330);center(g,structures?"预组设置  /  选择盒面标志卡":"卡组设置",x,y+5,560,LIME);
        text(g,"卡组名称",x+17,y+39,64,TEXT); input(g,name,dt);
        text(g,(structures?"标志卡":"封面")+"  /  "+(chosenCover==0?"保存时从组内随机选择，之后保留":CardStore.name(chosenCover)),x+17,y+66,417,CYAN);
        button(g,x+464,y+61,78,"随机封面",false,()->chosenCover=0);
        var visible=candidates.stream().filter(id->coverFilter.accepts(RuleClient.limit(id),RuleClient.rarity(id))).toList();
        coverPages=Math.max(1,(visible.size()+19)/20);
        coverPage=Math.clamp(coverPage,0,coverPages-1);
        for (int i=0;i<20 && coverPage*20+i<visible.size();i++) {
            int id=visible.get(coverPage*20+i),ax=x+22+i%10*52,ay=y+90+i/10*81;
            var hit=new Hit(ax,ay,46,66,b->chosenCover=id); hits.add(hit);
            if (hit.has(mx,my) || id==chosenCover) g.fill(ax-2,ay-2,ax+48,ay+68,id==chosenCover?LIME:CYAN);
            art(g,id,ax,ay,46,66);
        }
        if (visible.isEmpty()) center(g,candidates.isEmpty()?"请先往卡组加入卡片，再选择封面":"无匹配卡片",x,y+148,560,SOFT);
        for (int i=0;i<7;i++) {
            boolean limit=i<4; int bit=1<<(limit?i:i-4);
            String label=limit?com.mcduel.card.CardRules.LIMITS.get(i):com.mcduel.card.CardRules.RARITIES.get(i-4);
            button(g,x+22+i*52,y+253,48,label,((limit?coverFilter.limits:coverFilter.rarities)&bit)!=0,()->{
                if (limit) coverFilter.limits^=bit; else coverFilter.rarities^=bit;
                coverPage=0;
            });
        }
        pager(g,x+399,y+253,140,coverPage,coverPages,i->coverPage=i);
        text(g,structures?"物品名："+com.mcduel.card.StructureDeck.label(name.getValue()):"确认后，记得保存卡组",x+18,y+298,290,SOFT);
        button(g,x+320,y+293,100,"取消",false,this::onClose);
        button(g,x+439,y+293,100,"确认",true,()->{
            cover=chosenCover; titleText=name.getValue().strip(); if (titleText.isBlank()) titleText="未命名卡组";
            switchTo(Mode.EDIT);message("设置已更改，请保存卡组",GOLD);
        });
    }
    private void confirm(GuiGraphics g) {
        boolean delete=mode==Mode.DELETE;
        int x=(w-336)/2,y=(h-120)/2;
        panel(g,x,y,336,120);center(g,delete?"删除卡组":"放弃未保存的修改？",x,y+5,336,RED);
        center(g,titleText,x+10,y+32,316,TEXT);
        center(g,delete?(structures?"删除后，已发出的该预组盒将无法开启。":"删除后将释放这副卡组占用的全部卡片。 "):"不会改动之前已保存的卡组。",x,y+52,336,SOFT);
        button(g,x+50,y+83,104,"取消",false,this::onClose);
        button(g,x+182,y+83,104,delete?"确认删除":"放弃修改",false,()->{
            if(delete)send(DeckWire.DELETE);else switchTo(Mode.SHELF);
        });
    }
    private void beginFilter() {
        switchTo(Mode.FILTER); message("",SOFT);
        dialog=new CardFilterDialog(font,filter,next->{filter=next;refilter();switchTo(Mode.EDIT);},this::onClose);
    }
    private void setBox(EditBox b) {
        if (focus!=null) focus.setFocused(false);
        focus=b; if (focus!=null) focus.setFocused(true);
    }
    @Override public boolean keyPressed(int key,int scan,int mods) {
        if (mode==Mode.FILTER) return dialog.key(key,scan,mods);
        if (mode==Mode.IMPORT && Screen.isPaste(key)) { readCode(null); return true; }
        if (mode==Mode.SHARE && Screen.isCopy(key)) { copyCode(); return true; }
        if (key==256) {onClose();return true;}
        if (focus!=null) {
            if (key==257 || key==335) setBox(null); else focus.keyPressed(key,scan,mods);
            return true;
        }
        return super.keyPressed(key,scan,mods);
    }
    @Override public boolean charTyped(char c,int mods) {
        return mode==Mode.FILTER ? dialog.typed(c,mods) : focus!=null && focus.charTyped(c,mods);
    }
    @Override public boolean mouseScrolled(double x,double y,double dx,double dy) {
        x/=scale; y/=scale; int d=dy<0?1:-1;
        if (dy==0 || pending) return true;
        if (mode==Mode.FILTER) return dialog.scroll(dy);
        if (mode==Mode.IMPORT || mode==Mode.SHARE) lineOffset=Math.clamp(lineOffset+3*d,0,Math.max(0,codeLines.size()-10));
        if (mode==Mode.SHELF) shelfPage+=d;
        if (mode==Mode.SETUP) coverPage+=d;
        if (mode==Mode.EDIT) {
            // Only a real page turn takes precedence over reading the current card.
            int next=poolPage+d;
            if (x>=right && next>=0 && next<poolPages) poolPage=next;
            else scroll=Math.clamp(scroll+d*2,0,scrollMax);
        }
        return true;
    }
    @Override public boolean mouseClicked(double x,double y,int button) {
        if (pending) return true;
        x/=scale;y/=scale;
        if (mode==Mode.FILTER) return dialog.click(x,y,button);
        for (var box:boxes) if (box.isMouseOver(x,y)) { setBox(box);box.mouseClicked(x,y,button);return true; }
        setBox(null);
        for (var hit:hits) if (hit.has(x,y)) { hit.action.accept(button);return true; }
        if (button==1 && mode!=Mode.EDIT && mode!=Mode.SHELF) onClose();
        return true;
    }
}
