package com.mcduel.amfx;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.logging.LogUtils;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.client.renderer.texture.MissingTextureAtlasSprite;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterShadersEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.common.NeoForge;
import org.joml.Matrix4f;
import org.joml.Matrix4fStack;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.slf4j.Logger;
import static java.lang.Math.*;

/** 客户端：读特效文件、计时、画出来。别直接用，走 {@link AmFx}。 */
public final class AmFxClient {
    private static final Logger LOG = LogUtils.getLogger();
    /** 同时播放的上限，超出时最早的那个先停（不报错）。 */
    private static final int SOFT_CAP = 64;
    private static final double HAZE_GAIN = .689;

    private static String modid = "minecraft";
    private static final Map<String, FxScene> SCENES = new HashMap<>();
    private static final Set<String> FAILED = new HashSet<>();
    private static final Map<String, ResourceLocation> TILES = new HashMap<>();
    private static final List<FxPlayback> ACTIVE = new ArrayList<>();
    private static int nextHandle = 1;
    private static ShaderInstance fieldShader;
    private static boolean fieldWarned;
    private static int drawn;

    private AmFxClient() {}

    static void init(String id, IEventBus modBus) {
        modid = id;
        modBus.addListener(AmFxClient::onShaders);
        NeoForge.EVENT_BUS.addListener(AmFxClient::onTick);
        NeoForge.EVENT_BUS.addListener(AmFxClient::onRender);
        NeoForge.EVENT_BUS.addListener(AmFxClient::onLogout);
    }

    private static void onShaders(RegisterShadersEvent e) {
        try {
            e.registerShader(new ShaderInstance(e.getResourceProvider(), ResourceLocation.fromNamespaceAndPath(modid, "amfx_field"),
                    DefaultVertexFormat.POSITION_TEX_COLOR), s -> fieldShader = s);
        } catch (Exception ex) {
            LOG.warn("[amfx] 光场着色器没加载上，光场图层会跳过：{}", ex.toString());
        }
    }

    static String normalize(String key) {
        if (key == null) return null;
        String k = key.trim().toLowerCase(Locale.ROOT);
        int slash = k.lastIndexOf('/');
        if (slash >= 0) k = k.substring(slash + 1);
        if (k.endsWith(".vfx.json")) k = k.substring(0, k.length() - 9);
        return k.matches("[a-z0-9_.-]{1,64}") ? k : null;
    }

    /** 读特效（有缓存）。文件在 assets/&lt;modid&gt;/amfx/&lt;名字&gt;.vfx.json。读不到返回 null 并在日志里说一次。 */
    public static FxScene scene(String key) {
        String k = normalize(key);
        if (k == null) {
            LOG.error("[amfx] 特效名不合法：{}（只能用小写字母、数字、下划线）", key);
            return null;
        }
        FxScene s = SCENES.get(k);
        if (s != null || FAILED.contains(k)) return s;
        try {
            var res = Minecraft.getInstance().getResourceManager().getResource(ResourceLocation.fromNamespaceAndPath(modid, "amfx/" + k + ".vfx.json"));
            if (res.isEmpty()) throw new IllegalStateException("找不到 assets/" + modid + "/amfx/" + k + ".vfx.json");
            try (InputStream in = res.get().open()) {
                s = FxScene.parse(in.readAllBytes());
            }
            SCENES.put(k, s);
        } catch (Exception ex) {
            FAILED.add(k);
            LOG.error("[amfx] 特效 {} 读取失败：{}", k, ex.toString());
        }
        return s;
    }

    /** 播放一次。返回编号（0 = 没播成）。必须在客户端主线程调；别的线程会自动转过去（那时返回 -1）。 */
    public static int play(String key, double x, double y, double z, float yawDegrees, Entity follow) {
        Minecraft c = Minecraft.getInstance();
        if (!c.isSameThread()) {
            c.execute(() -> play(key, x, y, z, yawDegrees, follow));
            return -1;
        }
        if (c.level == null) return 0;
        FxScene s = scene(key);
        if (s == null) return 0;
        int tier = switch (c.options.particles().get()) {
            case ALL -> 1;
            case DECREASED -> 2;
            default -> 3;
        };
        FxPlayback p = new FxPlayback(nextHandle++, s, x, y, z, toRadians(yawDegrees), follow, tier);
        p.inputs(c);
        ACTIVE.add(p);
        while (ACTIVE.size() > SOFT_CAP) ACTIVE.remove(0).stopped = true;
        return p.handle;
    }

