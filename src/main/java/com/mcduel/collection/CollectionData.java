package com.mcduel.collection;

import com.mcduel.card.CardStore;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.saveddata.SavedData;

import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

/**
 * Per-world player card collection + serial issuance ledger.
 *
 * <p>Stored as a {@link SavedData} in the overworld's data storage, i.e. one file per
 * Minecraft save: {@code <world>/data/mcduel_collection.dat}. Data model:
 * <ul>
 *   <li>{@code players.<uuid>.cards.<cardId> = count} - the player's collection;</li>
 *   <li>{@code players.<uuid>.starter = true} - the one-time starter set was granted;</li>
 *   <li>{@code issued.<serial> = true} - every serial ever issued (never reused).</li>
 * </ul>
 *
 * <p>Important invariants (prototype):
 * <ul>
 *   <li>Materializing a card removes it from the collection first; the card exists only as
 *       an item afterwards. If that item is dropped, destroyed or lost, the card is gone -
 *       there is no item-to-collection compensation and the ledger keeps the serial reserved.</li>
 *   <li>Redeeming a card item adds {@code cardId} to the <em>using</em> player's collection
 *       and shrinks the item by one. Any player holding a card item may redeem it.</li>
 *   <li>Collections are keyed by player UUID and live in the world save, so different worlds
 *       and different players are isolated.</li>
 * </ul>
 */
public final class CollectionData extends SavedData {
    /** File name inside {@code <world>/data/} (SavedData adds the .dat suffix). */
    public static final String DATA_NAME = "mcduel_collection";

    /**
     * Configurable starter collection: 5 real card codes from the local YGOPro2 cdb
     * (Blue-Eyes White Dragon, Dark Magician, Red-Eyes Black Dragon, Pot of Greed,
     * Monster Reborn). We deliberately do NOT pre-register the 15k card pool as items.
     * Set {@link #AUTO_SEED_ON_JOIN} to false to disable the automatic first-join seed;
     * {@code /mcduel collection seed} still grants it explicitly.
     */
    public static final int[] STARTER_CARDS = {89631139, 46986414, 74677422, 55144522, 83764718};

    /** If true, a player receives {@link #STARTER_CARDS} once, on their first join to this world. */
    public static final boolean AUTO_SEED_ON_JOIN = true;

    private final Map<UUID, Map<Integer, Integer>> collections = new HashMap<>();
    private final Map<UUID,Integer> dryPacks=new HashMap<>();
    public int dryPacks(UUID player) { return dryPacks.getOrDefault(player,0); }
    public void award(UUID player, com.mcduel.card.Boosters.Draw draw) {
        for (int i=0;i<draw.pairs().length;i+=2) addCard(player,draw.pairs()[i],1);
        if (draw.misses()==0) dryPacks.remove(player); else dryPacks.put(player,draw.misses());
        setDirty();
    }
    private final Set<String> issuedSerials = new HashSet<>();
    private final Set<UUID> starterGranted = new HashSet<>();

    public static final SavedData.Factory<CollectionData> FACTORY =
            new SavedData.Factory<>(CollectionData::new, CollectionData::load, null);

    public static CollectionData get(MinecraftServer server) {
        return server.overworld().getDataStorage().computeIfAbsent(FACTORY, DATA_NAME);
    }

    // -- persistence ---------------------------------------------------------
    public static CollectionData load(CompoundTag tag, HolderLookup.Provider registries) {
        CollectionData data = new CollectionData();
        CompoundTag players = tag.getCompound("players");
        for (String uuidText : players.getAllKeys()) {
            UUID uuid;
            try {
                uuid = UUID.fromString(uuidText);
            } catch (IllegalArgumentException e) {
                continue;
            }
            CompoundTag playerTag = players.getCompound(uuidText);
            int misses=playerTag.getInt("dryPacks");
            if (misses>0 && misses<10) data.dryPacks.put(uuid,misses);
            CompoundTag cards = playerTag.getCompound("cards");
            Map<Integer, Integer> map = new LinkedHashMap<>();
            for (String idText : cards.getAllKeys()) {
                try {
                    int cardId = Integer.parseInt(idText);
                    int count = cards.getInt(idText);
                    if (cardId > 0 && count > 0) {
                        map.put(cardId, count);
                    }
                } catch (NumberFormatException ignored) {
                    // ignore malformed entries instead of failing the whole world load
                }
            }
            if (!map.isEmpty()) {
                data.collections.put(uuid, map);
            }
            if (playerTag.getBoolean("starter")) {
                data.starterGranted.add(uuid);
            }
        }
        CompoundTag issued = tag.getCompound("issued");
        data.issuedSerials.addAll(issued.getAllKeys());
        return data;
    }

