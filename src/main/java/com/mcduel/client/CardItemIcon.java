package com.mcduel.client;

import com.mcduel.item.CardData;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.client.IItemDecorator;

/** Small slot overlay; held cards have a separate, higher resolution renderer. */
final class CardItemIcon implements IItemDecorator {
    @Override
    public boolean render(GuiGraphics graphics, Font font, ItemStack stack, int x, int y) {
        CardData card = CardData.read(stack);
        if (card == null) return false; // Includes the creative collection shortcut.
        var texture = CollectionArt.ICONS.texture(card.cardId());
        if (texture == null && !CollectionArt.ICONS.unavailable(card.cardId())) return false;
        var pose = graphics.pose();
        pose.pushPose();
        try {
            // Above the generated item (150), below the slot highlight and tooltip.
            pose.translate(0, 0, 160);
            if (texture != null) {
                // Fit a standard 400:580 card into the 16x16 slot without stretching it square.
                pose.translate(0.5f, 0, 0);
                graphics.blit(texture, x + 2, y, 0f, 0f, 11, 16, 11, 16);
                CardBadges.draw(graphics,font,card.cardId(),x+2,y,11,16);
            } else {
                graphics.drawCenteredString(font, "?", x + 8, y + 4, 0xffffefae);
            }
        } finally {
            pose.popPose();
        }
        return true;
    }
}
