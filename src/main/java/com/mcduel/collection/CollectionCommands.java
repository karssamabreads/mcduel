package com.mcduel.collection;

import com.mcduel.card.CardStore;
import com.mcduel.network.RuleWire;
import com.mcduel.item.CardData;
import com.mcduel.item.CardItem;
import com.mcduel.item.McDuelItems;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.event.RegisterCommandsEvent;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Collection, workshop and reward commands. Reward issuance requires permission level 2;
 * /mcduel nbt only inspects the caller's main hand.
 *
 * <pre>
 * /mcduel cards reload                 (rescan config/mcduel/cards; clear name/art caches)
 * /mcduel cards info                   (list loaded packs / card counts)
 * /mcduel collection list
 * /mcduel collection give &lt;cardId&gt; [count]
 * /mcduel collection seed
 * /mcduel card materialize &lt;cardId&gt; [count]
 * /mcduel card redeem
 * </pre>
 */
public final class CollectionCommands {
    private CollectionCommands() {
    }

    public static void register(RegisterCommandsEvent event) {
        CommandDispatcher<CommandSourceStack> dispatcher = event.getDispatcher();
        var root=Commands.literal("mcduel");
        RewardCommands.attach(root);
        dispatcher.register(root
                .then(Commands.literal("structures").requires(s->s.hasPermission(2))
                        .executes(ctx->RuleWire.open(ctx.getSource().getPlayerOrException(),RuleWire.STRUCTURES)))
                .then(Commands.literal("packs").requires(s->s.hasPermission(2))
                        .executes(ctx->com.mcduel.network.BoosterWire.edit(ctx.getSource().getPlayerOrException())))
                .then(Commands.literal("banlist").requires(s->s.hasPermission(2))
                        .executes(ctx->RuleWire.open(ctx.getSource().getPlayerOrException(),RuleWire.LIMITS)))
                .then(Commands.literal("rarity").requires(s->s.hasPermission(2))
                        .executes(ctx->RuleWire.open(ctx.getSource().getPlayerOrException(),RuleWire.RARITY)))
                .then(Commands.literal("cards")
                        .then(Commands.literal("reload").requires(s -> s.hasPermission(2)).executes(CollectionCommands::cardsReload))
                        .then(Commands.literal("info").executes(CollectionCommands::cardsInfo)))
                .then(Commands.literal("collection")
                        .then(Commands.literal("list").executes(CollectionCommands::list))
                        .then(Commands.literal("clear").requires(s->s.hasPermission(2))
                                .executes(ctx->clear(ctx,List.of(ctx.getSource().getPlayerOrException())))
                                .then(Commands.argument("targets",EntityArgument.players())
                                        .executes(ctx->clear(ctx,EntityArgument.getPlayers(ctx,"targets")))))
                        .then(Commands.literal("seed").executes(CollectionCommands::seed))
                        .then(Commands.literal("giveall").requires(s -> s.hasPermission(2))
                                .then(Commands.argument("player", net.minecraft.commands.arguments.EntityArgument.player())
                                        .executes(ctx -> giveAll(ctx, 3))
                                        .then(Commands.argument("count", IntegerArgumentType.integer(1, 999))
                                                .executes(ctx -> giveAll(ctx, IntegerArgumentType.getInteger(ctx, "count"))))))
                        .then(Commands.literal("give").requires(s -> s.hasPermission(2))
                                .then(Commands.argument("cardId", IntegerArgumentType.integer(1))
                                        .executes(ctx -> give(ctx, 1))
                                        .then(Commands.argument("count", IntegerArgumentType.integer(1, 999))
                                                .executes(ctx -> give(ctx,
                                                        IntegerArgumentType.getInteger(ctx, "count")))))))
                .then(Commands.literal("card")
                        .then(Commands.literal("materialize")
                                .then(Commands.argument("cardId", IntegerArgumentType.integer(1))
                                        .executes(ctx -> materialize(ctx, 1))
                                        .then(Commands.argument("count", IntegerArgumentType.integer(1, 999))
                                                .executes(ctx -> materialize(ctx,
                                                        IntegerArgumentType.getInteger(ctx, "count"))))))
                        .then(Commands.literal("redeem").executes(CollectionCommands::redeem))));
    }

