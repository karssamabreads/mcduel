package com.mcduel.network;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/**
 * C2S: materialize one copy of {@code cardId} from the sender's collection into a
 * {@code mcduel:card} item (server checks availability, decrements the collection, issues a
 * unique serial and gives the item; the server then answers with a fresh
 * {@link CollectionSyncPayload}).
 */
public record CardMaterializePayload(int cardId) implements CustomPacketPayload {
    public static final Type<CardMaterializePayload> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath("mcduel", "card_materialize"));

    public static final StreamCodec<FriendlyByteBuf, CardMaterializePayload> STREAM_CODEC =
            StreamCodec.of((buf, payload) -> buf.writeVarInt(payload.cardId()),
                    buf -> new CardMaterializePayload(buf.readVarInt()));

    @Override
    public Type<CardMaterializePayload> type() {
        return TYPE;
    }
}
