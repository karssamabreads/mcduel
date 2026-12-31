package com.mcduel.item;

import com.mcduel.network.BoosterWire;
import net.minecraft.ChatFormatting;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.*;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.*;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import java.util.List;

/** A sealed unit, never counted as loose boosters by the opening menu. */
public final class BoosterBoxItem extends BlockItem {
    public static final int SIZE=30;
    public BoosterBoxItem(Block block) { super(block,new Properties().stacksTo(64)); }
    public static ItemStack create(String id,int amount) {
        var stack=new ItemStack(McDuelItems.BOX.get(),amount);
        CustomData.update(DataComponents.CUSTOM_DATA,stack,t->t.putString("packId",id));
        return stack;
    }
    public static String id(ItemStack stack) {
        return stack.getOrDefault(DataComponents.CUSTOM_DATA,CustomData.EMPTY).copyTag().getString("packId");
    }
    @Override public Component getName(ItemStack stack) {
        String name=BoosterItem.label.apply(id(stack));
        return name==null?super.getName(stack):Component.translatable("block.mcduel.booster_box.named",name);
    }
    @Override public void appendHoverText(ItemStack stack,TooltipContext ctx,List<Component> lines,TooltipFlag flag) {
        if (RewardItem.templateHint(stack,lines)) return;
        lines.add(Component.translatable("block.mcduel.booster_box.unpack",SIZE).withStyle(ChatFormatting.GOLD));
        lines.add(Component.translatable("block.mcduel.booster_box.place").withStyle(ChatFormatting.AQUA));
    }
    @Override public InteractionResult useOn(UseOnContext ctx) {
        if (RewardItem.blank(ctx.getItemInHand())) return InteractionResult.PASS;
        if (ctx.isSecondaryUseActive() && ctx.getPlayer()!=null)
            return use(ctx.getLevel(),ctx.getPlayer(),ctx.getHand()).getResult();
        String key=id(ctx.getItemInHand());
        if (ctx.getLevel().isClientSide && BoosterItem.label.apply(key)==null) return InteractionResult.SUCCESS;
        if (ctx.getPlayer() instanceof ServerPlayer p && !BoosterWire.usable(p,key,()->BoosterItem.discard(p,ctx.getHand())))
            return InteractionResult.CONSUME;
        if (key.isBlank()) return InteractionResult.FAIL;
        return super.useOn(ctx);
    }
    @Override public InteractionResultHolder<ItemStack> use(Level level,Player player,InteractionHand hand) {
        var stack=player.getItemInHand(hand);
        if (RewardItem.blank(stack)) return InteractionResultHolder.pass(stack);
        String key=id(stack);
        if (level.isClientSide && BoosterItem.label.apply(key)==null) return InteractionResultHolder.success(stack);
        if (player instanceof ServerPlayer p && !BoosterWire.usable(p,key,()->BoosterItem.discard(p,hand)))
            return InteractionResultHolder.consume(stack);
        if (!player.isSecondaryUseActive()) return InteractionResultHolder.pass(stack);
        if (player instanceof ServerPlayer p && !p.isSpectator()) {
            var packs=BoosterItem.create(key,SIZE);
            if ((stack.getCount()>1 || p.isCreative()) && !fits(p,packs)) {
                p.displayClientMessage(Component.literal("背包空间不足，请先腾出一格"),true);
                return InteractionResultHolder.fail(stack);
            }
            if (!p.isCreative()) stack.shrink(1);
            if (stack.isEmpty()) p.setItemInHand(hand,packs);
            else p.getInventory().add(packs);
            p.inventoryMenu.broadcastChanges();
            level.playSound(null,p.blockPosition(),SoundEvents.BUNDLE_DROP_CONTENTS,SoundSource.PLAYERS,1f,1.12f);
            p.displayClientMessage(Component.literal("已拆盒，获得 "+SIZE+" 包卡包"),true);
        }
        return InteractionResultHolder.sidedSuccess(player.getItemInHand(hand),level.isClientSide);
    }
    public static boolean fits(Player p,ItemStack stack) {
        int needed=stack.getCount();
        for (var slot:p.getInventory().items) {
            if (slot.isEmpty()) return true;
            if (ItemStack.isSameItemSameComponents(slot,stack)) needed-=slot.getMaxStackSize()-slot.getCount();
            if (needed<=0) return true;
        }
        return false;
    }
}