    // -- /mcduel cards reload / info (task-27 external config card packs) -----
    private static int cardsReload(CommandContext<CommandSourceStack> ctx) {
        final CardStore.Snapshot snap = CardStore.reload();
        String boosterError=com.mcduel.network.BoosterWire.reload();
        var server=ctx.getSource().getServer();
        var structures=DeckData.structures(server);
        String structureError=structures.reloadStructures();
        if (structureError.isEmpty()) {
            server.getPlayerList().getPlayers().forEach(com.mcduel.network.DeckWire::syncStructures);
            int count=structures.book(com.mcduel.card.DeckBook.NONE).entries().size();
            ctx.getSource().sendSuccess(()->Component.literal("已从 structure_decks.json 加载 "+count+" 套预组"),false);
        } else ctx.getSource().sendFailure(Component.literal(structureError));
        RuleWire.broadcast(server);
        if (!boosterError.isEmpty()) ctx.getSource().sendFailure(Component.literal(boosterError));
        if (!snap.deckError.isEmpty()) {
            ctx.getSource().sendFailure(Component.literal(snap.deckError));
            return 0;
        }
        final int missingRules = CardStore.packsMissingRules();
        ctx.getSource().sendSuccess(() -> Component.literal(
                "§a[MCDuel] 卡包已重新加载：" + snap.packs.size() + " 个包 / " + snap.names.size()
                        + " 张卡（重复覆盖 " + snap.duplicates + "）；"
                        + "可在决斗者信息终端的卡片目录刷新本地卡图。"
                        + (missingRules > 0 ? " §c" + missingRules + " 个包缺规则数据（规则不完整）。" : "")
                        + " §e卡名/卡图已刷新；新规则从下一场决斗开始生效。"), false);
        return snap.names.size();
    }

    private static int cardsInfo(CommandContext<CommandSourceStack> ctx) {
        final CardStore.Snapshot snap = CardStore.snapshot();
        if (!ctx.getSource().hasPermission(2)) {
            ctx.getSource().sendSuccess(() -> Component.literal("§b[决斗] 主机卡表：" + snap.names.size() + " 种卡牌。"), false);
            return snap.packs.size();
        }
        for (String line : CardStore.infoLines()) {
            ctx.getSource().sendSuccess(() -> Component.literal(line), false);
        }
        return snap.packs.size();
    }

    private static int clear(CommandContext<CommandSourceStack> ctx,java.util.Collection<ServerPlayer> targets) {
        var data=CollectionData.get(ctx.getSource().getServer());
        long removed=0;
        for (var target:targets) {
            long count=data.clearCards(target.getUUID());
            removed+=count;
            com.mcduel.network.McDuelNetwork.sendSync(target,data,"已清空收藏，共移除 "+count+" 张卡");
        }
        String who=targets.size()==1?targets.iterator().next().getScoreboardName():targets.size()+" 名玩家";
        String message="已清空 "+who+" 的卡片收藏，共移除 "+removed+" 张卡。";
        if (removed==0) ctx.getSource().sendFailure(Component.literal(who+" 的收藏原本就是空的。"));
        else ctx.getSource().sendSuccess(()->Component.literal(message),true);
        return (int)Math.min(Integer.MAX_VALUE,removed);
    }

