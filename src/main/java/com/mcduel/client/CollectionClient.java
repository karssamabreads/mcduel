package com.mcduel.client;

import com.mcduel.network.CardMaterializePayload;
import com.mcduel.network.CollectionRequestPayload;
import com.mcduel.network.CollectionSyncPayload;
import net.minecraft.client.Minecraft;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;

/**
 * Client-side cache + request helpers for the collection GUI (task-17).
 *
 * <p>The server is the only authority: {@link #request()} asks for a snapshot and
 * {@link #materialize(int)} asks the server to materialize one card (server does
 * {@code removeCard} + unique serial + {@code mcduel:card}). The server answers with a
 * {@link CollectionSyncPayload}; {@link #handleSync} updates this cache and lets an open
 * {@link CollectionScreen} refresh. No world files are read by the client.
 */
public final class CollectionClient {
    private static final Logger LOG = LoggerFactory.getLogger("mcduel/collection");

    private static volatile List<CollectionSyncPayload.Entry> entries = List.of();
    private static volatile String status = "";
    private static volatile boolean loaded = false;
    private static volatile boolean pending = false;

    private CollectionClient() {
    }

    static void clear() {
        entries=List.of(); status=""; loaded=false; pending=false;
    }

    /** Ask the server for the current player's collection snapshot. */
    public static void request() {
        pending = true;
        status = "正在同步收藏…";
        PacketDistributor.sendToServer(new CollectionRequestPayload());
    }

    /** Ask the server to materialize one card from the collection (clicked in the GUI). */
    public static void materialize(int cardId) {
        if (pending) {
            return;
        }
        pending = true;
        status = "正在物品化" + com.mcduel.card.CardStore.messageName(cardId) + "…";
        PacketDistributor.sendToServer(new CardMaterializePayload(cardId));
    }

    /** S2C payload handler (registered by McDuelNetwork). */
    public static void handleSync(CollectionSyncPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> onSync(payload));
    }

    private static void onSync(CollectionSyncPayload payload) {
        var local = com.mcduel.card.CardStore.snapshot();
        var byId = new java.util.LinkedHashMap<Integer,CollectionSyncPayload.Entry>();
        for (var entry : payload.entries()) byId.put(entry.cardId(),entry);
        var sorted = new java.util.ArrayList<CollectionSyncPayload.Entry>();
        var relevant = new java.util.HashMap<Integer,com.mcduel.card.Deck.Rule>();
        for (int id : byId.keySet()) if (local.rules.containsKey(id)) relevant.put(id,local.rules.get(id));
        for (int id : com.mcduel.card.CardOrder.catalogue(relevant,local.details,local.names)) sorted.add(byId.remove(id));
        sorted.addAll(byId.values());
        entries = List.copyOf(sorted);
        status = payload.status() == null ? "" : payload.status();
        loaded = true;
        pending = false;
        LOG.info("collection sync: {} kinds, status={}", entries.size(),
                status.isEmpty() ? "(none)" : status);
        Minecraft mc = Minecraft.getInstance();
        if (mc.screen instanceof CollectionScreen screen) screen.onSync();
        if (mc.screen instanceof DeckScreen editor) editor.inventoryChanged();
        if (mc.screen instanceof PackLookup lookup && lookup.parent instanceof DeckScreen editor) editor.inventoryChanged();
    }

    public static List<CollectionSyncPayload.Entry> entries() {
        return entries;
    }

    public static String status() {
        return status;
    }

    public static boolean loaded() {
        return loaded;
    }

    public static boolean pending() {
        return pending;
    }
}
