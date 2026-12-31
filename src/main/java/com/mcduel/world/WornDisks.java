package com.mcduel.world;

import com.mcduel.item.DiskMotion;
import com.mcduel.item.DuelDiskItem;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import java.util.IdentityHashMap;
import java.util.Map;

/** Server thread only. Opening belongs to this player wearing this exact stack. */
final class WornDisks {
    private record Wear(ItemStack disk, DiskMotion motion) {}
    private static final Map<ServerPlayer,Wear> active = new IdentityHashMap<>();

    static DiskMotion motion(ServerPlayer p) {
        Wear w = active.get(p);
        if (w == null || w.disk.isEmpty() || w.disk != DuelDiskItem.equipped(p)) return DiskMotion.FOLDED;
        return w.motion;
    }
    static boolean ready(ServerPlayer p) {
        return motion(p).ready(p.level().getGameTime());
    }
    static void aim(ServerPlayer p, boolean open) {
        ItemStack stack = DuelDiskItem.equipped(p);
        if (stack.isEmpty()) return;
        var current = motion(p);
        if (current == DiskMotion.FOLDED && DuelDiskItem.liftOnly(stack)) current = new DiskMotion(false, 0, true);
        var next = current.aim(open, p.level().getGameTime());
        Wear old = active.put(p, new Wear(stack, next));
        if (old != null && old.disk != stack) clear(old);
        DuelDiskItem.show(stack, next);
    }
    private static void clear(Wear w) {
        if (w != null && w.disk.getItem() instanceof DuelDiskItem) DuelDiskItem.show(w.disk, DiskMotion.FOLDED);
    }
    static void forget(ServerPlayer p) { clear(active.remove(p)); }
    static void reset() { active.values().forEach(WornDisks::clear); active.clear(); }
    static void tick(ServerPlayer p) {
        Wear w = active.get(p);
        var stack = DuelDiskItem.equipped(p);
        if (w != null && (w.disk != stack || stack.isEmpty() || !p.isAlive() || p.isSpectator())) {
            forget(p);
            w = null;
        }
        if (w == null) {
            // An inventory copy, dropped disk, or saved stack never grants a new wearer readiness.
            if (!stack.isEmpty() && !DuelDiskItem.visual(stack).equals(DiskMotion.FOLDED))
                DuelDiskItem.show(stack, DiskMotion.FOLDED);
            return;
        }
        long now = p.level().getGameTime();
        if (w.motion.opening()) {
            if (w.motion.end() == now) p.displayClientMessage(Component.literal(w.motion.liftOnly()?"已抬手，可以邀战":"决斗盘已展开"), true);
        } else if (now >= w.motion.end()) {
            forget(p);
            p.displayClientMessage(Component.literal(w.motion.liftOnly()?"已放下手臂":"决斗盘已收起"), true);
        }
    }
}
