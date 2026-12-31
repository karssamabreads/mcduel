package com.mcduel.item;

import com.mcduel.card.CardStore;
import com.mcduel.collection.CollectionData;
import net.minecraft.ChatFormatting;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.level.Level;

import java.util.List;

/**
 * The single generic card item: {@code mcduel:card}.
 *
 * <p>There is deliberately ONE card item type for the whole card pool (not one item per
 * card). The card id and the unique serial live in the stack's {@code custom_data}
 * component (see {@link CardData}).
 *
 * <p>Right-click: the item is consumed (count -1) and the card is added to the
 * <em>using</em> player's per-world collection. Any player may redeem a card item; the
 * same player may redeem their own item too. Item loss is final: dropping or destroying
 * the item never puts the card back into anyone's collection.
 */
public class CardItem extends Item {
    private static final String SHORTCUT = "mcduel_collection_shortcut";
    private static Runnable openCollection = () -> {};

    public CardItem(Item.Properties properties) {
        super(properties);
    }

    public static void setCollectionOpener(Runnable opener) {
        openCollection = opener;
    }

    // The collection shortcut stays distinct from the untagged creative template.
    ItemStack collectionShortcut() {
        ItemStack stack = new ItemStack(this);
        CustomData.update(DataComponents.CUSTOM_DATA, stack, tag -> tag.putBoolean(SHORTCUT, true));
        return stack;
    }

    private static boolean isShortcut(ItemStack stack) {
        CustomData data = stack.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY);
        return data.contains(SHORTCUT) && !data.contains(CardData.TAG_CARD_ID);
    }

    @Override
    public Component getName(ItemStack stack) {
        if (isShortcut(stack)) return Component.translatable("item.mcduel.card.collection");
        CardData data = CardData.read(stack);
        if (data == null) {
            return Component.translatable("item.mcduel.card");
        }
        // Resolve on demand, never bake one player's pack or language into a traded stack.
        var cards = CardStore.snapshot();
        String name = cards.names.get(data.cardId());
        if (name == null) return Component.translatable("item.mcduel.card.unknown");
        var info = cards.details.get(data.cardId());
        // The low three bits specify the base type, independent of subtypes like fusion or quick-play.
        Component kind = switch (info == null ? 0 : info.type() & 7) {
            case 1 -> Component.translatable("item.mcduel.card.monster").withStyle(ChatFormatting.GOLD);
            case 2 -> Component.translatable("item.mcduel.card.spell").withStyle(ChatFormatting.AQUA);
            case 4 -> Component.translatable("item.mcduel.card.trap").withStyle(ChatFormatting.LIGHT_PURPLE);
            default -> Component.translatable("item.mcduel.card.unknown_type").withStyle(ChatFormatting.GRAY);
        };
        return Component.translatable("item.mcduel.card.named", name, kind);
    }

    @Override
    public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        ItemStack stack = player.getItemInHand(hand);
        if (isShortcut(stack)) {
            if (level.isClientSide) openCollection.run();
            return InteractionResultHolder.sidedSuccess(stack, level.isClientSide);
        }
        if (level.isClientSide) {
            return InteractionResultHolder.success(stack);
        }
        if (!(level instanceof ServerLevel serverLevel) || !(player instanceof ServerPlayer serverPlayer)) {
            return InteractionResultHolder.pass(stack);
        }
        MinecraftServer server = serverLevel.getServer();
        if (redeem(server, serverPlayer, stack)) {
            return InteractionResultHolder.consume(stack);
        }
        return InteractionResultHolder.fail(stack);
    }

    /**
     * Shared redeem logic used by both right-click ({@link #use}) and
     * {@code /mcduel card redeem}: item -1, cardId +1 into the using player's collection.
     *
     * @return true when a card was redeemed; false for an invalid card item.
     */
    public static boolean redeem(MinecraftServer server, ServerPlayer player, ItemStack stack) {
        CardData data = CardData.read(stack);
        if (data == null) {
            player.sendSystemMessage(Component.literal(
                    "§c[MCDuel] 这张卡牌没有有效的卡号/序列（请用 /mcduel card materialize 生成），无法领取。"));
            return false;
        }
        if (!CardStore.hasCard(data.cardId())) {
            player.sendSystemMessage(Component.literal(
                    "§c[MCDuel] 卡牌" + CardStore.messageName(data.cardId()) + " 未导入/不在当前卡池（config/mcduel/cards），无法领取。"
                            + "物品保留；导入对应卡包后可再领取。"));
            return false;
        }
        CollectionData collection = CollectionData.get(server);
        collection.addCard(player.getUUID(), data.cardId(), 1);
        stack.shrink(1);
        player.sendSystemMessage(Component.literal(
                "§a[MCDuel] 已领取卡牌" + CardStore.messageName(data.cardId()) + "（序列 " + data.serial()
                        + "）到你的收藏；物品 -1。丢失/销毁不补偿。"));
        return true;
    }

    @Override
    public void appendHoverText(ItemStack stack, Item.TooltipContext context, List<Component> tooltip,
                                TooltipFlag flag) {
        if (RewardItem.templateHint(stack,tooltip)) return;
        if (isShortcut(stack)) {
            tooltip.add(Component.translatable("item.mcduel.card.collection.hint").withStyle(ChatFormatting.AQUA));
            return;
        }
        CardData data = CardData.read(stack);
        if (data == null) {
            tooltip.add(Component.literal("缺少 cardId/serial 数据（无效卡牌）").withStyle(ChatFormatting.RED));
        } else {
            // getName already supplies the localized card name above this tooltip.
            tooltip.add(Component.literal("序列号: " + data.serial()).withStyle(ChatFormatting.GRAY));
        }
        tooltip.add(Component.literal("右键领取：物品 -1，卡牌 +1 加入使用者收藏").withStyle(ChatFormatting.GREEN));
        tooltip.add(Component.literal("物品丢失/销毁不补偿（lost = lost）").withStyle(ChatFormatting.DARK_GRAY));
    }
}
