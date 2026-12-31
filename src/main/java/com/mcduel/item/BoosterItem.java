package com.mcduel.item;

import com.mcduel.network.BoosterWire;
import net.minecraft.ChatFormatting;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.*;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.level.Level;
import java.util.List;
import java.util.function.Function;

/** Only the stable host ID is persisted. Changing the label, cover or pool cannot split a stack. */
public final class BoosterItem extends Item {
    public static Function<String,String> label=BoosterWire::name;
    public BoosterItem(Properties properties) { super(properties); }
    public static ItemStack create(String id,int amount) {
        var stack=new ItemStack(McDuelItems.BOOSTER.get(),amount);
        CustomData.update(DataComponents.CUSTOM_DATA,stack,t->t.putString("packId",id));
        return stack;
    }
    public static String id(ItemStack stack) {
        return stack.getItem() instanceof BoosterItem ? stack.getOrDefault(DataComponents.CUSTOM_DATA,CustomData.EMPTY).copyTag().getString("packId") : "";
    }
    @Override public Component getName(ItemStack stack) {
        String name=label.apply(id(stack));
        return name==null?super.getName(stack):Component.literal(name);
    }
    // Replace just the used hand. Vanilla restores the count of the original stack in creative.
    static void discard(ServerPlayer player,InteractionHand hand) {
        var held=player.getItemInHand(hand);
        player.setItemInHand(hand,held.copyWithCount(held.getCount()-1));
        player.getInventory().setChanged();
        player.inventoryMenu.broadcastChanges();
    }
    @Override public InteractionResultHolder<ItemStack> use(Level level,Player player,InteractionHand hand) {
        var stack=player.getItemInHand(hand);
        if (RewardItem.blank(stack)) return InteractionResultHolder.pass(stack);
        String key=id(stack);
        if (player instanceof ServerPlayer server && BoosterWire.usable(server,key,()->discard(server,hand)))
            BoosterWire.menu(server,key);
        return InteractionResultHolder.sidedSuccess(stack,level.isClientSide);
    }
    @Override public void appendHoverText(ItemStack stack,TooltipContext context,List<Component> lines,TooltipFlag flag) {
        if (RewardItem.templateHint(stack,lines)) return;
        lines.add(Component.translatable("item.mcduel.booster.hint").withStyle(ChatFormatting.AQUA));
    }
}
