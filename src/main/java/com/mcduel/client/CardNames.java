package com.mcduel.client;

import com.mcduel.card.CardStore;

import java.util.List;

/**
 * Card id -> card name lookup for the collection GUI (task-27).
 *
 * <p>Names now come from external card packs in the Minecraft instance config directory:
 * {@code <instance>/config/mcduel/cards/**&#47;cards.json} (see {@link CardStore}).  The
 * old bundled {@code /assets/mcduel/card_names.json} is gone; nothing card-name related is
 * shipped in the jar.  Unknown ids display as 未知卡片.
 *
 * <p>The map is read lazily on first use (F8) and rescanned on {@link #reload()} /
 * {@code /mcduel cards reload} or when F8 opens the collection screen.
 */
public final class CardNames {
    private CardNames() {
    }

    public static String name(int cardId) {
        return CardStore.name(cardId);
    }

    /** Rescan the config card packs (clears the cached name map). */
    public static void reload() {
        CardStore.reload();
    }

    public static List<String> infoLines() {
        return CardStore.infoLines();
    }
}
