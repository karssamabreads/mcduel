package com.mcduel.item;

import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import top.theillusivec4.curios.api.CuriosApi;

/** Isolated from base items; loaded only when the optional mod is present. */
final class CuriosDiskSlot {
    private static final String SLOT="duel_disk";
    static ItemStack equipped(Player player) {
        var inv=CuriosApi.getCuriosInventory(player).orElse(null);
        if (inv==null) return ItemStack.EMPTY;
        var slot=inv.getStacksHandler(SLOT).orElse(null);
        if (slot==null || slot.getSlots()==0 || !inv.isSlotActive(SLOT,0)) return ItemStack.EMPTY;
        // Return the real stack, not a copy. Curios syncs component changes to tracking players.
        var stack=slot.getStacks().getStackInSlot(0);
        return stack.getItem() instanceof DuelDiskItem ? stack : ItemStack.EMPTY;
    }
}
