package com.mcduel.network;

import io.netty.handler.codec.DecoderException;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

import java.util.ArrayList;
import java.util.List;

/**
 * S2C: the requesting player's full collection snapshot (card id + count per kind) plus an
 * optional human-readable status line (e.g. the result of the last materialize request).
 *
 * <p>Card names are not sent over the wire: the client resolves ids locally from the
 * external config card packs ({@code config/mcduel/cards/**&#47;cards.json}, task-27); no
 * card names are bundled in the jar. Collections are small in the prototype (a handful to
 * a few hundred kinds); the full list is sent each time so the GUI can paginate locally.
 */
public record CollectionSyncPayload(List<Entry> entries, String status) implements CustomPacketPayload {
    public static final Type<CollectionSyncPayload> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath("mcduel", "collection_sync"));

    private static final int MAX_ENTRIES = 100000;

    public record Entry(int cardId, int count) {
    }

    public static final StreamCodec<FriendlyByteBuf, CollectionSyncPayload> STREAM_CODEC = StreamCodec.of(
            (buf, payload) -> {
                List<Entry> list = payload.entries() == null ? List.of() : payload.entries();
                buf.writeVarInt(list.size());
                for (Entry entry : list) {
                    buf.writeVarInt(entry.cardId());
                    buf.writeVarInt(entry.count());
                }
                buf.writeUtf(payload.status() == null ? "" : payload.status(), 512);
            },
            buf -> {
                int n = buf.readVarInt();
                if (n < 0 || n > MAX_ENTRIES) {
                    throw new DecoderException("mcduel: invalid collection entry count " + n);
                }
                List<Entry> list = new ArrayList<>(n);
                for (int i = 0; i < n; i++) {
                    list.add(new Entry(buf.readVarInt(), buf.readVarInt()));
                }
                String status = buf.readUtf(512);
                return new CollectionSyncPayload(list, status);
            });

    @Override
    public Type<CollectionSyncPayload> type() {
        return TYPE;
    }
}