    // -- /mcduel collection list --------------------------------------------
    private static int list(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        ServerPlayer player = ctx.getSource().getPlayerOrException();
        CollectionData data = CollectionData.get(ctx.getSource().getServer());
        Map<Integer, Integer> view = data.view(player.getUUID());
        final String playerName = player.getName().getString();
        int hiddenKinds = 0;
        int hiddenCards = 0;
        java.util.List<Map.Entry<Integer, Integer>> allowed = new ArrayList<>();
        for (Map.Entry<Integer, Integer> entry : view.entrySet()) {
            if (CardStore.hasCard(entry.getKey())) {
                allowed.add(entry);
            } else {
                hiddenKinds++;
                hiddenCards += entry.getValue();
            }
        }
        if (allowed.isEmpty()) {
            final int hk = hiddenKinds;
            final int hc = hiddenCards;
            if (view.isEmpty()) {
                ctx.getSource().sendSuccess(() -> Component.literal(
                        "§e[MCDuel] " + playerName + " 的收藏为空。用 /mcduel collection give <cardId> [count] "
                                + "（仅当前卡池）或 /mcduel collection seed 添加。"), false);
            } else {
                ctx.getSource().sendSuccess(() -> Component.literal(
                        "§e[MCDuel] " + playerName + " 的收藏中没有当前卡池内的卡；已隐藏 " + hk + " 种 / "
                                + hc + " 张未导入卡（数据保留，不可用）。当前卡池 "
                                + CardStore.poolSize() + " 张；/mcduel cards info 查看。"), false);
            }
            return 0;
        }
        final int kinds = allowed.size();
        int total = 0;
        for (Map.Entry<Integer, Integer> entry : allowed) {
            total += entry.getValue();
        }
        final int fk = kinds;
        final int ft = total;
        final int fhk = hiddenKinds;
        final int fhc = hiddenCards;
        ctx.getSource().sendSuccess(() -> Component.literal(
                "§e[MCDuel] " + playerName + " 的收藏（当前卡池内）：" + fk + " 种 / 共 " + ft + " 张"
                        + (fhk > 0 ? "；已隐藏 " + fhk + " 种 / " + fhc + " 张未导入卡（数据保留，不可用）" : "")),
                false);
        for (Map.Entry<Integer, Integer> entry : allowed) {
            final int cardId = entry.getKey();
            final int count = entry.getValue();
            ctx.getSource().sendSuccess(() -> Component.literal("  §f" + CardStore.messageName(cardId) + " §7×" + count), false);
        }
        return kinds;
    }

    // -- /mcduel collection give <cardId> [count] ---------------------------
    private static int give(CommandContext<CommandSourceStack> ctx, int count) throws CommandSyntaxException {
        ServerPlayer player = ctx.getSource().getPlayerOrException();
        final int cardId = IntegerArgumentType.getInteger(ctx, "cardId");
        if (!CardStore.hasCard(cardId)) {
            ctx.getSource().sendFailure(Component.literal(
                    "§c[MCDuel] " + CardStore.messageName(cardId) + "未导入/不在当前卡池（config/mcduel/cards），无法添加；"
                            + "请先导入含该卡的卡包（当前卡池 " + CardStore.poolSize() + " 张；/mcduel cards info）。"));
            return 0;
        }
        CollectionData data = CollectionData.get(ctx.getSource().getServer());
        data.addCard(player.getUUID(), cardId, count);
        final int now = data.count(player.getUUID(), cardId);
        ctx.getSource().sendSuccess(() -> Component.literal(
                "§a[MCDuel] 收藏 +" + count + "：" + CardStore.messageName(cardId) + "（现有 " + now + " 张）"), false);
        return now;
    }

    private static int giveAll(CommandContext<CommandSourceStack> ctx, int copies) throws CommandSyntaxException {
        var target = net.minecraft.commands.arguments.EntityArgument.getPlayer(ctx, "player");
        var pool = CardStore.allowedIds();
        if (pool.isEmpty()) {
            ctx.getSource().sendFailure(Component.literal("请先给主机导入卡包。"));
            return 0;
        }
        var data = CollectionData.get(ctx.getSource().getServer());
        for (int id : pool) data.addCard(target.getUUID(), id, copies);
        ctx.getSource().sendSuccess(() -> Component.literal("已给 " + target.getScoreboardName() + " 发放 " + pool.size() + " 种卡，每种 " + copies + " 张。"), true);
        target.sendSystemMessage(Component.literal("已收到全卡池，每种 " + copies + " 张，打开决斗者信息终端查看。"));
        return pool.size();
    }

