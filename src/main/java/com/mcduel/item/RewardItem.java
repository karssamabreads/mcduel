package com.mcduel.item;

import java.util.UUID;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.component.DataComponentMap;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.NbtOps;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomData;

/** A number selects a recipe; the issued stack still uses exactly the original UUID data. */
public enum RewardItem {
    PACK("booster","卡包"), BOX("box","卡盒"), STRUCTURE("structure","预组盒");

    public final String command,label;
    RewardItem(String command,String label) { this.command=command; this.label=label; }

    public ItemStack create(UUID id,int count) {
        return switch (this) {
            case PACK -> BoosterItem.create(id.toString(),count);
            case BOX -> BoosterBoxItem.create(id.toString(),count);
            case STRUCTURE -> StructureBoxItem.create(id).copyWithCount(count);
        };
    }
    static boolean blank(ItemStack stack) { return !stack.has(DataComponents.CUSTOM_DATA); }
    static boolean templateHint(ItemStack stack,java.util.List<net.minecraft.network.chat.Component> lines) {
        if (!blank(stack)) return false;
        lines.add(net.minecraft.network.chat.Component.literal("空白模板 · 需配置自定义标签后才能使用")
                .withStyle(net.minecraft.ChatFormatting.GOLD));
        return true;
    }
    // FTB's item editor replaces the component map, not the stack or just its changed fields.
    public static String componentTag(ItemStack stack,HolderLookup.Provider registries) {
        var ops=registries.createSerializationContext(NbtOps.INSTANCE);
        return DataComponentMap.CODEC.encodeStart(ops,stack.getComponents()).getOrThrow().toString();
    }
    public static String customTag(ItemStack stack) {
        return stack.getOrDefault(DataComponents.CUSTOM_DATA,CustomData.EMPTY).copyTag().toString();
    }
}
