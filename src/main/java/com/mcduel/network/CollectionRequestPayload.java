package com.mcduel.network;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/**
 * C2S: "send me my current collection" (sent when the F8 CollectionScreen opens and when
 * the Refresh button is clicked). No fields.
 */
public record CollectionRequestPayload() implements CustomPacketPayload {
    public static final Type<CollectionRequestPayload> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath("mcduel", "collection_request"));

    public static final StreamCodec<FriendlyByteBuf, CollectionRequestPayload> STREAM_CODEC =
            StreamCodec.unit(new CollectionRequestPayload());

    @Override
    public Type<CollectionRequestPayload> type() {
        return TYPE;
    }
}
