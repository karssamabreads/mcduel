package com.mcduel.amfx;

import com.google.gson.Gson;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import static java.lang.Math.*;

/**
 * AutoMods 特效文件（.vfx.json）里编译好的特效。纯 Java，和游戏版本无关。
 * 只读文件里的数字和固定指令，不执行任何脚本。
 */
public final class FxScene {
    public static final class Binding {
        public String event, at, filter, fixture;
        public boolean loop, hold, axis;
        public double offset, reach, range, scale;
    }

    public static final class Group {
        public String id, kind;
        public int count, salt, mode, step;
        public boolean ground, moving;
        public double[] code;
        public int[] out, colors;

        public boolean particle() { return kind.equals("point") || kind.equals("halo"); }

        void validate() {
            if (!Set.of("point", "halo", "quad", "ink", "field").contains(kind) || count < 1 || count > 2048
                    || colors == null || colors.length != 2 || out == null || code == null
                    || out.length != (kind.equals("quad") ? 25 : 13) || code.length % 4 != 0 || code.length > 3128
                    || mode < 0 || mode > (kind.equals("field") ? 16 : 63)) bad();
            for (int k = 0; k < code.length; k += 4) {
                if (!reg(code[k], 23)) bad();
                if (code[k] != 0) {
                    for (int j = 1; j < 4; j++) if (!reg(code[k + j], 18 + k / 4)) bad();
                } else if (!Double.isFinite(code[k + 1]) || abs(code[k + 1]) > 1e6) bad();
            }
            for (int ix : out) if (!reg(ix, 18 + code.length / 4)) bad();
        }

        static boolean reg(double x, int end) { return x >= 0 && x < end && x == floor(x); }
    }

    public Binding binding;
    public String id, title, anchor, target, format;
    public int seed;
    public double duration;
    public String[] tech;
    public Group[] layers;
    /** 贴图格（ink）用的图，PNG 原始字节；没有就是 null。 */
    public transient byte[] tiles;

    public boolean mobile() { return anchor.equals("body") || anchor.equals("north"); }

    void validate() {
        if (!"prism-field-1".equals(format) || !(duration >= .4 && duration <= 24) || layers == null
                || layers.length < 1 || layers.length > 40
                || !Set.of("body", "north", "land", "stage", "rear").contains(anchor)) bad();
        if (binding == null || !(binding.range >= 1 && binding.range <= 512) || !(binding.reach >= 1 && binding.reach <= 16)
                || !Double.isFinite(binding.offset) || abs(binding.offset) > 4 || binding.loop && binding.hold
                || !Set.of("any", "soil", "open_sky").contains(String.valueOf(binding.filter))
                || !Set.of("surface", "source_block", "hand", "span", "target", "standing_block", "fixed", "mirror").contains(String.valueOf(binding.at))) bad();
        HashSet<String> names = new HashSet<>();
        int total = 0;
        for (Group g : layers) {
            if (g == null || !names.add(g.id)) bad();
            g.validate();
            total += g.count;
        }
        if (total > 5000) bad();
    }

    static void bad() { throw new IllegalArgumentException("这不是可用的 AutoMods 特效文件"); }

    private static final class Texture { String name, png; }
    private static final class Deps { Texture[] textures; }
    private static final class Envelope {
        String format, key;
        FxScene compiled;
        Deps dependencies;
    }

    /** 读一份 .vfx.json（工作室导出的「特效文件」）。 */
    public static FxScene parse(byte[] raw) {
        if (raw.length > 4_000_000) bad();
        Envelope e = new Gson().fromJson(new String(raw, StandardCharsets.UTF_8), Envelope.class);
        if (e == null || !"automods-field-asset-1".equals(e.format) || e.compiled == null) bad();
        FxScene s = e.compiled;
        s.validate();
        if (s.id == null) s.id = String.valueOf(e.key);
        s.id = s.id.toLowerCase(Locale.ROOT);
        if (e.dependencies != null && e.dependencies.textures != null) {
            for (Texture t : e.dependencies.textures) {
                if (t != null && t.png != null) { s.tiles = java.util.Base64.getDecoder().decode(t.png); break; }
            }
        }
        return s;
    }

    /** 逐个图元求值的小计算器：输入时间、编号、随机数和 8 路输入，输出位置/颜色/大小等。 */
    public static final class Machine {
        public final double[] w = new double[800];
        public final double[] a = new double[25];

        static double random(int z) {
            z = (z ^ (z >>> 16)) * 0x7feb352d;
            z = (z ^ (z >>> 15)) * 0x846ca68b;
            return Integer.toUnsignedLong(z ^ (z >>> 16)) / 4294967296.;
        }

        public static double sat(double x) { return min(1, max(0, x)); }

        public void run(Group layer, double t, double duration, int i, double[] signals) {
            System.arraycopy(signals, 0, w, 10, 8);
            double[] ops = layer.code;
            w[0] = t; w[1] = i; w[2] = layer.count; w[3] = (i + .5) / w[2];
            int key = layer.salt + i * 4;
            w[4] = random(key); w[5] = random(key + 1); w[6] = random(key + 2); w[7] = random(key + 3);
            w[8] = t / duration; w[9] = duration;
            for (int p = 0, j = 18; p < ops.length; p += 4, j++) {
                int op = (int) ops[p];
                if (op == 0) { w[j] = ops[p + 1]; continue; }
                double x = w[(int) ops[p + 1]], y = w[(int) ops[p + 2]], z = w[(int) ops[p + 3]];
                double v;
                switch (op) {
                    case 1: v = x + y; break;
                    case 2: v = x - y; break;
                    case 3: v = x * y; break;
                    case 4: v = abs(y) < 1e-8 ? 0 : x / y; break;
                    case 5: v = -x; break;
                    case 6: v = sin(x); break;
                    case 7: v = cos(x); break;
                    case 8: v = abs(x); break;
                    case 9: v = sqrt(max(0, x)); break;
                    case 10: v = floor(x); break;
                    case 11: v = x - floor(x); break;
                    case 12: v = min(x, y); break;
                    case 13: v = max(x, y); break;
                    case 14: v = sat(x); break;
                    case 15: { double s = abs(y - x) < 1e-8 ? (z >= y ? 1. : 0.) : sat((z - x) / (y - x)); v = s * s * (3 - 2 * s); break; }
                    case 16: v = x + (y - x) * z; break;
                    case 17: v = atan2(x, y); break;
                    case 18: v = exp(min(12, max(-60, x))); break;
                    case 19: v = pow(max(0, x), min(32, max(0, y))); break;
                    case 20: v = x < y ? 1 : 0; break;
                    case 21: v = x > 0 ? y : z; break;
                    case 22: v = signum(x); break;
                    default: throw new IllegalArgumentException("instruction");
                }
                w[j] = max(-1e6, min(1.e6, v));
            }
            for (int j = 0; j < layer.out.length; j++) a[j] = w[layer.out[j]];
        }

        public int color(Group g) {
            double m = sat(a[4]);
            int p = g.colors[0], q = g.colors[1];
            int argb = (int) round(sat(a[3]) * 255) << 24;
            for (int b = 0; b <= 16; b += 8) argb |= (int) round((p >> b & 255) * (1 - m) + (q >> b & 255) * m) << b;
            return argb;
        }
    }
}