    // -- /mcduel collection seed --------------------------------------------
    private static int seed(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        ServerPlayer player = ctx.getSource().getPlayerOrException();
        CollectionData data = CollectionData.get(ctx.getSource().getServer());
        boolean granted = data.seedStarter(player.getUUID());
        if (granted) {
            int[] allowed = CollectionData.allowedStarterIds();
            if (allowed.length == 0) {
                ctx.getSource().sendSuccess(() -> Component.literal(
                        "§e[MCDuel] 已记录初始收藏发放；当前卡池没有任何 starter 卡（未导入/不在卡池，未补发；"
                                + "以后导入也不会回补）。"), false);
            } else {
                var names = new java.util.StringJoiner("、");
                for (int cardId : allowed) names.add(CardStore.messageName(cardId));
                final int n = allowed.length;
                ctx.getSource().sendSuccess(() -> Component.literal(
                        "§a[MCDuel] 已发放初始收藏（仅已导入 " + n + "/" + CollectionData.STARTER_CARDS.length
                                + " 张；未导入 starter 不补发）：" + names), false);
            }
        } else {
            ctx.getSource().sendSuccess(() -> Component.literal(
                    "§e[MCDuel] 初始收藏已经发放过（每个世界、每个玩家仅一次；未导入 starter 不回补）。"), false);
        }
        return granted ? 1 : 0;
    }

    // -- /mcduel card materialize <cardId> [count] --------------------------
    private static int materialize(CommandContext<CommandSourceStack> ctx, int count) throws CommandSyntaxException {
        ServerPlayer player = ctx.getSource().getPlayerOrException();
        final int cardId = IntegerArgumentType.getInteger(ctx, "cardId");
        CollectionData data = CollectionData.get(ctx.getSource().getServer());
        // Shared with the collection GUI handler (removeCard + unique serial + CardItem).
        final CollectionActions.MaterializeResult result =
                CollectionActions.materialize(data, player, cardId, count);
        if (!result.ok()) {
            if (result.notInPool()) {
                ctx.getSource().sendFailure(Component.literal(
                        "§c[MCDuel] " + CardStore.messageName(cardId) + "未导入/不在当前卡池（config/mcduel/cards），无法物品化；"
                                + "旧收藏保留但不可用。"));
            } else if ("reserved".equals(result.error())) {
                ctx.getSource().sendFailure(Component.literal("卡片已被卡组占用，请先从卡组移除并保存。"));
            } else if (result.serials().isEmpty()) {
                ctx.getSource().sendFailure(Component.literal(
                        "§c[MCDuel] 收藏中 " + CardStore.messageName(cardId) + "只有 " + result.have() + " 张，无法物品化 " + count
                                + " 张（未做任何改动）。"));
            } else {
                // Unreachable on the server thread after the count check; kept as a guard.
                ctx.getSource().sendFailure(Component.literal(
                        "§c[MCDuel] 物品化中断：" + CardStore.messageName(cardId) + "收藏数量不足。"));
            }
            return 0;
        }
        final int left = result.left();
        final int droppedFinal = result.dropped();
        final String serialText = CollectionActions.serialText(result.serials());
        ctx.getSource().sendSuccess(() -> Component.literal(
                "§a[MCDuel] 已物品化 " + CardStore.messageName(cardId) + "×" + count + "（序列: " + serialText
                        + "）；收藏剩余 " + left + " 张"
                        + (droppedFinal > 0 ? "；背包已满，" + droppedFinal + " 张掉落在脚边" : "")), false);
        return count;
    }

    // -- /mcduel card redeem (card in main hand) ----------------------------
    private static int redeem(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        ServerPlayer player = ctx.getSource().getPlayerOrException();
        ItemStack stack = player.getMainHandItem();
        if (!(stack.getItem() instanceof CardItem)) {
            ctx.getSource().sendFailure(Component.literal(
                    "§c[MCDuel] 主手不是 mcduel:card 卡牌物品；请先把卡牌拿在主手（也可直接右键使用卡牌）。"));
            return 0;
        }
        return CardItem.redeem(ctx.getSource().getServer(), player, stack) ? 1 : 0;
    }
}
