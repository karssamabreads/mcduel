package com.mcduel.amfx;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;

/** 服务端 → 客户端：「在这里放某个特效」。只带名字、位置、朝向，不带任何代码。 */
final class FxNet {
    private static CustomPacketPayload.Type<Msg> type;
    private static final StreamCodec<FriendlyByteBuf, Msg> CODEC = StreamCodec.of((b, m) -> m.write(b), Msg::read);

    private FxNet() {}

    static void register(String modid, IEventBus modBus) {
        if (type != null) return;
        type = new CustomPacketPayload.Type<>(ResourceLocation.fromNamespaceAndPath(modid, "amfx"));
        modBus.addListener(FxNet::onRegister);
    }

    private static void onRegister(RegisterPayloadHandlersEvent e) {
        e.registrar("1").optional().playToClient(type, CODEC, (m, ctx) -> ctx.enqueueWork(() -> {
            if (FMLEnvironment.dist.isClient()) FxNetClient.apply(m);
        }));
    }

    static void sendAt(ServerLevel level, String key, double x, double y, double z, float yaw) {
        if (type == null) return;
        PacketDistributor.sendToPlayersNear(level, null, x, y, z, 160, new Msg(0, key, x, y, z, yaw, -1));
    }

    static void sendFollow(Entity e, String key) {
        if (type == null) return;
        PacketDistributor.sendToPlayersTrackingEntityAndSelf(e, new Msg(1, key, e.getX(), e.getY(), e.getZ(), e.getYRot(), e.getId()));
    }

    static void sendStop(Entity e) {
        if (type == null) return;
        PacketDistributor.sendToPlayersTrackingEntityAndSelf(e, new Msg(2, "", 0, 0, 0, 0, e.getId()));
    }

    record Msg(int kind, String key, double x, double y, double z, float yaw, int entity) implements CustomPacketPayload {
        @Override
        public Type<? extends CustomPacketPayload> type() { return type; }

        void write(FriendlyByteBuf b) {
            b.writeByte(kind);
            b.writeUtf(key, 64);
            b.writeDouble(x); b.writeDouble(y); b.writeDouble(z);
            b.writeFloat(yaw);
            b.writeInt(entity);
        }

        static Msg read(FriendlyByteBuf b) {
            return new Msg(b.readByte(), b.readUtf(64), b.readDouble(), b.readDouble(), b.readDouble(), b.readFloat(), b.readInt());
        }
    }
}
