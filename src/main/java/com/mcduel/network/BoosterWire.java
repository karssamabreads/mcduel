package com.mcduel.network;

import com.mcduel.card.Boosters;
import com.mcduel.card.CardStore;
import com.mcduel.card.DeckBook;
import com.mcduel.card.StructureDeck;
import com.mcduel.collection.DeckData;
import com.mcduel.client.BoosterClient;
import com.mcduel.collection.CollectionData;
import com.mcduel.item.BoosterItem;
import com.mcduel.item.BoosterBoxItem;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;
import java.util.*;

/** Server thread only. Clients see the public covers, never other players' inventories or progress. */
public final class BoosterWire {
    public static final int LOAD=1, SAVE=2, GIVE=3, OPEN=4, MENU=5, ERROR=6, GIVE_BOX=7, LOOKUP=8, CONTENTS=9;
    public static final int STRUCTURES=10, UNLISTED=11, UNLISTED_PART=12, DELETE=13, SAVE_FULL=14;
    public static final int PAGE=5000;
    private static Boosters book;
    private static int revision;
    private static final Random RNG=new java.security.SecureRandom();
    private static final Map<ServerPlayer,List<Integer>> pending=new WeakHashMap<>();
    private static final int[] EMPTY={};
    private static ResourceLocation key(String path) { return ResourceLocation.fromNamespaceAndPath("mcduel",path); }
    public record Header(String id,String name,int cover,int size,String problem,int number) {
        public boolean fullPool() { return cover==Boosters.ROTATING; }
    }
    public record Catalogue(int revision,List<Header> headers) implements CustomPacketPayload {
        static final Type<Catalogue> TYPE=new Type<>(key("booster_catalogue"));
        static final StreamCodec<FriendlyByteBuf,Catalogue> CODEC=StreamCodec.of((b,p)->{
            b.writeInt(p.revision); b.writeVarInt(p.headers.size());
            for (var h:p.headers) {
                b.writeUtf(h.id,36); b.writeUtf(h.name,Boosters.NAME); b.writeInt(h.cover); b.writeInt(h.size); b.writeUtf(h.problem,128); b.writeVarInt(h.number);
            }
        },b->{
            int rev=b.readInt(),n=b.readVarInt();
            if (n<0 || n>Boosters.MAX_PACKS) throw new IllegalArgumentException();
            var list=new ArrayList<Header>();
            for (int i=0;i<n;i++) list.add(new Header(b.readUtf(36),b.readUtf(Boosters.NAME),b.readInt(),b.readInt(),b.readUtf(128),b.readVarInt()));
            return new Catalogue(rev,list);
        });
        public Type<Catalogue> type() { return TYPE; }
    }
    public record Request(int action,int revision,String id,String name,int value,int offset,boolean last,int[] cards) implements CustomPacketPayload {
        static final Type<Request> TYPE=new Type<>(key("booster_action"));
        static final StreamCodec<FriendlyByteBuf,Request> CODEC=StreamCodec.of((b,p)->{
            b.writeByte(p.action); b.writeInt(p.revision); b.writeUtf(p.id,36); b.writeUtf(p.name,Boosters.NAME);
            b.writeInt(p.value); b.writeInt(p.offset); b.writeBoolean(p.last); b.writeVarIntArray(p.cards);
        },b->new Request(b.readByte(),b.readInt(),b.readUtf(36),b.readUtf(Boosters.NAME),b.readInt(),b.readInt(),b.readBoolean(),b.readVarIntArray(PAGE)));
        public Type<Request> type() { return TYPE; }
    }
    public record Reply(int action,String id,String message,int misses,int[] data) implements CustomPacketPayload {
        static final Type<Reply> TYPE=new Type<>(key("booster_reply"));
        static final StreamCodec<FriendlyByteBuf,Reply> CODEC=StreamCodec.of((b,p)->{
            b.writeByte(p.action); b.writeUtf(p.id,36); b.writeUtf(p.message,256); b.writeByte(p.misses); b.writeVarIntArray(p.data);
        },b->new Reply(b.readByte(),b.readUtf(36),b.readUtf(256),b.readByte(),b.readVarIntArray(Boosters.MAX_CARDS)));
        public Type<Reply> type() { return TYPE; }
    }
    /** Public templates only: at most 100 immutable decks of 60+15+15 cards. No account data. */
    public record Structures(int card,List<StructureDeck.Hit> hits) implements CustomPacketPayload {
        static final Type<Structures> TYPE=new Type<>(key("structure_catalogue"));
        static final StreamCodec<FriendlyByteBuf,Structures> CODEC=StreamCodec.of((b,p)->{
            b.writeInt(p.card); b.writeVarInt(p.hits.size());
            for (var h:p.hits) {
                b.writeUtf(h.name(),32); b.writeInt(h.cover());
                DeckWire.writeDeck(b,h.deck());
            }
        },b->{
            int card=b.readInt(), n=b.readVarInt();
            if (n<0 || n>DeckBook.MAX) throw new IllegalArgumentException("预组数量超出上限");
            var hits=new ArrayList<StructureDeck.Hit>();
            for (int i=0;i<n;i++) hits.add(new StructureDeck.Hit(b.readUtf(32),b.readInt(),
                    DeckWire.readDeck(b),card));
            return new Structures(card,hits);
        });
        public Type<Structures> type() { return TYPE; }
    }
    static void register(PayloadRegistrar registrar) {
        registrar.playToClient(Structures.TYPE,Structures.CODEC,(p,c)->BoosterClient.structures(p));
        registrar.playToClient(Catalogue.TYPE,Catalogue.CODEC,(p,c)->BoosterClient.catalogue(p));
        registrar.playToClient(Reply.TYPE,Reply.CODEC,(p,c)->BoosterClient.receive(p));
        registrar.playToServer(Request.TYPE,Request.CODEC,(p,c)->{
            if (c.player() instanceof ServerPlayer player) handle(player,p);
        });
    }
    public static String name(String id) {
        var pack=book==null?null:book.get(id); return pack==null?null:pack.name();
    }
    public static void libraryChanged() { pending.clear(); revision++; }
    public static String reload() {
        libraryChanged();
        try { book=new Boosters(CardStore.snapshot().root); return ""; }
        catch (Exception ex) {
            book=null; com.mojang.logging.LogUtils.getLogger().error("无法读取卡包配置",ex);
            return "无法读取 "+Boosters.FILE+"，请修复后执行 /mcduel cards reload";
        }
    }
    public static void forEachNumber(java.util.function.BiConsumer<Integer,String> consumer) {
        if (book!=null) for (var pack:book.all()) consumer.accept(book.number(pack.id()),pack.name());
    }
    public static Boosters.Pack byNumber(int number) {
        if (book==null) throw new IllegalArgumentException("卡包目录不可用，请检查 "+Boosters.FILE+" 后重新加载");
        return book.byNumber(number);
    }
    public static String problem(Boosters.Pack p) {
        return problem(p,CardStore.snapshot());
    }
    private static String problem(Boosters.Pack p,CardStore.Snapshot snap) {
        var ids=snap.names.keySet();
        return snap.deckError.isEmpty()?p.problem(ids,p.tiers(snap.settings,ids)):"主机规则文件异常";
    }
    private static Catalogue catalogue() {
        var list=new ArrayList<Header>();
        var snap=CardStore.snapshot();
        String fullProblem=null;
        if (book!=null) for (var p:book.all()) {
            if (p.fullPool() && fullProblem==null) fullProblem=problem(p,snap);
            list.add(new Header(p.id(),p.name(),p.cover(),p.pool(snap.names.keySet()).size(),
                    p.fullPool()?fullProblem:problem(p,snap),book.number(p.id())));
        }
        return new Catalogue(revision,list);
    }
    public static void sync(ServerPlayer player) { PacketDistributor.sendToPlayer(player,catalogue()); }
    public static void broadcast(MinecraftServer server) {
        var catalogue=catalogue();
        for (var p:server.getPlayerList().getPlayers()) PacketDistributor.sendToPlayer(p,catalogue);
    }
    public static int edit(ServerPlayer player) {
        if (!player.hasPermissions(2)) return 0;
        if (book==null) { error(player,"请检查主机 "+Boosters.FILE+" 并重新加载"); return 0; }
        sync(player); return RuleWire.open(player,RuleWire.BOOSTERS);
    }
    /** A failed catalogue load is not evidence of deletion. Never inspect the client's cover cache here. */
    public static boolean usable(ServerPlayer player,String id,Runnable discard) {
        if (player.isSpectator() || !player.isAlive()) return false;
        if (book==null) { error(player,"主机卡包配置读取失败，未消耗物品"); return false; }
        if (book.get(id)!=null) return true;
        discard.run();
        return false;
    }
    public static void menu(ServerPlayer player,String id) {
        reply(player,MENU,id,"",CollectionData.get(player.getServer()).dryPacks(player.getUUID()),EMPTY);
    }
    private static void reply(ServerPlayer p,int action,String id,String message,int misses,int[] cards) {
        PacketDistributor.sendToPlayer(p,new Reply(action,id,message,misses,cards));
    }
    private static void error(ServerPlayer p,String message) { reply(p,ERROR,"",message,0,EMPTY); }
    private static void handle(ServerPlayer player,Request req) {
        if (req.action==STRUCTURES) {
            if (req.value<0) return;
            var templates=DeckData.structures(player).book(DeckBook.NONE);
            PacketDistributor.sendToPlayer(player,new Structures(req.value,StructureDeck.containing(templates,req.value)));
            return;
        }
        if (req.action==LOOKUP) {
            // Public read only. Reply with indices into this exact catalogue revision,
            // not pack contents, drop probabilities or any private collection data.
            if (req.value<=0) return;
            if (req.revision!=revision) sync(player);
            int[] matches=book==null?EMPTY:book.containing(req.value,CardStore.snapshot().names.keySet());
            reply(player,LOOKUP,Integer.toString(req.value),book==null?"主机卡包配置读取失败":"",0,matches);
            return;
        }
        // The terminal can inspect a single public pool, even if it is not ready to open.
        // Keep workshop actions, rewards and player state out of this read-only request.
        if (req.action==CONTENTS) {
            if (req.revision!=revision) sync(player);
            var pack=book==null?null:book.get(req.id);
            if (pack==null) reply(player,CONTENTS,req.id,"卡包已不存在，请返回列表",0,EMPTY);
            else reply(player,CONTENTS,req.id,"",0,pack.cards().stream().mapToInt(Integer::intValue).toArray());
            return;
        }
        if (req.action!=OPEN && !player.hasPermissions(2)) { error(player,"需要管理员权限"); return; }
        if (!player.isAlive() || player.isSpectator()) { error(player,"当前状态不可操作"); return; }
        if (book==null || revision!=req.revision) { error(player,"卡包目录已更新，请重新打开"); return; }
        if (req.action==DELETE) {
            var old=book.get(req.id);
            if (old==null) { error(player,"卡包已不存在"); return; }
            try {
                book.delete(old.id());
                pending.clear(); revision++; broadcast(player.getServer());
                reply(player,DELETE,old.id(),"已删除「"+old.name()+"」",0,EMPTY);
            } catch (IllegalArgumentException ex) { error(player,ex.getMessage()); }
            catch (java.io.IOException ex) {
                com.mojang.logging.LogUtils.getLogger().error("删除卡包失败",ex);
                error(player,"卡包删除失败，请检查写入权限");
            }
            return;
        }
        var snap=CardStore.snapshot();
        if (!snap.deckError.isEmpty()) { error(player,snap.deckError); return; }
        if (req.action==UNLISTED) {
            // Admin only. Use the reverse index once per catalogue revision, not a lookup per card.
            int[] ids=book.unlisted(snap.names.keySet());
            String tag=Integer.toString(revision);
            int start=0;
            while (ids.length-start>PAGE) {
                reply(player,UNLISTED_PART,tag,"",0,Arrays.copyOfRange(ids,start,start+PAGE));
                start+=PAGE;
            }
            reply(player,UNLISTED,tag,"",0,Arrays.copyOfRange(ids,start,ids.length));
            return;
        }
        var pack=book.get(req.id);
        if ((req.action==SAVE || req.action==SAVE_FULL) && (req.id.isEmpty() || pack!=null)) {
            save(player,req,snap); return;
        }
        if (pack==null) { error(player,"卡包不存在"); return; }
        if (req.action==LOAD) {
            reply(player,LOAD,req.id,"",0,pack.cards().stream().mapToInt(Integer::intValue).toArray()); return;
        }
        if (req.value<1 || req.value>(req.action==OPEN?Boosters.MAX_BATCH:64)) { error(player,"数量无效"); return; }
        var bins=pack.tiers(snap.settings,snap.names.keySet());
        String problem=pack.problem(snap.names.keySet(),bins);
        if (!problem.isEmpty()) { error(player,problem+"，请先补齐"); return; }
        if (req.action==GIVE || req.action==GIVE_BOX) {
            boolean box=req.action==GIVE_BOX;
            var stack=box?BoosterBoxItem.create(req.id,req.value):BoosterItem.create(req.id,req.value);
            if (!BoosterBoxItem.fits(player,stack)) { error(player,"背包空间不足"); return; }
            player.getInventory().add(stack); player.inventoryMenu.broadcastChanges();
            reply(player,req.action,req.id,"已领取「"+pack.name()+"」×"+req.value+(box?" 盒":" 包"),0,EMPTY);
        } else if (req.action==OPEN) open(player,req,bins);
    }
    private static void save(ServerPlayer player,Request req,CardStore.Snapshot snap) {
        List<Integer> cards;
        if (req.action==SAVE_FULL) {
            pending.remove(player);
            if (!req.last || req.offset!=0 || req.cards.length!=0) { error(player,"全卡池无需上传卡片"); return; }
            cards=List.of();
        } else {
            // Split large fixed pools into bounded client packets. Never publish a partial page.
            if (req.offset==0) pending.put(player,new ArrayList<>());
            cards=pending.get(player);
            if (cards==null || cards.size()!=req.offset || req.cards.length==0 || cards.size()+req.cards.length>Boosters.MAX_CARDS) {
                pending.remove(player); error(player,"卡池数据不完整"); return;
            }
            for (int card:req.cards) cards.add(card);
            if (!req.last) return;
            pending.remove(player);
        }
        try {
            String id=req.id.isEmpty()?UUID.randomUUID().toString():req.id;
            var pack=req.action==SAVE_FULL?Boosters.Pack.full(id,req.name):new Boosters.Pack(id,req.name,req.value,cards);
            if (!snap.names.keySet().containsAll(cards)) { error(player,"请先移除主机缺少的卡片"); return; }
            book.save(pack); libraryChanged(); broadcast(player.getServer());
            reply(player,SAVE,pack.id(),"已保存「"+pack.name()+"」",0,EMPTY);
        } catch (IllegalArgumentException ex) { error(player,ex.getMessage()); }
        catch (java.io.IOException ex) { com.mojang.logging.LogUtils.getLogger().error("保存卡包失败",ex); error(player,"卡包保存失败，请检查写入权限"); }
    }
    private static void open(ServerPlayer p,Request req,List<List<Integer>> bins) {
        var inv=p.getInventory(); int have=0;
        var slots=new ArrayList<Integer>();
        for (int slot=0;slot<inv.getContainerSize() && have<req.value;slot++) {
            var stack=inv.getItem(slot);
            if (req.id.equals(BoosterItem.id(stack))) { slots.add(slot); have+=stack.getCount(); }
        }
        if (have<req.value) { error(p,"持有数量不足，未消耗卡包"); return; }
        var collection=CollectionData.get(p.getServer());
        var draw=Boosters.draw(bins,req.value,collection.dryPacks(p.getUUID()),RNG);
        int left=req.value;
        for (int slot:slots) left-=inv.removeItem(slot,left).getCount();
        inv.setChanged(); collection.award(p.getUUID(),draw);
        p.inventoryMenu.broadcastChanges();
        McDuelNetwork.sendSync(p,collection,"");
        reply(p,OPEN,req.id,"",draw.misses(),draw.pairs());
    }
}
