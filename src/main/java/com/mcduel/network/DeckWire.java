package com.mcduel.network;

import com.mcduel.card.CardStore;
import com.mcduel.card.Deck;
import com.mcduel.card.DeckBook;
import com.mcduel.client.DeckScreen;
import com.mcduel.item.StructureBoxItem;
import com.mcduel.collection.CollectionData;
import com.mcduel.collection.DeckData;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;

import java.util.*;

/** Private, bounded catalogue pages. Mutation requests contain no player identity or owned counts. */
public final class DeckWire {
    public static final int LOAD=0, SAVE=1, APPLY=2, DELETE=3, IMPORT=4;
    private static final int PAGE=2048;
    private static final Map<ServerPlayer,Integer> LAST_LOAD=new WeakHashMap<>();

    static void writeDeck(FriendlyByteBuf buf,Deck deck) {
        for (int i=0;i<3;i++) buf.writeVarIntArray(deck.zone(i).stream().mapToInt(Integer::intValue).toArray());
    }
    private static List<Integer> readZone(FriendlyByteBuf buf,int max) {
        return Arrays.stream(buf.readVarIntArray(max)).boxed().toList();
    }
    static Deck readDeck(FriendlyByteBuf buf) { return new Deck(readZone(buf,60),readZone(buf,15),readZone(buf,15)); }
    private static void writeBook(FriendlyByteBuf b,DeckBook book) {
        b.writeUUID(book.active()); b.writeByte(book.entries().size());
        for (var e:book.entries()) {
            b.writeUUID(e.id()); b.writeUtf(e.name(),32); b.writeVarInt(e.cover()); writeDeck(b,e.deck()); b.writeBoolean(e.plan());
        }
    }
    private static DeckBook readBook(FriendlyByteBuf b) {
        UUID selected=b.readUUID(); int count=b.readUnsignedByte();
        if (count>DeckBook.MAX) throw new IllegalArgumentException("卡组数量超出上限");
        var entries=new ArrayList<DeckBook.Entry>();
        for (int i=0;i<count;i++) entries.add(new DeckBook.Entry(b.readUUID(),b.readUtf(32),b.readVarInt(),readDeck(b),b.readBoolean()));
        return new DeckBook(entries,selected);
    }
    public static final int GIVE=5, HEADERS=6;
    public record Request(int session,int op,UUID id,String name,int cover,Deck deck,boolean structures) implements CustomPacketPayload {
        static final Type<Request> TYPE=new Type<>(ResourceLocation.fromNamespaceAndPath("mcduel","deck_request"));
        static final StreamCodec<FriendlyByteBuf,Request> CODEC=StreamCodec.of((b,p)->{
            b.writeInt(p.session); b.writeByte(p.op); b.writeUUID(p.id); b.writeUtf(p.name,32); b.writeVarInt(p.cover); writeDeck(b,p.deck); b.writeBoolean(p.structures);
        },b->new Request(b.readInt(),b.readByte(),b.readUUID(),b.readUtf(32),b.readVarInt(),readDeck(b),b.readBoolean()));
        public Type<Request> type() { return TYPE; }
    }
    public record Reply(int session,int op,String error,DeckBook book,boolean required,int[] page,boolean last)
            implements CustomPacketPayload {
        static final Type<Reply> TYPE=new Type<>(ResourceLocation.fromNamespaceAndPath("mcduel","deck_reply"));
        static final StreamCodec<FriendlyByteBuf,Reply> CODEC=StreamCodec.of((b,p)->{
            b.writeInt(p.session); b.writeByte(p.op); b.writeUtf(p.error,256); writeBook(b,p.book);
            b.writeBoolean(p.required); b.writeVarIntArray(p.page); b.writeBoolean(p.last);
        },b->new Reply(b.readInt(),b.readByte(),b.readUtf(256),readBook(b),b.readBoolean(),b.readVarIntArray(PAGE*5),b.readBoolean()));
        public Type<Reply> type() { return TYPE; }
    }
    static void register(PayloadRegistrar registrar) {
        registrar.playToServer(Request.TYPE,Request.CODEC,(p,c)->{
            if (c.player() instanceof ServerPlayer player) handle(player,p);
        });
        registrar.playToClient(Reply.TYPE,Reply.CODEC,(p,c)->DeckScreen.receive(p));
    }
    public static void syncStructures(ServerPlayer player) {
        var data=DeckData.structures(player);
        var templates=data.book(DeckBook.NONE);
        var headers=new DeckBook(templates.entries().stream().map(e->
                new DeckBook.Entry(e.id(),e.name(),e.cover(),Deck.EMPTY)).toList(),DeckBook.NONE);
        StructureBoxItem.headers(headers);
        int[] numbers=headers.entries().stream().mapToInt(e->data.structureNumber(e.id())).toArray();
        PacketDistributor.sendToPlayer(player,new Reply(0,HEADERS,"",headers,false,numbers,true));
    }
    private static void handle(ServerPlayer player,Request req) {
        if (req.structures && (!player.hasPermissions(2) || req.op==IMPORT || req.op==APPLY) || !req.structures && req.op==GIVE) {
            PacketDistributor.sendToPlayer(player,new Reply(req.session,req.op,"没有预组管理权限",DeckBook.EMPTY,false,new int[0],true));
            return;
        }
        var data=req.structures?DeckData.structures(player):DeckData.get(player);
        var owner=req.structures?DeckBook.NONE:player.getUUID(); var book=data.book(owner);
        var pool=CardStore.snapshot(); boolean required=!req.structures && DeckData.required(player);
        String error=pool.deckError;
        DeckBook next=null;
        int[] page=new int[0];
        if (req.op==LOAD) {
            int tick=player.getServer().getTickCount();
            if (tick-LAST_LOAD.getOrDefault(player,-20)<5) error="打开过快，请稍后重试";
            else if (error.isEmpty()) {
                LAST_LOAD.put(player,tick);
                var collection=CollectionData.get(player.getServer());
                page=new int[PAGE*5]; int n=0;
                for (var e:pool.rules.entrySet()) {
                    if (n==page.length) {
                        PacketDistributor.sendToPlayer(player,new Reply(req.session,LOAD,"",DeckBook.EMPTY,required,page,false));
                        page=new int[PAGE*5]; n=0;
                    }
                    page[n++]=e.getKey(); page[n++]=e.getValue().type(); page[n++]=e.getValue().group();
                    page[n++]=e.getValue().limit(); page[n++]=collection.count(owner,e.getKey());
                }
                page=Arrays.copyOf(page,n);
                if (pool.rules.isEmpty()) error=pool.names.isEmpty()?"主机没有导入卡包":"主机卡表缺少 type 卡片类型";
            }
        } else if (req.op==GIVE) {
            var recipe=book.find(req.id);
            if (recipe==null) error="请先保存预组";
            else if (error.isEmpty()) {
                error=recipe.deck().check(pool.rules,false);
                if (error.isEmpty() && !player.getInventory().add(StructureBoxItem.create(recipe.id()))) error="背包已满，未领取";
            }
        } else if (req.op==DELETE) {
            error=book.find(req.id)==null?"该卡组已不存在":"";
            if (error.isEmpty()) next=book.remove(req.id);
        } else if (req.op==SAVE || req.op==APPLY || req.op==IMPORT) {
            boolean create=req.id.equals(DeckBook.NONE), equip=req.op==APPLY;
            if (create && book.entries().size()>=DeckBook.MAX) error="卡组库已满";
            if (!create && book.find(req.id)==null) error="卡组已不存在，请重新打开卡组库";
            if (req.deck.equals(Deck.EMPTY)) error="至少放入一张卡再保存";
            for (int i=0;i<3;i++) if (req.deck.zone(i).stream().anyMatch(id->id<=0)) error="卡号必须为正数";
            if (error.isEmpty()) {
                var entry=DeckBook.Entry.saved(create?UUID.randomUUID():req.id,req.name,req.cover,req.deck);
                error=req.deck.check(pool.rules,!equip);
                if (req.structures && book.entries().stream().anyMatch(e->!e.id().equals(req.id) && e.name().equals(req.name.strip()))) error="预组名称已存在，请换一个名称";
                if (error.isEmpty() && required) error=DeckData.shortage(player,req.id,req.deck);
                // An imported list can be kept as a non-reserving plan. APPLY never bypasses either check.
                if (!error.isEmpty() && req.op==IMPORT && (create || book.find(req.id).plan())) {
                    entry=entry.asPlan(); error="";
                }
                if (error.isEmpty()) next=book.save(entry,equip);
            }
        } else return;
        if (next!=null) {
            if (req.structures) {
                error=data.saveStructures(next);
                if (error.isEmpty()) player.getServer().getPlayerList().getPlayers().forEach(DeckWire::syncStructures);
            } else data.store(owner,next);
        }
        PacketDistributor.sendToPlayer(player,new Reply(req.session,req.op,error,data.book(owner),required,page,true));
    }
}