    public static void stop(int handle) {
        for (FxPlayback p : ACTIVE) if (p.handle == handle) p.stopped = true;
    }

    public static void stopFollowing(Entity entity) {
        for (FxPlayback p : ACTIVE) if (p.follow == entity) p.stopped = true;
    }

    public static void stopFollowing(int entityId) {
        for (FxPlayback p : ACTIVE) if (p.follow != null && p.follow.getId() == entityId) p.stopped = true;
    }

    public static void stopAll() {
        for (FxPlayback p : ACTIVE) p.stopped = true;
        ACTIVE.clear();
    }

    public static boolean running(int handle) {
        for (FxPlayback p : ACTIVE) if (p.handle == handle && !p.stopped) return true;
        return false;
    }

    /** 特效时长（秒），读不到返回 0。 */
    public static double duration(String key) {
        FxScene s = scene(key);
        return s == null ? 0 : s.duration;
    }

    /** 上一帧画了多少个面片（调试用）。 */
    public static int drawnLastFrame() { return drawn; }

    /** 正在播放的数量（调试用）。 */
    public static int activeCount() { return ACTIVE.size(); }

    private static void onLogout(ClientPlayerNetworkEvent.LoggingOut e) {
        stopAll();
    }

    private static void onTick(ClientTickEvent.Post e) {
        if (ACTIVE.isEmpty()) return;
        Minecraft c = Minecraft.getInstance();
        if (c.level == null) { ACTIVE.clear(); return; }
        if (c.isPaused()) return;
        ACTIVE.removeIf(p -> !p.advance(c));
    }

    // ---------------------------------------------------------------- 画

    private static final Frame FRAME = new Frame();

    private static void onRender(RenderLevelStageEvent e) {
        if (e.getStage() != RenderLevelStageEvent.Stage.AFTER_PARTICLES || ACTIVE.isEmpty()) return;
        Minecraft c = Minecraft.getInstance();
        if (c.level == null) return;
        Frame f = FRAME;
        f.reset();
        Camera cam = e.getCamera();
        f.prepare(c, cam);
        float partial = e.getPartialTick().getGameTimeDeltaPartialTick(false);
        for (FxPlayback p : ACTIVE) {
            try {
                collect(c.level, p, partial, f);
            } catch (RuntimeException ex) {
                p.stopped = true;
                LOG.error("[amfx] 特效 {} 播放出错，已停止：{}", p.scene.id, ex.toString());
            }
        }
        drawn = f.count();
        // 1.21 起相机旋转放在 RenderSystem 的模型视图矩阵里：合成后在 CPU 上算顶点，画的时候把模型视图临时设成单位矩阵。
        Matrix4f pose = new Matrix4f(RenderSystem.getModelViewMatrix()).mul(e.getPoseStack().last().pose());
        Matrix4fStack mv = RenderSystem.getModelViewStack();
        mv.pushMatrix();
        mv.identity();
        RenderSystem.applyModelViewMatrix();
        try {
            f.draw(pose);
        } finally {
            mv.popMatrix();
            RenderSystem.applyModelViewMatrix();
        }
    }

    private static ResourceLocation tiles(FxScene s) {
        if (s.tiles == null) return null;
        ResourceLocation id = TILES.get(s.id);
        if (id != null) return id;
        try {
            NativeImage img = NativeImage.read(new ByteArrayInputStream(s.tiles));
            id = ResourceLocation.fromNamespaceAndPath(modid, "amfx_tiles/" + s.id.replaceAll("[^a-z0-9_]", "_"));
            Minecraft.getInstance().getTextureManager().register(id, new DynamicTexture(img));
        } catch (Exception ex) {
            LOG.warn("[amfx] 特效 {} 的贴图格读不出来：{}", s.id, ex.toString());
            s.tiles = null;
            return null;
        }
        TILES.put(s.id, id);
        return id;
    }

