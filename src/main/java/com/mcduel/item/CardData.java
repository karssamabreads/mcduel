package com.mcduel.item;

import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomData;

/**
 * The per-item payload of a {@code mcduel:card}: a card id plus a unique serial.
 *
 * <p>Stored in the vanilla {@code minecraft:custom_data} data component as NBT
 * ({@code cardId:int}, {@code serial:string}). Using the existing component means the
 * payload is saved with the item stack and synchronized to clients without registering
 * a custom {@code DataComponentType}/codec/stream codec.
 */
public record CardData(int cardId, String serial) {
    public static final String TAG_CARD_ID = "cardId";
    public static final String TAG_SERIAL = "serial";

    /** Write (or overwrite) the card payload on a stack. */
    public static void write(ItemStack stack, int cardId, String serial) {
        CustomData.update(DataComponents.CUSTOM_DATA, stack, tag -> {
            tag.putInt(TAG_CARD_ID, cardId);
            tag.putString(TAG_SERIAL, serial);
        });
    }

    /**
     * Read the payload; returns {@code null} when the stack has no valid cardId/serial
     * (for example an item obtained through plain {@code /give mcduel:card}).
     */
    public static CardData read(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return null;
        }
        CustomData data = stack.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY);
        CompoundTag tag = data.copyTag();
        if (!tag.contains(TAG_CARD_ID) || !tag.contains(TAG_SERIAL)) {
            return null;
        }
        int cardId = tag.getInt(TAG_CARD_ID);
        String serial = tag.getString(TAG_SERIAL);
        if (cardId <= 0 || serial == null || serial.isEmpty()) {
            return null;
        }
        return new CardData(cardId, serial);
    }
}
