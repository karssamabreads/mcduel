package com.mcduel.item;

import com.mcduel.card.*;
import com.mcduel.collection.CollectionData;
import com.mcduel.collection.DeckData;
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
import java.util.*;

/** The stack holds only a world recipe ID. Display metadata is never trusted for redemption. */
public final class StructureBoxItem extends Item {
    private static volatile DeckBook headers=DeckBook.EMPTY;
    public StructureBoxItem(Properties properties) { super(properties); }
    public static void headers(DeckBook book) { headers=book; }
    public static ItemStack create(UUID id) {
        var stack=new ItemStack(McDuelItems.STRUCTURE.get());
        CustomData.update(DataComponents.CUSTOM_DATA,stack,tag->tag.putUUID("structureId",id));
        return stack;
    }
    private static UUID id(ItemStack stack) {
        var data=stack.getOrDefault(DataComponents.CUSTOM_DATA,CustomData.EMPTY).copyTag();
        return data.hasUUID("structureId")?data.getUUID("structureId"):DeckBook.NONE;
    }
    public static int cover(ItemStack stack) {
        var header=headers.find(id(stack)); return header==null?0:header.cover();
    }
    @Override public Component getName(ItemStack stack) {
        var header=headers.find(id(stack));
        return header==null?super.getName(stack):Component.literal(StructureDeck.label(header.name()));
    }
    @Override public void appendHoverText(ItemStack stack,TooltipContext context,List<Component> lines,TooltipFlag flag) {
        if (RewardItem.templateHint(stack,lines)) return;
        lines.add(Component.translatable("item.mcduel.structure_box.hint").withStyle(ChatFormatting.AQUA));
    }
    @Override public InteractionResultHolder<ItemStack> use(Level level,Player player,InteractionHand hand) {
        var stack=player.getItemInHand(hand);
        if (RewardItem.blank(stack)) return InteractionResultHolder.pass(stack);
        if (player instanceof ServerPlayer server && player.isAlive() && !player.isSpectator()) {
            var recipe=DeckData.structures(server).book(DeckBook.NONE).find(id(stack));
            if (recipe==null || recipe.deck().equals(Deck.EMPTY)) BoosterItem.discard(server,hand);
            else server.displayClientMessage(Component.literal(redeem(server,stack,recipe)),false);
        }
        return InteractionResultHolder.sidedSuccess(stack,level.isClientSide);
    }
    private String redeem(ServerPlayer player,ItemStack stack,DeckBook.Entry recipe) {
        var pool=CardStore.snapshot();
        var owner=player.getUUID(); var data=DeckData.get(player);
        StructureDeck.Claim claim;
        try { claim=StructureDeck.claim(data.book(owner),recipe); }
        catch (IllegalStateException full) { return full.getMessage(); }
        var collection=CollectionData.get(player.getServer());
        int total=0;
        for (var entry:claim.cards().entrySet()) {
            int id=entry.getKey(),n=entry.getValue();
            if (!pool.rules.containsKey(id)) return "主机缺少预组中"+CardStore.messageName(id)+"的组卡资料，未消耗盒子";
            if (collection.count(owner,id)>Integer.MAX_VALUE-n) return "卡片数量超出上限，未消耗盒子";
            total+=n;
        }
        claim.cards().forEach((card,n)->collection.addCard(owner,card,n));
        if (claim.created()) data.store(owner,claim.library());
        stack.shrink(1);
        player.getCooldowns().addCooldown(this,10);
        return "获得 "+total+" 张卡，"+(claim.created()?"已创建「"+recipe.name()+"」":"已有同名卡组，保留原构筑");
    }
}