    private static void collect(ClientLevel level, FxPlayback p, float partial, Frame f) {
        p.sync(partial);
        if (p.stopped) return;
        double t = p.clock(partial);
        FxScene s = p.scene;
        if (t < 0 || t >= s.duration) return;
        double ex = f.eye.x, ey = f.eye.y, ez = f.eye.z;
        if (max(abs(ex - p.ox), max(abs(ey - p.oy), abs(ez - p.oz))) > s.binding.range) return;
        double bx = p.ox - ex, by = p.oy - ey, bz = p.oz - ez;
        double[] a = p.a;
        for (FxScene.Group g : s.layers) {
            if (g.particle()) {
                boolean fog = g.kind.equals("halo");
                for (int i = 0; i < g.count; i += p.tier) {
                    if (!p.resolve(level, g, i, t) || p.size <= .0001) continue;
                    double rx = p.worldX(p.x, p.z) - ex, ry = p.oy + p.y - ey, rz = p.worldZ(p.x, p.z) - ez;
                    double dist = sqrt(rx * rx + ry * ry + rz * rz);
                    int col = p.color;
                    float alpha = (col >>> 24) / 255f * (float) FxScene.Machine.sat((dist - .21) / .72) * (fog ? .87f : 1f);
                    if (alpha <= .00391f) continue;
                    float half = (float) (min(.85, p.size) * (fog ? HAZE_GAIN : f.spotGain));
                    f.sprite(rx, ry, rz, half, col, alpha, fog);
                }
                continue;
            }
            boolean quad = g.kind.equals("quad"), ink = g.kind.equals("ink");
            if (g.kind.equals("field") && fieldShader == null) {
                if (!fieldWarned) { fieldWarned = true; LOG.warn("[amfx] 没有光场着色器，光场图层跳过"); }
                continue;
            }
            ResourceLocation tex = ink ? tiles(s) : null;
            if (ink && tex == null) continue;
            for (int i = 0; i < g.count; i++) {
                if (!p.resolve(level, g, i, t)) continue;
                float[] v = f.corners;
                if (quad) {
                    boolean ok = true;
                    for (int j = 0; j < 12; j += 3) {
                        if (abs(a[13 + j]) > 16 || abs(a[14 + j]) > 16 || abs(a[15 + j]) > 16) { ok = false; break; }
                        local(p, -(p.x + a[13 + j]), p.y + a[14 + j], p.z + a[15 + j], bx, by, bz, v, j);
                    }
                    if (!ok) continue;
                    if ((p.color >>> 24) == 255) f.solid(v, p.color); else f.mesh(v, p.color);
                } else {
                    double size = p.size, turn = p.turn;
                    double cr = cos(a[7]), sr = sin(a[7]), ct = cos(a[8]), st = sin(a[8]), cy = cos(turn), sy = sin(turn);
                    double height = min(512, size * min(1500, abs(a[6])));
                    for (int j = 0; j < 4; j++) {
                        double l = j == 0 || j == 3 ? -size : size, h = j < 2 ? -height : height, dx = l * cr - h * sr, dy = l * sr + h * cr;
                        local(p, -(p.x + cy * dx - sy * dy * st), p.y + ct * dy, p.z + sy * dx + cy * dy * st, bx, by, bz, v, 3 * j);
                    }
                    if (ink) f.ink(tex, v, p.color, min(63, max(0, g.mode + (int) floor(a[12]))));
                    else f.field(v, p.color, g.mode, (float) min(128, max(-128, a[10])));
                }
            }
        }
    }

    /** 特效本地坐标（已按 26.4 约定取反 x）→ 相对相机的世界坐标。 */
    private static void local(FxPlayback p, double px, double py, double pz, double bx, double by, double bz, float[] out, int at) {
        out[at] = (float) (bx + p.co * px - p.si * pz);
        out[at + 1] = (float) (by + py);
        out[at + 2] = (float) (bz + p.si * px + p.co * pz);
    }

    /** 一帧里要画的东西，按种类攒起来，最后一次性画。坐标存 float，颜色单独存 int。 */
    private static final class Frame {
        Vec3 eye = Vec3.ZERO;
        final Vector3f look = new Vector3f();
        Quaternionf rot = new Quaternionf();
        TextureAtlasSprite spark, glow;
        double spotGain = 1.14;
        final float[] corners = new float[12];

        /** 一种四边形列表：每个 12 个坐标 + 1 个颜色 + 1 个整数附加值 + 1 个小数附加值。 */
        static final class Quads {
            float[] xyz = new float[1200];
            int[] argb = new int[100], extra = new int[100];
            float[] phase = new float[100];
            int n;

