package com.mcduel.amfx;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.shapes.VoxelShape;
import static java.lang.Math.*;

/** 一次播放：原点、朝向、时钟和 8 路输入。只在客户端用。 */
final class FxPlayback {
    record Follow(double x, double y, double z, double yaw, boolean moving) {}

    /** 跟随类特效（anchor=body/north）记录施放者相对原点的走位。 */
    static final class Track {
        final Follow[] samples = new Follow[128];
        int size;

        boolean add(double x, double y, double z, double yaw) {
            boolean moving = false;
            if (size > 0) {
                Follow b = samples[(size - 1) & 127];
                double dist = hypot(x - b.x(), z - b.z());
                if (dist > 4. || abs(y - b.y()) > 4.) return false;
                moving = dist > .015;
                yaw = b.yaw() + atan2(sin(yaw - b.yaw()), cos(yaw - b.yaw()));
            }
            samples[size++ & 127] = new Follow(x, y, z, yaw, moving);
            return true;
        }

        Follow at(double time) {
            if (time < -.0001 || size == 0) return null;
            double f = min(size - 1, max(0., time * 20.));
            int k = (int) floor(f);
            if (k < size - 128) return null;
            Follow a = samples[k & 127];
            if (k == size - 1) return a;
            Follow b = samples[(k + 1) & 127];
            f -= k;
            return new Follow(a.x() + f * (b.x() - a.x()), a.y() + f * (b.y() - a.y()), a.z() + f * (b.z() - a.z()),
                    a.yaw() + f * (b.yaw() - a.yaw()), b.moving());
        }
    }

    final int handle;
    final FxScene scene;
    final Entity follow;
    final int tier;
    final double speed;
    double ox, oy, oz, yaw, co, si;
    int tick;
    boolean stopped;
    double[] signals = {.58, 7, 0, 22, 1, 1, 0, 0};
    Track track;
    private final double baseYaw;

    // resolve() 的结果
    final FxScene.Machine m = new FxScene.Machine();
    final double[] a = m.a;
    double x, y, z, size, turn;
    int color;

    FxPlayback(int handle, FxScene scene, double x, double y, double z, double yawRad, Entity follow, int tier) {
        this.handle = handle;
        this.scene = scene;
        this.follow = follow;
        this.tier = max(1, min(3, tier));
        this.speed = .74;
        this.baseYaw = scene.binding.axis ? 0 : yawRad;
        place(x, y + scene.binding.offset, z, baseYaw);
        if (scene.mobile()) track = new Track();
    }

    void place(double x, double y, double z, double yawRad) {
        ox = x; oy = y; oz = z; yaw = yawRad; co = cos(yaw); si = sin(yaw);
    }

    /** 跟随实体时，每帧把原点挪到实体（插值后的）位置。跟随类特效（body/north）原点不动，靠走位记录跟随。 */
    void sync(float partial) {
        if (follow == null || scene.mobile()) return;
        double yawNow = scene.binding.axis ? 0 : toRadians(follow.getViewYRot(partial));
        place(Mth.lerp(partial, follow.xo, follow.getX()), Mth.lerp(partial, follow.yo, follow.getY()) + scene.binding.offset,
                Mth.lerp(partial, follow.zo, follow.getZ()), yawNow);
    }

    double seconds() { return tick * .05; }

    double clock(float partial) {
        double v = max(0, tick - 1 + FxScene.Machine.sat(partial)) / 20.;
        if (scene.binding.loop) return v % scene.duration;
        return scene.binding.hold ? min(scene.duration - .0001, v) : v;
    }

    /** 每个客户端 tick 调一次。返回 false 表示播完了。 */
    boolean advance(Minecraft c) {
        if (stopped) return false;
        if (follow != null && (follow.isRemoved() || follow.level() != c.level)) { stopped = true; return false; }
        tick++;
        if (!scene.binding.loop && !scene.binding.hold && tick > ceil(scene.duration * 20)) { stopped = true; return false; }
        inputs(c);
        return !stopped;
    }