    @Override
    public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        CompoundTag players = new CompoundTag();
        for (Map.Entry<UUID, Map<Integer, Integer>> entry : collections.entrySet()) {
            CompoundTag playerTag = new CompoundTag();
            CompoundTag cards = new CompoundTag();
            for (Map.Entry<Integer, Integer> card : entry.getValue().entrySet()) {
                if (card.getValue() > 0) {
                    cards.putInt(Integer.toString(card.getKey()), card.getValue());
                }
            }
            playerTag.put("cards", cards);
            playerTag.putBoolean("starter", starterGranted.contains(entry.getKey()));
            players.put(entry.getKey().toString(), playerTag);
        }
        // Keep the starter flag even when the player has since materialized every card.
        for (UUID uuid : starterGranted) {
            if (!collections.containsKey(uuid)) {
                CompoundTag playerTag = new CompoundTag();
                playerTag.put("cards", new CompoundTag());
                playerTag.putBoolean("starter", true);
                players.put(uuid.toString(), playerTag);
            }
        }
        // Keep progress even if all cards have since been materialized.
        dryPacks.forEach((uuid,n)->{
            var data=players.getCompound(uuid.toString());
            data.putInt("dryPacks",n); players.put(uuid.toString(),data);
        });
        tag.put("players", players);
        CompoundTag issued = new CompoundTag();
        for (String serial : issuedSerials) {
            issued.putBoolean(serial, true);
        }
        tag.put("issued", issued);
        return tag;
    }

    // -- collection queries / mutations --------------------------------------
    /** Read-only snapshot of one player's collection, sorted by card id. */
    public Map<Integer, Integer> view(UUID player) {
        Map<Integer, Integer> map = collections.get(player);
        if (map == null || map.isEmpty()) {
            return Collections.emptyMap();
        }
        return Collections.unmodifiableMap(new TreeMap<>(map));
    }

    public int count(UUID player, int cardId) {
        Map<Integer, Integer> map = collections.get(player);
        return map == null ? 0 : map.getOrDefault(cardId, 0);
    }

    /** Remove only stored copies; preserve starter history, pity and issued items. */
    public long clearCards(UUID player) {
        var cards=collections.remove(player);
        if (cards==null) return 0;
        setDirty();
        return cards.values().stream().mapToLong(Integer::longValue).sum();
    }

    public int distinct(UUID player) {
        Map<Integer, Integer> map = collections.get(player);
        return map == null ? 0 : map.size();
    }

    public int total(UUID player) {
        Map<Integer, Integer> map = collections.get(player);
        if (map == null) {
            return 0;
        }
        int sum = 0;
        for (int n : map.values()) {
            sum += n;
        }
        return sum;
    }

    /** Add {@code delta} copies of {@code cardId} to the player's collection. */
    public void addCard(UUID player, int cardId, int delta) {
        if (cardId <= 0 || delta <= 0) {
            return;
        }
        collections.computeIfAbsent(player, k -> new LinkedHashMap<>())
                .merge(cardId, delta, Integer::sum);
        setDirty();
    }

    /** Remove {@code delta} copies; returns false and changes nothing when not enough are owned. */
    public boolean removeCard(UUID player, int cardId, int delta) {
        if (cardId <= 0 || delta <= 0) {
            return false;
        }
        Map<Integer, Integer> map = collections.get(player);
        if (map == null) {
            return false;
        }
        int have = map.getOrDefault(cardId, 0);
        if (have < delta) {
            return false;
        }
        if (have == delta) {
            map.remove(cardId);
        } else {
            map.put(cardId, have - delta);
        }
        if (map.isEmpty()) {
            collections.remove(player);
        }
        setDirty();
        return true;
    }

    /**
     * Grant the configurable starter set exactly once per player. Returns true when granted,
     * false when this player already received it (including after the cards were materialized).
     *
     * <p>task-31: only starter cards that are imported in the current config card packs are
     * granted; the one-time flag is still consumed even when none are allowed, so missing
     * starters are never back-filled later (the pack pool is authoritative).
     */
    public boolean seedStarter(UUID player) {
        return seedStarter(player, CardStore::hasCard);
    }

    /** Starter ids that are currently in the config card pool (order preserved). */
    public static int[] allowedStarterIds() {
        int n = 0;
        for (int id : STARTER_CARDS) {
            if (CardStore.hasCard(id)) {
                n++;
            }
        }
        int[] out = new int[n];
        int k = 0;
        for (int id : STARTER_CARDS) {
            if (CardStore.hasCard(id)) {
                out[k++] = id;
            }
        }
        return out;
    }

    public boolean seedStarter(UUID player, java.util.function.IntPredicate allowed) {
        if (!starterGranted.add(player)) {
            return false;
        }
        for (int cardId : STARTER_CARDS) {
            if (allowed == null || allowed.test(cardId)) {
                addCard(player, cardId, 1);
            }
        }
        setDirty();
        return true;
    }

    public boolean starterGranted(UUID player) {
        return starterGranted.contains(player);
    }

    // -- serial issuance ledger ----------------------------------------------
    /**
     * Allocate a fresh unique serial (UUID) and reserve it forever in the world ledger.
     * A serial is never reused, even after its item is redeemed/lost; the ledger is an
     * audit/reservation record only and is NOT a recovery key for lost cards.
     */
    public String issueSerial() {
        for (int attempt = 0; attempt < 64; attempt++) {
            String serial = UUID.randomUUID().toString();
            if (issuedSerials.add(serial)) {
                setDirty();
                return serial;
            }
        }
        throw new IllegalStateException("mcduel: could not allocate a unique card serial");
    }

    /** True when this serial was issued by this world (audit helper; not used for compensation). */
    public boolean isSerialIssued(String serial) {
        return serial != null && issuedSerials.contains(serial);
    }

    /** Number of serials issued in this world (audit helper). */
    public int issuedSerialCount() {
        return issuedSerials.size();
    }
}