            void add(float[] v, int color, int ex, float ph) {
                if ((n + 1) * 12 > xyz.length) xyz = java.util.Arrays.copyOf(xyz, xyz.length * 2);
                if (n + 1 > argb.length) {
                    argb = java.util.Arrays.copyOf(argb, argb.length * 2);
                    extra = java.util.Arrays.copyOf(extra, extra.length * 2);
                    phase = java.util.Arrays.copyOf(phase, phase.length * 2);
                }
                System.arraycopy(v, 0, xyz, n * 12, 12);
                argb[n] = color; extra[n] = ex; phase[n] = ph;
                n++;
            }
        }

        final Quads solid = new Quads(), mesh = new Quads(), field = new Quads();
        final Map<ResourceLocation, Quads> ink = new LinkedHashMap<>();
        float[] spr = new float[800];
        int[] sprCol = new int[100];
        int sprN;
        Integer[] order = new Integer[0];

        void reset() {
            solid.n = mesh.n = field.n = sprN = 0;
            for (Quads q : ink.values()) q.n = 0;
        }

        void prepare(Minecraft c, Camera cam) {
            eye = cam.getPosition();
            look.set(cam.getLookVector());
            rot = cam.rotation();
            TextureAtlas atlas = (TextureAtlas) c.getTextureManager().getTexture(TextureAtlas.LOCATION_PARTICLES);
            spark = atlas.getSprite(ResourceLocation.withDefaultNamespace("generic_7"));
            spotGain = 1.14;
            if (missing(spark)) { spark = atlas.getSprite(ResourceLocation.withDefaultNamespace("spark_0")); spotGain = 2.72; }
            glow = atlas.getSprite(ResourceLocation.withDefaultNamespace("flash"));
        }

        static boolean missing(TextureAtlasSprite s) {
            return s == null || s.contents().name().equals(MissingTextureAtlasSprite.getLocation());
        }

        void solid(float[] v, int argb) { solid.add(v, argb, 0, 0); }
        void mesh(float[] v, int argb) { mesh.add(v, argb, 0, 0); }
        void field(float[] v, int argb, int mode, float phase) { field.add(v, argb, mode, phase); }
        void ink(ResourceLocation tex, float[] v, int argb, int index) { ink.computeIfAbsent(tex, k -> new Quads()).add(v, argb, index, 0); }

        void sprite(double rx, double ry, double rz, float half, int col, float alpha, boolean fog) {
            if ((sprN + 1) * 8 > spr.length) spr = java.util.Arrays.copyOf(spr, spr.length * 2);
            if (sprN + 1 > sprCol.length) sprCol = java.util.Arrays.copyOf(sprCol, sprCol.length * 2);
            int o = sprN * 8;
            spr[o] = (float) rx; spr[o + 1] = (float) ry; spr[o + 2] = (float) rz;
            spr[o + 3] = half;
            spr[o + 5] = fog ? 1 : 0;
            spr[o + 6] = (float) (rx * look.x() + ry * look.y() + rz * look.z());
            sprCol[sprN] = col & 0xFFFFFF | min(255, (int) (alpha * 255 + .5f)) << 24;
            sprN++;
        }

        int count() {
            int inks = 0;
            for (Quads q : ink.values()) inks += q.n;
            return solid.n + mesh.n + field.n + sprN + inks;
        }

