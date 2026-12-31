package com.mcduel.amfx;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModLoadingContext;
import net.neoforged.fml.loading.FMLEnvironment;

/**
 * AutoMods 特效播放器（NeoForge 1.21.1）。
 *
 * <pre>
 * // 1) 主类（@Mod）构造函数里调一次：
 * AmFx.init(MODID);                 // 或 AmFx.init(MODID, modEventBus);
 *
 * // 2) 想放特效的地方（服务端、客户端都能调；服务端会自动发给附近玩家）：
 * AmFx.play(level, "特效名", x, y, z, yawDegrees);   // 放在某个位置，朝向 yaw（度，同实体 getYRot）
 * AmFx.play(entity, "特效名");                        // 跟着实体走、朝向跟着实体
 * AmFx.stop(entity);                                  // 停掉跟着这个实体的特效
 * </pre>
 *
 * 特效文件放在 src/main/resources/assets/&lt;modid&gt;/amfx/&lt;特效名&gt;.vfx.json。
 * 只负责画面（客户端表现），不造成伤害、不改方块。
 */
public final class AmFx {
    static String modid = "minecraft";
    private static boolean ready;

    private AmFx() {}

    /** 在主类（@Mod）构造函数里调用一次。 */
    public static void init(String modId) {
        init(modId, ModLoadingContext.get().getActiveContainer().getEventBus());
    }

    /** 同上，直接传主类构造函数拿到的 modEventBus。 */
    public static void init(String modId, IEventBus modBus) {
        if (ready) return;
        ready = true;
        modid = modId;
        FxNet.register(modId, modBus);
        if (FMLEnvironment.dist.isClient()) AmFxClient.init(modId, modBus);
    }

    /** 在 (x, y, z) 播放，y 一般取脚下方块顶面（实体的 getY()）。yawDegrees 同实体朝向（0 = 朝南 +Z）。 */
    public static void play(Level level, String key, double x, double y, double z, float yawDegrees) {
        if (level == null || key == null) return;
        if (level.isClientSide()) {
            AmFxClient.play(key, x, y, z, yawDegrees, null);
        } else if (level instanceof ServerLevel server) {
            FxNet.sendAt(server, key, x, y, z, yawDegrees);
        }
    }

    /** 跟着实体播放：原点在实体脚下，朝向跟实体一起转。 */
    public static void play(Entity entity, String key) {
        if (entity == null || key == null) return;
        if (entity.level().isClientSide()) {
            AmFxClient.play(key, entity.getX(), entity.getY(), entity.getZ(), entity.getYRot(), entity);
        } else {
            FxNet.sendFollow(entity, key);
        }
    }

    /** 停掉跟着这个实体的所有特效。 */
    public static void stop(Entity entity) {
        if (entity == null) return;
        if (entity.level().isClientSide()) {
            AmFxClient.stopFollowing(entity);
        } else {
            FxNet.sendStop(entity);
        }
    }
}