    void inputs(Minecraft c) {
        var p = c.player;
        if (p == null) return;
        Entity mover = follow != null ? follow : p;
        if (track != null) {
            double u = ox - mover.getX(), v = mover.getZ() - oz;
            if (!track.add(u * cos(yaw) - v * sin(yaw), mover.getY() - oy, u * sin(yaw) + v * cos(yaw), toRadians(mover.getYRot()) - yaw)) {
                stopped = true;
                return;
            }
        }
        double near = max(0, min(1, (36 - hypot(p.getX() - ox, p.getZ() - oz)) / 14));
        double hand = p.getMainArm() == HumanoidArm.RIGHT ? 1 : -1;
        signals = new double[]{speed, scene.binding.reach, 0, 28, near, hand, toRadians(p.getYRot()) - yaw, seconds()};
    }

    double worldX(double x, double z) { return ox - x * co - z * si; }
    double worldZ(double x, double z) { return oz - x * si + z * co; }

    /** 求第 i 个图元在 t 秒时的状态。看不见返回 false。 */
    boolean resolve(ClientLevel level, FxScene.Group g, int i, double t) {
        if (stopped || t < 0 || t >= scene.duration) return false;
        m.run(g, t, scene.duration, i, signals);
        x = a[0]; y = a[1]; z = a[2]; size = min(8., abs(a[5])); turn = a[9];
        if (a[3] < .004 || abs(x) > 18 || abs(y) > 512 || abs(z) > 18) return false;
        double up = 0;
        if (scene.mobile()) {
            Follow p = track == null ? null : track.at(t - max(0., min(4., a[11])));
            if (p == null || g.moving && !p.moving()) return false;
            double angle = scene.anchor.equals("north") ? 0 : p.yaw(), c = cos(angle), s = sin(angle), px = x * c + z * s;
            z = p.z() + z * c - x * s;
            x = p.x() + px;
            up = p.y();
            turn -= angle;
        }
        if (g.ground) {
            double floorY = floorOffset(level, x, z, up);
            if (!Double.isFinite(floorY)) return false;
            y += floorY;
        } else y += up;
        color = m.color(g);
        return (color >>> 24) > 0;
    }

    /** 贴地图层：找脚下真实方块的顶面。 */
    private double floorOffset(ClientLevel level, double x, double z, double y) {
        double X = worldX(x, z), Z = worldZ(x, z), feet = oy + y;
        int ix = (int) floor(X), iz = (int) floor(Z);
        if (level.getChunkSource().getChunkNow(ix >> 4, iz >> 4) == null) return Double.NaN;
        boolean project = scene.anchor.equals("land") || !scene.binding.filter.equals("any");
        double stop = feet + (project ? 2.08 : .62), limit = feet - (project ? 5.0 : 1.28);
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int k = (int) floor(stop); k >= (int) floor(limit); k--) {
            pos.set(ix, k, iz);
            VoxelShape shape = level.getBlockState(pos).getCollisionShape(level, pos);
            if (shape.isEmpty()) continue;
            double surface = k + shape.max(Direction.Axis.Y, Z - iz, X - ix);
            if (!Double.isFinite(surface)) continue;
            if (surface > stop) {
                if (k + shape.min(Direction.Axis.Y, Z - iz, X - ix) >= stop) continue;
                return Double.NaN;
            }
            if ("open_sky".equals(scene.binding.filter)) {
                if (surface > feet + 1.05 || surface < feet - 1.8) return Double.NaN;
                int roof = level.getHeight(Heightmap.Types.MOTION_BLOCKING, ix, iz);
                var block = level.getBlockState(pos);
                if (roof > k + 1 || !block.getFluidState().isEmpty() || block.is(BlockTags.LEAVES)) return Double.NaN;
            }
            if ("soil".equals(scene.binding.filter)) {
                BlockPos root = pos.immutable();
                var soil = level.getBlockState(root);
                var above = level.getBlockState(root.above());
                boolean bed = soil.is(BlockTags.DIRT) || soil.is(Blocks.GRASS_BLOCK) || soil.is(Blocks.PODZOL) || soil.is(Blocks.MYCELIUM);
                if (!bed || !soil.getFluidState().isEmpty() || !above.getFluidState().isEmpty()
                        || !above.getCollisionShape(level, root.above()).isEmpty()) return Double.NaN;
            }
            return surface + 1e-7 >= limit ? surface - oy : Double.NaN;
        }
        return Double.NaN;
    }
}
