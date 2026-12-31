package com.mcduel.collection;

import com.mcduel.card.CardStore;
import com.mcduel.card.DeckBook;
import com.mcduel.item.*;
import com.mcduel.network.BoosterWire;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import java.util.UUID;

final class RewardCommands {
    private RewardCommands() {}

    static void attach(LiteralArgumentBuilder<CommandSourceStack> root) {
        root.then(Commands.literal("nbt").executes(RewardCommands::inspect));
        for (var type:RewardItem.values()) {
            root.then(Commands.literal(type.command).requires(s->s.hasPermission(2))
                    .then(Commands.argument("number",IntegerArgumentType.integer(1))
                            .suggests((ctx,b)->{
                                if (type==RewardItem.STRUCTURE) {
                                    var data=DeckData.structures(ctx.getSource().getServer());
                                    for (var e:data.book(DeckBook.NONE).entries()) suggest(b,data.structureNumber(e.id()),e.name());
                                } else BoosterWire.forEachNumber((n,name)->suggest(b,n,name));
                                return b.buildFuture();
                            })
                            .then(Commands.argument("targets",EntityArgument.entities())
                                    .executes(ctx->give(ctx,type,1))
                                    .then(Commands.argument("count",IntegerArgumentType.integer(1,64))
                                            .executes(ctx->give(ctx,type,IntegerArgumentType.getInteger(ctx,"count")))))));
        }
    }
    private static void suggest(SuggestionsBuilder b,int number,String name) {
        if (number>0 && Integer.toString(number).startsWith(b.getRemaining())) b.suggest(number,Component.literal(name));
    }
    private static int fail(CommandSourceStack source,String message) {
        source.sendFailure(Component.literal(message));
        return 0;
    }
    private static int give(CommandContext<CommandSourceStack> ctx,RewardItem type,int count) throws CommandSyntaxException {
        var source=ctx.getSource();
        int number=IntegerArgumentType.getInteger(ctx,"number");
        UUID id;
        String name,problem;
        try {
            if (type==RewardItem.STRUCTURE) {
                var recipe=DeckData.structures(source.getServer()).structureByNumber(number);
                if (recipe==null) return fail(source,"找不到预组编号 "+number);
                id=recipe.id(); name=recipe.name();
                var pool=CardStore.snapshot();
                problem=pool.deckError.isEmpty()?recipe.deck().check(pool.rules,false):pool.deckError;
            } else {
                var pack=BoosterWire.byNumber(number);
                if (pack==null) return fail(source,"找不到卡包或卡盒编号 "+number);
                id=UUID.fromString(pack.id()); name=pack.name(); problem=BoosterWire.problem(pack);
            }
        } catch (IllegalArgumentException ex) { return fail(source,ex.getMessage()); }
        if (!problem.isEmpty()) return fail(source,"「"+name+"」暂不能发放："+problem);
        // Accept @e (including selectors with entity filters) but never award non-players.
        var targets=EntityArgument.getEntities(ctx,"targets").stream().filter(ServerPlayer.class::isInstance)
                .map(ServerPlayer.class::cast).toList();
        if (targets.isEmpty()) return fail(source,"目标中没有在线玩家，未发放物品");
        ItemStack reward=type.create(id,count);
        int sent=0;
        for (var player:targets) {
            var stack=reward.copy();
            // Avoid creative inventory silently consuming overflow. Drop one intact stack instead.
            if (BoosterBoxItem.fits(player,stack)) player.getInventory().add(stack);
            if (!stack.isEmpty()) {
                var dropped=player.drop(stack,false);
                if (dropped==null) {
                    source.sendFailure(Component.literal(player.getScoreboardName()+" 的物品未能放入背包或掉落"));
                    continue;
                }
                dropped.setNoPickUpDelay(); dropped.setTarget(player.getUUID());
                player.sendSystemMessage(Component.literal("背包空间不足，「"+name+"」已掉落在脚边"));
            }
            player.inventoryMenu.broadcastChanges();
            sent++;
        }
        String result="已向 "+sent+" 名玩家发放"+type.label+" #"+number+"「"+name+"」，每人 ×"+count;
        if (sent>0) source.sendSuccess(()->Component.literal(result),true);
        return sent;
    }
    private static Component copy(String label,String value) {
        return Component.literal("[复制"+label+"]").withStyle(style->style.withColor(ChatFormatting.AQUA)
                .withClickEvent(new ClickEvent(ClickEvent.Action.COPY_TO_CLIPBOARD,value))
                .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT,Component.literal("点击复制"+label))));
    }
    private static int inspect(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        var source=ctx.getSource();
        var player=source.getPlayerOrException();
        var stack=player.getMainHandItem();
        if (!stack.is(McDuelItems.CARD.get()) && !stack.is(McDuelItems.BOOSTER.get())
                && !stack.is(McDuelItems.BOX.get()) && !stack.is(McDuelItems.STRUCTURE.get()))
            return fail(source,"请把卡片、卡包、卡盒或预组盒拿在主手");
        String components=RewardItem.componentTag(stack,player.registryAccess());
        String tag=RewardItem.customTag(stack);
        String full=stack.save(player.registryAccess()).toString();
        if (components.length()>30000 || full.length()>30000 || tag.length()>30000)
            return fail(source,"该物品标签过长，无法在聊天栏复制");
        player.sendSystemMessage(Component.literal("主手物品 NBT："+full));
        player.sendSystemMessage(Component.literal("自定义标签："+tag));
        player.sendSystemMessage(Component.empty().append(copy("FTB 直贴标签",components))
                .append("  ").append(copy("自定义标签",tag)).append("  ").append(copy("完整物品 NBT",full)));
        return 1;
    }
}
