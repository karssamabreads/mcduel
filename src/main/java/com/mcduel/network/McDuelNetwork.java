package com.mcduel.network;

import com.mcduel.card.CardStore;
import com.mcduel.client.CollectionClient;
import com.mcduel.collection.CollectionActions;
import com.mcduel.collection.CollectionData;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * NeoForge custom payload wiring for the collection GUI (task-17).
 *
 * <ul>
 *   <li>C2S {@link CollectionRequestPayload}: reply with the caller's collection snapshot.</li>
 *   <li>C2S {@link CardMaterializePayload}: server-side materialize (shared
 *       {@link CollectionActions#materialize}: {@code removeCard} + unique serial +
 *       {@code mcduel:card} item), then reply with a fresh sync + status.</li>
 *   <li>S2C {@link CollectionSyncPayload}: handled by {@link CollectionClient#handleSync}
 *       on the client (updates the cache / open CollectionScreen).</li>
 * </ul>
 *
 * <p>No collection data is ever read from world files by the client; the server is the only
 * authority and sends the snapshot over this payload channel. The existing
 * {@code /mcduel} commands stay usable and share the same materialize logic.
 */
public final class McDuelNetwork {
    private static final Logger LOG = LoggerFactory.getLogger("mcduel/network");

    private McDuelNetwork() {
    }

    /** Called from the mod constructor via the mod event bus. */
    public static void register(RegisterPayloadHandlersEvent event) {
        PayloadRegistrar registrar = event.registrar("7");
        BoosterWire.register(registrar);
        RuleWire.register(registrar);
        DuelWire.register(registrar);
        DeckWire.register(registrar);
        registrar.playToServer(CollectionRequestPayload.TYPE, CollectionRequestPayload.STREAM_CODEC,
                McDuelNetwork::handleRequest);
        registrar.playToServer(CardMaterializePayload.TYPE, CardMaterializePayload.STREAM_CODEC,
                McDuelNetwork::handleMaterialize);
        registrar.playToClient(CollectionSyncPayload.TYPE, CollectionSyncPayload.STREAM_CODEC,
                (p,c) -> CollectionClient.handleSync(p,c));
        LOG.info("registered mcduel payloads: collection_request/card_materialize (C2S), collection_sync (S2C)");
    }

    private static void handleRequest(CollectionRequestPayload payload, IPayloadContext context) {
        Player player = context.player();
        if (!(player instanceof ServerPlayer serverPlayer)) {
            return;
        }
        context.enqueueWork(() -> {
            CollectionData data = CollectionData.get(serverPlayer.getServer());
            sendSync(serverPlayer, data, "");
            LOG.info("collection request by {} -> {} kinds", serverPlayer.getName().getString(),
                    data.view(serverPlayer.getUUID()).size());
        });
    }

    private static void handleMaterialize(CardMaterializePayload payload, IPayloadContext context) {
        Player player = context.player();
        if (!(player instanceof ServerPlayer serverPlayer)) {
            return;
        }
        final int cardId = payload.cardId();
        context.enqueueWork(() -> {
            CollectionData data = CollectionData.get(serverPlayer.getServer());
            CollectionActions.MaterializeResult result =
                    CollectionActions.materialize(data, serverPlayer, cardId, 1);
            final String status;
            if (result.ok()) {
                String serial = result.serials().isEmpty() ? "?" : result.serials().get(0);
                status = "已将" + CardStore.messageName(cardId) + "物品化（序列 " + serial + "）；收藏剩余 " + result.left() + " 张"
                        + (result.dropped() > 0 ? "；背包已满，掉落在脚边" : "");
            } else if ("reserved".equals(result.error())) {
                status = "这张卡已被卡组占用，请先移除并保存。";
            } else if (result.notInPool()) {
                status = "卡牌" + CardStore.messageName(cardId) + "未导入/不在当前卡池（config/mcduel/cards），无法物品化";
            } else {
                status = "收藏中" + CardStore.messageName(cardId) + "数量不足（现有 " + result.have() + " 张），未能物品化";
            }
            LOG.info("collection materialize cardId={} by {} -> {}", cardId,
                    serverPlayer.getName().getString(), status);
            sendSync(serverPlayer, data, status);
        });
    }

    public static void sendSync(ServerPlayer player, CollectionData data, String status) {
        List<CollectionSyncPayload.Entry> entries = new ArrayList<>();
        for (Map.Entry<Integer, Integer> entry : data.view(player.getUUID()).entrySet()) {
            if (com.mcduel.card.CardStore.hasCard(entry.getKey())) {
                entries.add(new CollectionSyncPayload.Entry(entry.getKey(), entry.getValue()));
            }
        }
        PacketDistributor.sendToPlayer(player, new CollectionSyncPayload(entries, status == null ? "" : status));
    }
}
