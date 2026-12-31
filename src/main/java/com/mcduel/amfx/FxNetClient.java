package com.mcduel.amfx;

import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.Entity;

/** 收到服务端的特效消息后在客户端放出来（单独一个类，服务端不会加载它）。 */
final class FxNetClient {
    private FxNetClient() {}

    static void apply(FxNet.Msg m) {
        Minecraft c = Minecraft.getInstance();
        if (c.level == null) return;
        if (m.kind() == 2) {
            AmFxClient.stopFollowing(m.entity());
            return;
        }
        Entity follow = m.kind() == 1 ? c.level.getEntity(m.entity()) : null;
        if (m.kind() == 1 && follow != null) {
            AmFxClient.play(m.key(), follow.getX(), follow.getY(), follow.getZ(), follow.getYRot(), follow);
        } else {
            AmFxClient.play(m.key(), m.x(), m.y(), m.z(), m.yaw(), null);
        }
    }
}
