package com.mcduel.network;

import com.mcduel.client.McDuelClient;
import com.mcduel.world.WorldDuels;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;
import java.util.Arrays;
import java.util.UUID;

public final class DuelWire {
    public static final int CHECK=0, OPEN=1, FRAME=2, BOARD=3, REMOVE=4;
    public static final int SERIES=5, SERIES_PICK=-6;
    public static final int READY=-2, MOVE=-1, TIMING=-7, SURRENDER=-8, MENU_PICK=-9;
    public static final int MAX_FRAME=4*1024*1024;
    private static final int PART=60000;

    // There is no client-provided seat, card code, deck, ruleset or target for an action.
    public record Input(UUID match, int action, int x, int y) implements CustomPacketPayload {
        static final Type<Input> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("mcduel", "duel_input"));
        static final StreamCodec<FriendlyByteBuf, Input> CODEC = StreamCodec.of((b,p)->{
            b.writeUUID(p.match); b.writeByte(p.action); b.writeInt(p.x); b.writeInt(p.y);
        }, b -> new Input(b.readUUID(), b.readByte(), b.readInt(), b.readInt()));
        public Type<Input> type() { return TYPE; }
    }
    public record Update(UUID match, int kind, int offset, int size, byte[] data) implements CustomPacketPayload {
        static final Type<Update> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("mcduel", "duel_view"));
        static final StreamCodec<FriendlyByteBuf, Update> CODEC = StreamCodec.of((b,p)->{
            b.writeUUID(p.match); b.writeByte(p.kind); b.writeInt(p.offset); b.writeInt(p.size); b.writeByteArray(p.data);
        }, b -> new Update(b.readUUID(), b.readByte(), b.readInt(), b.readInt(), b.readByteArray(PART)));
        public Type<Update> type() { return TYPE; }
    }
    public static void register(PayloadRegistrar r) {
        r.playToServer(Input.TYPE, Input.CODEC, (p,c)->{
            if (c.player() instanceof ServerPlayer player) WorldDuels.input(player,p);
        });
        r.playToClient(Update.TYPE, Update.CODEC, (p,c)->McDuelClient.receive(p));
    }
    public static void send(ServerPlayer player, UUID id, int kind, byte[] data) {
        for (int i=0; i<data.length || i==0; i+=PART) {
            byte[] slice = data.length<=PART ? data : Arrays.copyOfRange(data,i,Math.min(i+PART,data.length));
            PacketDistributor.sendToPlayer(player, new Update(id,kind,i,data.length,slice));
        }
    }
}
