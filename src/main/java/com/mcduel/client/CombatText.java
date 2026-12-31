package com.mcduel.client;

import com.mcduel.world.Board;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;

/** Use the host's printed stats, never a potentially different local pack. */
public final class CombatText {
    private CombatText() {}

    private static MutableComponent stat(String prefix, int value, int printed) {
        int tint = value < 0 || printed < 0 || value == printed ? 0x66b7ff
                : value > printed ? 0x5ff491 : 0xff6770;
        return Component.literal(prefix + (value < 0 ? "?" : value)).withColor(tint);
    }

    public static Component format(Board.Combat stats, boolean compact) {
        var line = Component.empty();
        line.append(stat(compact && stats.defense()!=null ? "" : "攻 ", stats.attack(), stats.printedAttack()));
        if (stats.defense()!=null) {
            line.append(Component.literal(compact ? " / " : "   ").withColor(0x9cb2cd));
            line.append(stat(compact ? "" : "守 ", stats.defense(), stats.printedDefense()));
        }
        return line;
    }
}
