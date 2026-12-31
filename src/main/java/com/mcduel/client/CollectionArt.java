package com.mcduel.client;

import com.mcduel.card.CardStore;
import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.ResourceLocation;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * External card-art cache for the F8 collection screen (task-27).
 *
 * <p>Pictures now come from the imported config card packs:
 * {@code <instance>/config/mcduel/cards/<pack>/images/<cardId>.jpg|png} (searched in pack
 * load order; see {@link CardStore}).  Nothing is bundled in the mod and nothing is
 * downloaded.  The default YGOPro2 picture directory is no longer read; the old
 * {@code -Dmcduel.carddir=<dir>} is kept only as a developer fallback after the config
 * packs.  Only card ids that the screen actually needs (the visible page) are loaded.
 *
 * <p>Card pictures may be JPEG or PNG. {@link NativeImage#read(java.io.InputStream)} only
 * accepts PNG, so the loader thread decodes with ImageIO and re-encodes as PNG in memory
 * before handing it to NativeImage.read (all off the render thread; same pattern as the
 * frame decoder in FrameClient). The decoded image is turned into a {@link DynamicTexture}
 * and registered with the TextureManager on the render thread (called from
 * CollectionScreen.render). Missing/unreadable pictures are remembered as FAILED and the
 * screen falls back to the generic {@code mcduel:card} icon.
 */
public final class CollectionArt {
    private static final Logger LOG = LoggerFactory.getLogger("mcduel/art");

    private static final ExecutorService LOADER = Executors.newFixedThreadPool(2, runnable -> {
        Thread thread = new Thread(runnable, "mcduel-art-loader");
        thread.setDaemon(true);
        return thread;
    });

    private static final Map<Integer, Art> CACHE = new ConcurrentHashMap<>();
    // Render-thread only. Inventory thumbnails must never replace a full-size duel picture.
    private static final int ICON_HEIGHT = 64;
    static final ItemArt ICONS = new ItemArt("item_art/", ICON_HEIGHT, 128);
    static final ItemArt GRID = new ItemArt("grid_art/", 144, 192);
    static final ItemArt HELD = new ItemArt("held_art/", 640, 32);
    private static CardStore.Snapshot iconPack;

    private enum State {
        NEW,
        LOADING,
        DECODED,
        READY,
        FAILED
    }

    private static final class Art {
        volatile State state = State.NEW;
        volatile boolean released;
        volatile NativeImage image;
        volatile int width;
        volatile int height;
        volatile ResourceLocation location;
        volatile String source = "";
    }

    private CollectionArt() {
    }

    /**
     * Ask for a card picture; returns immediately (the file is read/decoded on a loader
     * thread). Call only for cards that are actually visible on the current page.
     */
    public static void ensure(int cardId) { ensure(cardId,false); }
    static void ensurePreview(int cardId) { ensure(cardId,true); }
    private static void ensure(int cardId, boolean preview) {
        if (CACHE.containsKey(cardId)) return; // Hot path: two images per monster per frame.
        Art fresh = new Art();
        Art existing = CACHE.putIfAbsent(cardId, fresh);
        if (existing != null) {
            return;
        }
        fresh.state = State.LOADING;
        LOADER.submit(() -> load(cardId, fresh, preview ? 336 : 0));
    }

    /** Separate bounded caches: a slot thumbnail must not become a close-up or vice versa. */
    static final class ItemArt {
        private final LinkedHashMap<Integer, Art> recent = new LinkedHashMap<>(32, 0.75f, true);
        private final String folder;
        private final int height, capacity;

        private ItemArt(String folder, int height, int capacity) {
            this.folder = folder;
            this.height = height;
            this.capacity = capacity;
        }

        ResourceLocation texture(int cardId) {
            var pack = CardStore.snapshot();
            if (pack != iconPack) {
                clearIcons();
                iconPack = pack;
            }
            if (!pack.names.containsKey(cardId)) return null;
            Art art = recent.computeIfAbsent(cardId, id -> {
                Art fresh = new Art();
                fresh.state = State.LOADING;
                LOADER.submit(() -> load(id, fresh, height));
                return fresh;
            });
            if (recent.size() > capacity) release(recent.pollFirstEntry().getValue());
            if (art.state == State.DECODED) promoteOnRenderThread(cardId, art, this);
            return art.state == State.READY ? art.location : null;
        }

        boolean unavailable(int cardId) {
            Art art = recent.get(cardId);
            return art == null || art.state == State.FAILED;
        }

        private void clear() {
            recent.values().forEach(CollectionArt::release);
            recent.clear();
        }
    }

    private static void clearIcons() {
        BoosterClient.carousel.clear();
        ICONS.clear();
        GRID.clear();
        HELD.clear();
        iconPack = null;
    }

    /**
     * Render-thread accessor: returns the registered texture, or null while the picture is
     * still loading / missing (caller then draws the fallback icon). Also performs the
     * render-thread DynamicTexture registration for an image decoded in the background.
     */
    public static ResourceLocation texture(int cardId) {
        Art art = CACHE.get(cardId);
        if (art == null) {
            return null;
        }
        if (art.state == State.DECODED) {
            promoteOnRenderThread(cardId, art, null);
        }
        return art.state == State.READY ? art.location : null;
    }

    /** True once the picture has been found missing / failed to decode (fallback icon). */
    public static boolean failed(int cardId) {
        Art art = CACHE.get(cardId);
        return art != null && art.state == State.FAILED;
    }

    public static int width(int cardId) {
        Art art = CACHE.get(cardId);
        return art == null ? 0 : art.width;
    }

    public static int height(int cardId) {
        Art art = CACHE.get(cardId);
        return art == null ? 0 : art.height;
    }

    /** Avoid retaining every texture ever hovered in a large editor catalogue. */
    static void releasePreview(int cardId) {
        release(CACHE.remove(cardId));
    }

    private static void release(Art art) {
        if (art == null) return;
        synchronized (art) {
            art.released = true;
            if (art.location != null) Minecraft.getInstance().getTextureManager().release(art.location);
            else if (art.image != null) art.image.close();
            art.image = null;
        }
    }

    private static void load(int cardId, Art art, int maxHeight) {
        if (art.released) return;
        try {
            Path file = null;
            if (cardId < 0) {
                for (var pack : CardStore.snapshot().packs.reversed()) {
                    Path cutout = pack.dir.resolve("closeup").resolve((-cardId) + ".png");
                    if (Files.isRegularFile(cutout)) { file=cutout; break; }
                }
            } else file = CardStore.findImage(cardId);
            if (file == null) {
                fail(cardId, art, "no picture in config card packs (config/mcduel/cards/**/images/"
                        + cardId + ".jpg|png; -Dmcduel.carddir fallback: "
                        + (CardStore.snapshot().imageOverride.isEmpty() ? "none"
                        : CardStore.snapshot().imageOverride) + ")");
                return;
            }
            art.source = file.toString();
            byte[] bytes = Files.readAllBytes(file);
            // YGOPro2 pictures are JPEG; NativeImage.read only understands PNG, so decode the
            // JPEG with ImageIO and re-encode it as PNG in memory (both off the render thread).
            BufferedImage buffered;
            try (ByteArrayInputStream in = new ByteArrayInputStream(bytes)) {
                buffered = ImageIO.read(in);
            }
            if (buffered == null) {
                fail(cardId, art, "unsupported image data: " + file);
                return;
            }
            if (maxHeight > 0 && buffered.getHeight() > maxHeight) {
                int width = Math.clamp(Math.round((double) maxHeight * buffered.getWidth() / buffered.getHeight()), 1, maxHeight);
                var thumb = new BufferedImage(width, maxHeight, BufferedImage.TYPE_INT_ARGB);
                var brush = thumb.createGraphics();
                try {
                    brush.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION,
                            java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                    // Average the pixels of tiny icons instead of sampling thin text and outlines.
                    var source = maxHeight == ICON_HEIGHT
                            ? buffered.getScaledInstance(width, maxHeight, java.awt.Image.SCALE_AREA_AVERAGING)
                            : buffered;
                    brush.drawImage(source, 0, 0, width, maxHeight, null);
                } finally { brush.dispose(); }
                buffered = thumb;
            }
            ByteArrayOutputStream png = new ByteArrayOutputStream(Math.max(1024, bytes.length));
            if (!ImageIO.write(buffered, "png", png)) {
                fail(cardId, art, "no PNG writer for " + file);
                return;
            }
            NativeImage image;
            try (ByteArrayInputStream in = new ByteArrayInputStream(png.toByteArray())) {
                image = NativeImage.read(in);
            }
            if (image == null) {
                fail(cardId, art, "NativeImage.read returned null for " + file);
                return;
            }
            synchronized (art) {
                if (art.released) { image.close(); return; }
                art.image = image;
                art.width = image.getWidth();
                art.height = image.getHeight();
                art.state = State.DECODED;
            }
        } catch (Throwable t) {
            fail(cardId, art, t.toString());
        }
    }

    /** Must run on the render thread. */
    private static void promoteOnRenderThread(int cardId, Art art, ItemArt item) {
        synchronized (art) {
            if (art.released || art.state != State.DECODED) {
                return;
            }
            NativeImage image = art.image;
            try {
                DynamicTexture texture = new DynamicTexture(image);
                if (item != null) texture.setFilter(true, false);
                String folder = item == null ? "collection_art/" : item.folder;
                ResourceLocation location = ResourceLocation.fromNamespaceAndPath("mcduel", folder + cardId);
                Minecraft.getInstance().getTextureManager().register(location, texture);
                art.location = location;
                art.width = image.getWidth();
                art.height = image.getHeight();
                art.state = State.READY;
                if (item == null) LOG.info("collection art loaded: #{} ({}x{}) -> {} from {}", cardId, art.width, art.height,
                        location, art.source);
            } catch (Throwable t) {
                fail(cardId, art, "texture registration failed: " + t);
            }
        }
    }

    private static void fail(int cardId, Art art, String reason) {
        synchronized (art) {
            art.state = State.FAILED;
            if (art.image != null) {
                try {
                    art.image.close();
                } catch (Throwable ignored) {
                    // best-effort cleanup
                }
                art.image = null;
            }
        }
        LOG.warn("card art unavailable for #{}: {} (using fallback icon)", cardId, reason);
    }

    /** Release both galleries and item icons on pack reload or logout. */
    public static void reload() {
        clearIcons();
        var old = java.util.List.copyOf(CACHE.values());
        CACHE.clear();
        old.forEach(CollectionArt::release);
        LOG.info("collection art cache cleared; next collection render reloads from config card packs");
    }
}