        void draw(Matrix4f pose) {
            if (count() == 0) return;
            RenderSystem.enableDepthTest();
            RenderSystem.disableCull();
            RenderSystem.setShaderColor(1, 1, 1, 1);
            try {
                if (solid.n > 0) {
                    RenderSystem.disableBlend();
                    RenderSystem.depthMask(true);
                    colored(pose, solid);
                }
                RenderSystem.enableBlend();
                RenderSystem.defaultBlendFunc();
                RenderSystem.depthMask(false);
                if (mesh.n > 0) colored(pose, mesh);
                for (var en : ink.entrySet()) {
                    Quads d = en.getValue();
                    if (d.n == 0) continue;
                    RenderSystem.setShader(GameRenderer::getPositionTexColorShader);
                    RenderSystem.setShaderTexture(0, en.getKey());
                    BufferBuilder b = Tesselator.getInstance().begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_TEX_COLOR);
                    for (int q = 0; q < d.n; q++) {
                        int o = q * 12, c = d.argb[q], index = d.extra[q];
                        for (int k = 0; k < 4; k++) {
                            float u = (index % 8 + (k == 1 || k == 2 ? 255.5f / 256 : .5f / 256)) / 8;
                            float vv = (index / 8 + (k >= 2 ? .5f / 256 : 255.5f / 256)) / 8;
                            b.addVertex(pose, d.xyz[o + 3 * k], d.xyz[o + 3 * k + 1], d.xyz[o + 3 * k + 2])
                                    .setUv(u, vv).setColor(c >> 16 & 255, c >> 8 & 255, c & 255, c >>> 24);
                        }
                    }
                    upload(b);
                }
                if (field.n > 0 && fieldShader != null) {
                    ShaderInstance sh = fieldShader;
                    RenderSystem.setShader(() -> sh);
                    BufferBuilder b = Tesselator.getInstance().begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_TEX_COLOR);
                    for (int q = 0; q < field.n; q++) {
                        int o = q * 12, c = field.argb[q], mode = field.extra[q];
                        float phase = field.phase[q];
                        for (int k = 0; k < 4; k++) {
                            b.addVertex(pose, field.xyz[o + 3 * k], field.xyz[o + 3 * k + 1], field.xyz[o + 3 * k + 2]).setUv(mode * 4 + k, phase)
                                    .setColor(c >> 16 & 255, c >> 8 & 255, c & 255, c >>> 24);
                        }
                    }
                    upload(b);
                }
                if (sprN > 0 && !missing(spark) && !missing(glow)) sprites(pose);
            } finally {
                RenderSystem.depthMask(true);
                RenderSystem.disableBlend();
                RenderSystem.enableCull();
            }
        }

        private static void upload(BufferBuilder b) {
            MeshData mesh = b.build();
            if (mesh != null) BufferUploader.drawWithShader(mesh);
        }

        private static void colored(Matrix4f pose, Quads d) {
            RenderSystem.setShader(GameRenderer::getPositionColorShader);
            BufferBuilder b = Tesselator.getInstance().begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR);
            for (int q = 0; q < d.n; q++) {
                int o = q * 12, c = d.argb[q];
                for (int k = 0; k < 4; k++) {
                    b.addVertex(pose, d.xyz[o + 3 * k], d.xyz[o + 3 * k + 1], d.xyz[o + 3 * k + 2])
                            .setColor(c >> 16 & 255, c >> 8 & 255, c & 255, c >>> 24);
                }
            }
            upload(b);
        }

        private final Vector3f tmp = new Vector3f();
        private static final float[][] CORNER = {{-1, -1}, {-1, 1}, {1, 1}, {1, -1}};

        private void sprites(Matrix4f pose) {
            if (order.length < sprN) order = new Integer[max(sprN, order.length * 2)];
            for (int i = 0; i < sprN; i++) order[i] = i;
            final float[] d = spr;
            java.util.Arrays.sort(order, 0, sprN, (p, q) -> {
                int c = Float.compare(d[q * 8 + 6], d[p * 8 + 6]);
                return c != 0 ? c : Integer.compare(p, q);
            });
            RenderSystem.setShader(GameRenderer::getPositionTexColorShader);
            RenderSystem.setShaderTexture(0, TextureAtlas.LOCATION_PARTICLES);
            BufferBuilder b = Tesselator.getInstance().begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_TEX_COLOR);
            for (int n = 0; n < sprN; n++) {
                int i = order[n], o = i * 8;
                TextureAtlasSprite s = d[o + 5] > 0 ? glow : spark;
                float u0 = s.getU0(), u1 = s.getU1(), v0 = s.getV0(), v1 = s.getV1();
                int c = sprCol[i];
                int r = c >> 16 & 255, g = c >> 8 & 255, bl = c & 255, al = c >>> 24;
                for (int k = 0; k < 4; k++) {
                    tmp.set(CORNER[k][0], CORNER[k][1], 0).rotate(rot).mul(d[o + 3]).add(d[o], d[o + 1], d[o + 2]);
                    float u = k < 2 ? u1 : u0, v = k == 1 || k == 2 ? v0 : v1;
                    b.addVertex(pose, tmp.x(), tmp.y(), tmp.z()).setUv(u, v).setColor(r, g, bl, al);
                }
            }
            upload(b);
        }
    }
}
