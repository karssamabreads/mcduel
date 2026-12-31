package com.mcduel.collection;

import com.mcduel.card.CardStore;
import com.mcduel.card.StructureFile;
import com.mcduel.card.Deck;
import net.minecraft.server.MinecraftServer;
import org.slf4j.LoggerFactory;
import java.io.IOException;
import com.mcduel.card.DeckBook;
import com.mcduel.card.DeckBook.Entry;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.saveddata.SavedData;

import java.util.*;

/** Personal libraries in overworld storage. Derive reservations instead of debiting/refunding cards. */
public final class DeckData extends SavedData {
    private static final Factory<DeckData> FACTORY=new Factory<>(DeckData::new,DeckData::load,null);
    private static GameRules.Key<GameRules.BooleanValue> requireCards;
    private final Map<UUID,DeckBook> books=new HashMap<>();
    public static void registerRule() {
        requireCards=GameRules.register("mcduelRequireCards",GameRules.Category.PLAYER,GameRules.BooleanValue.create(true));
    }
    public static boolean required(ServerPlayer player) {
        return player.getServer().getGameRules().getBoolean(requireCards);
    }
    public static DeckData get(ServerPlayer player) {
        return player.getServer().overworld().getDataStorage().computeIfAbsent(FACTORY,"mcduel_decks");
    }
    /** The host JSON is authoritative; the world keeps a fallback and supplies pre-JSON recipes. */
    private StructureFile structureFile;
    private boolean sharedStructures;
    public static DeckData structures(MinecraftServer server) {
        return server.overworld().getDataStorage().computeIfAbsent(FACTORY,"mcduel_structures");
    }
    public static DeckData structures(ServerPlayer player) { return structures(player.getServer()); }
    public int structureNumber(UUID id) { return structureFile==null?0:structureFile.number(id); }
    public Entry structureByNumber(int number) {
        if (structureFile==null) throw new IllegalArgumentException("预组目录不可用，请检查 structure_decks.json 后重新加载");
        var id=structureFile.byNumber(number);
        return id==null?null:book(DeckBook.NONE).find(id);
    }
    public String reloadStructures() {
        var next=new StructureFile(CardStore.snapshot().root);
        try {
            var previous=book(DeckBook.NONE);
            var loaded=next.load(previous,!sharedStructures);
            if (!previous.equals(loaded) || !sharedStructures && !previous.entries().isEmpty()) store(DeckBook.NONE,loaded);
            sharedStructures=true;
            structureFile=next;
            return "";
        } catch (IOException | RuntimeException ex) {
            structureFile=null;
            LoggerFactory.getLogger("mcduel/cards").error("预组读取失败，保留原有预组",ex);
            return "structure_decks.json 读取失败，已保留原预组，请检查文件后执行 /mcduel cards reload";
        }
    }
    public String saveStructures(DeckBook next) {
        if (structureFile==null) return "请检查 structure_decks.json 后执行 /mcduel cards reload";
        try {
            structureFile.save(next);
            store(DeckBook.NONE,next);
            return "";
        } catch (IllegalArgumentException ex) { return ex.getMessage(); }
        catch (IOException | SecurityException ex) {
            LoggerFactory.getLogger("mcduel/cards").error("预组写入失败",ex);
            return "未保存，请检查主机 structure_decks.json 的写入权限";
        }
    }
    public DeckBook book(UUID id) { return books.getOrDefault(id,DeckBook.EMPTY); }
    public void store(UUID id,DeckBook book) {
        if (book.entries().isEmpty()) books.remove(id); else books.put(id,book);
        setDirty();
    }
    public static String shortage(ServerPlayer player,UUID except,Deck deck) {
        if (!required(player)) return "";
        var collection=CollectionData.get(player.getServer());
        UUID owner=player.getUUID();
        return DeckBook.shortage(deck,get(player).book(owner).reservations(except),card->collection.count(owner,card));
    }
    private static Deck read(CompoundTag tag) {
        return new Deck(Arrays.stream(tag.getIntArray("main")).boxed().toList(),
                Arrays.stream(tag.getIntArray("extra")).boxed().toList(),
                Arrays.stream(tag.getIntArray("side")).boxed().toList());
    }
    private static CompoundTag write(Entry entry) {
        var tag=new CompoundTag();
        tag.putUUID("id",entry.id()); tag.putString("name",entry.name()); tag.putInt("cover",entry.cover());
        tag.putIntArray("main",entry.deck().main()); tag.putIntArray("extra",entry.deck().extra());
        tag.putIntArray("side",entry.deck().side());
        if (entry.plan()) tag.putBoolean("plan",true);
        return tag;
    }
    public static DeckData load(CompoundTag root,HolderLookup.Provider provider) {
        var data=new DeckData();
        data.sharedStructures=root.getBoolean("sharedStructures");
        for (String key:root.getAllKeys()) {
            UUID owner;
            try { owner=UUID.fromString(key); } catch (IllegalArgumentException ignored) { continue; }
            var tag=root.getCompound(key);
            if (!tag.contains("size")) {
                // Legacy saves used the UUID as the root key, with independent active and draft decks.
                var migrated=DeckBook.EMPTY;
                for (var field:List.of("active","draft")) if (tag.contains(field)) {
                    boolean active=field.equals("active");
                    migrated=migrated.save(Entry.saved(UUID.randomUUID(),active?"我的出战卡组":"我的草稿",0,read(tag.getCompound(field))),active);
                }
                data.store(owner,migrated);
                continue;
            }
            var entries=new ArrayList<Entry>();
            for (int i=0;i<Math.min(DeckBook.MAX,tag.getInt("size"));i++) {
                var t=tag.getCompound("deck"+i);
                if (t.hasUUID("id")) {
                    var entry=Entry.saved(t.getUUID("id"),t.getString("name"),t.getInt("cover"),read(t));
                    entries.add(t.getBoolean("plan")?entry.asPlan():entry);
                }
            }
            data.books.put(owner,new DeckBook(entries,tag.hasUUID("selected")?tag.getUUID("selected"):DeckBook.NONE));
        }
        return data;
    }
    @Override public CompoundTag save(CompoundTag root,HolderLookup.Provider provider) {
        if (sharedStructures) root.putBoolean("sharedStructures",true);
        books.forEach((owner,book)->{
            var tag=new CompoundTag();
            tag.putUUID("selected",book.active()); tag.putInt("size",book.entries().size());
            for (int i=0;i<book.entries().size();i++) tag.put("deck"+i,write(book.entries().get(i)));
            root.put(owner.toString(),tag);
        });
        return root;
    }
}
