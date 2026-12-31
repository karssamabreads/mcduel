package com.mcduel.item;

import net.minecraft.ChatFormatting;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.level.Level;
import java.util.List;

public final class DuelDiskItem extends Item {
    private static final String END = "mcduelDiskEnd", OPEN = "mcduelDiskOpen";
    public DuelDiskItem(Item.Properties properties) { super(properties); }

    public static final boolean HAS_CURIOS=net.neoforged.fml.ModList.get().isLoaded("curios");
    public static ItemStack equipped(Player player) {
        // A second disk never adds another animation or another invitation source.
        ItemStack off=player.getOffhandItem();
        if (off.getItem() instanceof DuelDiskItem) return off;
        return HAS_CURIOS ? CuriosDiskSlot.equipped(player) : ItemStack.EMPTY;
    }
    public static boolean worn(Player player) { return !equipped(player).isEmpty(); }
    public static boolean liftOnly(ItemStack disk) { return disk.is(McDuelItems.JACK_ATLAS_DUEL_DISK.get()); }

    // Equipment updates carry the animation clock to the wearer and nearby players.
    // Never use this client-visible data as permission to start a match.
    public static DiskMotion visual(ItemStack stack) {
        CustomData data = stack.get(DataComponents.CUSTOM_DATA);
        if (data == null) return DiskMotion.FOLDED;
        var tag = data.copyTag();
        if (!tag.contains(OPEN)) return DiskMotion.FOLDED;
        return new DiskMotion(tag.getBoolean(OPEN), tag.getLong(END), liftOnly(stack));
    }
    public static void show(ItemStack stack, DiskMotion motion) {
        CustomData.update(DataComponents.CUSTOM_DATA, stack, tag -> {
            if (motion == DiskMotion.FOLDED) {
                tag.remove(END);
                tag.remove(OPEN);
            } else {
                tag.putLong(END, motion.end());
                tag.putBoolean(OPEN, motion.opening());
            }
        });
    }

    @Override public boolean shouldCauseReequipAnimation(ItemStack old, ItemStack next, boolean slotChanged) {
        return slotChanged || old.getItem() != next.getItem();
    }
    @Override public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        // Right-click can only return to an existing seat, never invite.
        if (level.isClientSide && hand == InteractionHand.OFF_HAND) DuelDiskHooks.open();
        return InteractionResultHolder.pass(player.getItemInHand(hand));
    }
    @Override public void appendHoverText(ItemStack stack, Item.TooltipContext context, List<Component> tooltip, TooltipFlag flag) {
        String key=liftOnly(stack)?"item.mcduel.jack_atlas_duel_disk":"item.mcduel.duel_disk";
        tooltip.add(Component.translatable(key+(HAS_CURIOS?".curios":".controls"), Component.keybind("key.mcduel.disk"),
                Component.keybind("key.mcduel.open")).withStyle(ChatFormatting.AQUA));
        tooltip.add(Component.translatable(key+".accept").withStyle(ChatFormatting.GRAY));
    }
}
