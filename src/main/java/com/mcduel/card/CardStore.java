package com.mcduel.card;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.neoforged.fml.loading.FMLPaths;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * External card data loaded from the Minecraft instance config directory (task-27).
 *
 * <p>Card names and images are no longer bundled in the mod jar. They are imported by the
 * player as "card packs" under:
 *
 * <pre>
 *   &lt;instance&gt;/config/mcduel/cards/            (root)
 *     cards.json                              (optional root pack)
 *     images/&lt;id&gt;.jpg|png                      (root pack images)
 *     mcduel-cards/cards.json                 (main pack, nested folders all supported)
 *     mcduel-cards/images/&lt;id&gt;.jpg|png
 *     any/sub/folder/cards.json + images/...
 * </pre>
 *
 * <p>A pack file is either
 * {@code {"format":"mcduel-cardpack/1","cards":[{"id":89631139,"name":"青眼白龙"}]}}
 * or the simple map {@code {"89631139":"青眼白龙"}}. Packs are loaded in sorted path order
 * (the root {@code cards.json} first); a duplicate id from a later pack overrides the
 * earlier name. Unknown ids display as 未知卡片.
 *
 * <p>Images are searched per pack in load order under {@code <pack dir>/images/<id>.jpg},
 * {@code .png} or {@code .jpeg}. The old {@code -Dmcduel.carddir=<dir>} developer override
 * is kept as a *fallback* after the config packs (it no longer points at YGOPro2 by
 * default). {@code -Dmcduel.cardsdir=<dir>} can override the config pack root for tests.
 *
 * <p>No client-only classes are referenced here, so the server-side command handler can
 * call {@link #reload()} / {@link #infoLines()}; client caches are cleared by the caller.
 */
public final class CardStore {
    public static final String PACK_FORMAT = "mcduel-cardpack/1";
    public static final String PACK_FORMAT_V2 = "mcduel-cardpack/2";
    private static final Logger LOG = LoggerFactory.getLogger("mcduel/cards");

    /** One loaded pack directory. */
    public static final class Pack {
        public final Path file;
        public final Path dir;
        public final int cards;
        public final int images;
        /** task-32 (B): rule files bundled in the pack (validated by the sidecar). */
        public final boolean hasCdb;
        public final int scripts;

        Pack(Path file, Path dir, int cards, int images, boolean hasCdb, int scripts) {
            this.file = file;
            this.dir = dir;
            this.cards = cards;
            this.images = images;
            this.hasCdb = hasCdb;
            this.scripts = scripts;
        }

        /**
         * A rule-bearing pack has cdb/cards.cdb. Individual scripts/c&lt;id&gt;.lua may be
         * absent (vanilla/normal monsters are accepted by the sidecar), so scripts==0 is not
         * by itself "missing rules" — the cdb is the required pack rule file here. The sidecar
         * performs the authoritative per-card script/cdb check.
         */
        public boolean rulesComplete() {
            return hasCdb;
        }
    }

    /** Immutable snapshot of one scan. */
    public static final class Snapshot {
        public final Path root;
        public final Map<Integer, String> names;
        public final List<Pack> packs;
        public final int duplicates;
        public final String imageOverride;

        public final Map<Integer, Deck.Info> details;
        public final Map<Integer, Deck.Rule> rules;
        public final String deckError;
        public final CardRules settings;

        private Snapshot(Snapshot base,CardRules settings) {
            root=base.root; names=base.names; packs=base.packs; details=base.details;
            duplicates=base.duplicates; imageOverride=base.imageOverride;
            this.settings=settings;
            rules=Deck.rules(details,settings); deckError="";
        }

        Snapshot(Path root, Map<Integer, String> names, List<Pack> packs, int duplicates,
                 String imageOverride, Map<Integer, Deck.Info> details) {
            this.details = Map.copyOf(details);
            Map<Integer, Deck.Rule> table = Map.of();
            String error = "";
            CardRules loaded=CardRules.EMPTY;
            try {
                loaded=CardRules.read(root,Deck.groups(names,details));
                table = Deck.rules(details,loaded);
            } catch (IOException | RuntimeException ex) {
                String reason=ex.getMessage();
                if (reason==null || !(reason.startsWith(CardConfig.LIMITS_FILE+" ") || reason.startsWith(CardConfig.RARITIES_FILE+" ")))
                    reason="规则文件读写失败";
                error = "主机 "+reason+"，暂停组卡和开局";
                LOG.error(error, ex);
            }
            this.settings=loaded;
            this.rules = table;
            this.deckError = error;
            this.root = root;
            this.names = Collections.unmodifiableMap(new LinkedHashMap<>(names));
            this.packs = Collections.unmodifiableList(new ArrayList<>(packs));
            this.duplicates = duplicates;
            this.imageOverride = imageOverride;
        }
    }

    private static volatile Snapshot snapshot;

    private CardStore() {
    }

    static Path resolveRoot() {
        String override = System.getProperty("mcduel.cardsdir");
        if (override != null && !override.isBlank()) {
            return Paths.get(override.trim()).toAbsolutePath().normalize();
        }
        // Test/dev: keep the card packs under the same overridden config root that
        // SidecarRuntime uses for runtime/cards (production uses the instance config dir).
        String cfgDir = System.getProperty("mcduel.configDir");
        if (cfgDir != null && !cfgDir.isBlank()) {
            return Paths.get(cfgDir.trim()).resolve("mcduel").resolve("cards").toAbsolutePath().normalize();
        }
        try {
            return FMLPaths.CONFIGDIR.get().resolve("mcduel").resolve("cards").toAbsolutePath().normalize();
        } catch (Throwable t) {
            // Outside FML (e.g. a headless unit test) fall back to the conventional path.
            return Paths.get("config", "mcduel", "cards").toAbsolutePath().normalize();
        }
    }

    private static String imageOverride() {
        String override = System.getProperty("mcduel.carddir");
        return override == null ? "" : override.trim();
    }

    public static Snapshot snapshot() {
        Snapshot snap = snapshot;
        if (snap == null) {
            synchronized (CardStore.class) {
                snap = snapshot;
                if (snap == null) {
                    snap = scan();
                    snapshot = snap;
                }
            }
        }
        return snap;
    }

    /** Rescan the config packs now (clears the old name/image path snapshot). */
    public static synchronized Snapshot reload() {
        Snapshot fresh = scan();
        snapshot = fresh;
        return fresh;
    }

    public static synchronized String updateRules(boolean rarity,int[] changes) {
        Snapshot base=snapshot();
        if (!base.deckError.isEmpty()) return base.deckError;
        try {
            if (!base.settings.unchanged(base.root,rarity))
                return "磁盘上的规则已变化，请先用 /mcduel cards reload 刷新";
            var next=new Snapshot(base,base.settings.patch(rarity,changes,base.names.keySet()));
            next.settings.save(base.root,rarity);
            snapshot=next;
            return "";
        } catch (IllegalArgumentException ex) {
            return ex.getMessage();
        } catch (IOException | RuntimeException ex) {
            LOG.error("规则文件写入失败",ex);
            return "保存失败，请检查主机规则文件和写入权限";
        }
    }

    private static Snapshot scan() {
        Path root = resolveRoot();
        Map<Integer, String> names = new LinkedHashMap<>();
        Map<Integer, Deck.Info> details = new HashMap<>();
        List<Pack> packs = new ArrayList<>();
        int duplicates = 0;
        if (Files.isDirectory(root)) {
            List<Path> files = new ArrayList<>();
            try (Stream<Path> walk = Files.walk(root)) {
                walk.filter(Files::isRegularFile)
                        .filter(p -> p.getFileName().toString().equals("cards.json"))
                        .forEach(files::add);
            } catch (IOException | RuntimeException t) {
                System.err.println("[mcduel] card pack scan failed under " + root + ": " + t);
            }
            files.sort((a, b) -> a.toString().compareToIgnoreCase(b.toString()));
            for (Path file : files) {
                try {
                    Map<Integer, String> one = new LinkedHashMap<>();
                    Map<Integer, Deck.Info> metadata = new HashMap<>();
                    readPack(file, one, metadata);
                    details.putAll(metadata);
                    for (Map.Entry<Integer, String> e : one.entrySet()) {
                        if (names.containsKey(e.getKey())) {
                            duplicates++;
                        }
                        names.put(e.getKey(), e.getValue());   // later pack wins
                    }
                    Path dir = file.getParent();
                    packs.add(new Pack(file, dir, one.size(), countImages(dir.resolve("images")),
                            Files.isRegularFile(dir.resolve("cdb").resolve("cards.cdb")),
                            countScripts(dir.resolve("script"))));
                } catch (Throwable t) {
                    System.err.println("[mcduel] card pack ignored (" + file + "): " + t);
                }
            }
        }
        Snapshot snap = new Snapshot(root, names, packs, duplicates, imageOverride(), details);
        if (packs.isEmpty()) {
            LOG.warn("no card packs under {} (names fall back to 未知卡片; images to the fallback icon)", root);
        } else {
            LOG.info("card packs loaded: {} packs, {} cards, {} duplicate overrides, root={}",
                    packs.size(), names.size(), duplicates, root);
            for (Pack p : packs) {
                LOG.info("  card pack {} (cards {}, images {}, cdb={}, scripts={})",
                        p.file, p.cards, p.images, p.hasCdb, p.scripts);
            }
        }
        return snap;
    }

    private static int countScripts(Path scriptDir) {
        if (!Files.isDirectory(scriptDir)) {
            return 0;
        }
        try (Stream<Path> list = Files.list(scriptDir)) {
            return (int) list.filter(Files::isRegularFile)
                    .filter(p -> {
                        String n = p.getFileName().toString().toLowerCase();
                        return n.startsWith("c") && n.endsWith(".lua");
                    }).count();
        } catch (IOException | RuntimeException t) {
            return 0;
        }
    }

    private static int countImages(Path imagesDir) {
        if (!Files.isDirectory(imagesDir)) {
            return 0;
        }
        try (Stream<Path> list = Files.list(imagesDir)) {
            return (int) list.filter(CardStore::isImageFile).count();
        } catch (IOException | RuntimeException t) {
            return 0;
        }
    }

    private static boolean isImageFile(Path p) {
        String n = p.getFileName().toString().toLowerCase();
        return n.endsWith(".jpg") || n.endsWith(".jpeg") || n.endsWith(".png");
    }

    private static int idOf(JsonElement el) {
        try {
            if (el == null || el.isJsonNull()) {
                return -1;
            }
            if (el.isJsonPrimitive()) {
                if (el.getAsJsonPrimitive().isNumber()) {
                    return el.getAsInt();
                }
                String s = el.getAsString().trim();
                if (s.startsWith("#")) {
                    s = s.substring(1);
                }
                return Integer.parseInt(s);
            }
        } catch (RuntimeException ignored) {
            // fall through
        }
        return -1;
    }

    private static String nameOf(JsonElement el) {
        try {
            if (el != null && el.isJsonPrimitive() && el.getAsJsonPrimitive().isString()) {
                String s = el.getAsString().trim();
                return s.isEmpty() ? null : s;
            }
        } catch (RuntimeException ignored) {
            // fall through
        }
        return null;
    }

    private static void addName(Map<Integer, String> out, JsonElement idEl, JsonElement nameEl) {
        int id = idOf(idEl);
        String name = nameOf(nameEl);
        if (id > 0 && name != null) {
            out.put(id, name);
        }
    }

    private static void addRecord(Map<Integer,String> out, Map<Integer,Deck.Info> metadata,
                                  JsonElement idEl, JsonObject card) {
        addName(out, idEl, card.get("name"));
        int id = idOf(idEl);
        int type = idOf(card.get("type"));
        if (id > 0 && type > 0 && nameOf(card.get("name")) != null) {
            String desc = nameOf(card.get("desc"));
            metadata.put(id, new Deck.Info(type, Math.max(0, idOf(card.get("alias"))), desc == null ? "" : desc,
                    Math.max(0, idOf(card.get("level"))), Math.max(0, idOf(card.get("race"))),
                    idOf(card.get("atk")), idOf(card.get("def")), Math.max(0, idOf(card.get("attribute")))));
        }
    }

    private static void readPack(Path file, Map<Integer, String> out, Map<Integer,Deck.Info> metadata) throws IOException {
        JsonElement root;
        try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            root = JsonParser.parseReader(reader);
        }
        if (root == null || root.isJsonNull()) {
            return;
        }
        if (root.isJsonArray()) {
            for (JsonElement e : root.getAsJsonArray()) {
                if (e != null && e.isJsonObject()) {
                    JsonObject o = e.getAsJsonObject();
                    addRecord(out, metadata, o.get("id"), o);
                }
            }
            return;
        }
        if (!root.isJsonObject()) {
            return;
        }
        JsonObject obj = root.getAsJsonObject();
        JsonElement format = obj.get("format");
        if (format != null && format.isJsonPrimitive()) {
            String f = format.getAsString();
            if (!PACK_FORMAT.equals(f) && !PACK_FORMAT_V2.equals(f)) {
                System.err.println("[mcduel] card pack " + file + " uses unexpected format '" + f
                        + "' (expected " + PACK_FORMAT + " or " + PACK_FORMAT_V2
                        + "); trying to read it anyway");
            }
        }
        JsonElement cards = obj.get("cards");
        if (cards != null) {
            if (cards.isJsonArray()) {
                for (JsonElement e : cards.getAsJsonArray()) {
                    if (e != null && e.isJsonObject()) {
                        JsonObject o = e.getAsJsonObject();
                        addRecord(out, metadata, o.get("id"), o);
                    }
                }
                return;
            }
            if (cards.isJsonObject()) {
                for (Map.Entry<String, JsonElement> e : cards.getAsJsonObject().entrySet()) {
                    JsonElement v = e.getValue();
                    if (v != null && v.isJsonObject()) {
                        addRecord(out, metadata, new com.google.gson.JsonPrimitive(e.getKey()), v.getAsJsonObject());
                    } else {
                        addName(out, new com.google.gson.JsonPrimitive(e.getKey()), v);
                    }
                }
                return;
            }
        }
        // Simple { "89631139": "青眼白龙", ... } map.  Skip metadata keys.
        for (Map.Entry<String, JsonElement> e : obj.entrySet()) {
            String key = e.getKey();
            if ("format".equals(key) || "name".equals(key) || "author".equals(key)
                    || "description".equals(key) || "version".equals(key)) {
                continue;
            }
            JsonElement v = e.getValue();
            if (v != null && v.isJsonObject()) {
                addRecord(out, metadata, new com.google.gson.JsonPrimitive(key), v.getAsJsonObject());
            } else {
                addName(out, new com.google.gson.JsonPrimitive(key), v);
            }
        }
    }

    /** Display names are distinct from numeric search, storage and protocol keys. */
    public static String name(int cardId) {
        return snapshot().names.getOrDefault(cardId, "未知卡片");
    }

    /** Keep pack-provided names on one line and leave room in the 256-character deck reply. */
    public static String messageName(int cardId) {
        String text = name(cardId).replaceAll("[\\p{Cc}§]", "").strip();
        if (text.isEmpty()) text = "未知卡片";
        if (text.length() > 128) {
            int end = Character.isHighSurrogate(text.charAt(127)) ? 127 : 128;
            text = text.substring(0, end) + "…";
        }
        return "「" + text + "」";
    }

    /**
     * The allowed card pool: the union of all ids in the config card packs (in load order).
     * No packs => an empty set (nothing is allowed). Refreshed by {@link #reload()} and
     * therefore by F8 / {@code /mcduel cards reload}.
     */
    public static java.util.Set<Integer> allowedIds() {
        return snapshot().names.keySet();
    }

    /** True when {@code cardId} is imported in the current config card packs. */
    public static boolean hasCard(int cardId) {
        return snapshot().names.containsKey(cardId);
    }

    public static int poolSize() {
        return snapshot().names.size();
    }

    /** First image file for the card in pack load order, then the dev fallback override. */
    public static Path findImage(int cardId) {
        Snapshot snap = snapshot();
        String file = Integer.toString(cardId);
        // Search in reverse load order so a later pack overrides an earlier pack's image too,
        // matching the duplicate-name rule (root first, nested/main packs later).
        for (int i = snap.packs.size() - 1; i >= 0; i--) {
            Path dir = snap.packs.get(i).dir.resolve("images");
            for (String ext : new String[]{".jpg", ".png", ".jpeg"}) {
                Path p = dir.resolve(file + ext);
                if (Files.isRegularFile(p)) {
                    return p;
                }
            }
        }
        if (!snap.imageOverride.isEmpty()) {
            try {
                Path dir = Paths.get(snap.imageOverride);
                if (Files.isDirectory(dir)) {
                    for (String ext : new String[]{".jpg", ".png", ".jpeg"}) {
                        Path p = dir.resolve(file + ext);
                        if (Files.isRegularFile(p)) {
                            return p;
                        }
                    }
                }
            } catch (RuntimeException ignored) {
                // invalid override -> treat as missing
            }
        }
        return null;
    }

    /** Human-readable lines for /mcduel cards info. */
    public static List<String> infoLines() {
        Snapshot snap = snapshot();
        List<String> out = new ArrayList<>();
        out.add("§e[MCDuel] card packs root: §f" + snap.root);
        out.add("§e[MCDuel] packs: §f" + snap.packs.size() + " §7| cards: §f" + snap.names.size()
                + " §7| duplicate ids overridden: §f" + snap.duplicates);
        out.add(snap.deckError.isEmpty() ? "§b可识别组卡类型：" + snap.rules.size() + " 种" : "§c" + snap.deckError);
        int i = 1;
        for (Pack p : snap.packs) {
            out.add("  §7[" + (i++) + "] §f" + p.file + " §7(cards " + p.cards + ", images " + p.images
                    + ", cdb " + (p.hasCdb ? "yes" : "NO") + ", scripts " + p.scripts
                    + (p.rulesComplete() ? "" : " §c[规则不完整]") + "§7)");
        }
        if (snap.packs.isEmpty()) {
            out.add("  §7(no cards.json found; names fall back to 未知卡片 and images to the fallback icon)");
        }
        int missing = packsMissingRules();
        if (missing > 0) {
            out.add("§e[MCDuel] §c" + missing + " 个卡包缺少规则数据（cdb/cards.cdb 或 script/c*.lua）；"
                    + "终端收藏页仍可显示，规则由 sidecar 校验/拒绝。");
        }
        out.add("§e[MCDuel] 卡名/卡图 reload 即时刷新；§7规则数据需重进世界/重启 host 才重载。");
        out.add("§e[MCDuel] -Dmcduel.carddir fallback: §f"
                + (snap.imageOverride.isEmpty() ? "(none)" : snap.imageOverride));
        return out;
    }

    /** Number of loaded packs that lack cdb/cards.cdb or script/c*.lua (display still works). */
    public static int packsMissingRules() {
        int n = 0;
        for (Pack p : snapshot().packs) {
            if (!p.rulesComplete()) {
                n++;
            }
        }
        return n;
    }

    public static Path root() {
        return snapshot().root;
    }
}
