package com.mcduel.item;

import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.material.PushReaction;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.registries.DeferredBlock;
import java.util.function.Supplier;
import net.neoforged.neoforge.registries.DeferredItem;
import net.neoforged.neoforge.registries.DeferredRegister;

/**
 * Registered items:
 * <ul><li>{@code mcduel:duelist_terminal} - deck and collection access.</li></ul>
 * <ul>
 *   <li>{@code mcduel:card} - one generic card item carrying cardId + unique serial in
 *       its {@code custom_data} component ({@link CardItem});</li>
 *   <li>{@code mcduel:duel_disk} - a display/tooltip item ({@link DuelDiskItem}).</li>
 * </ul>
 * The 15k card pool is data ({@link com.mcduel.collection.CollectionData}), never items.
 */
public final class McDuelItems {
    public static final String MOD_ID = "mcduel";
    public static final DeferredRegister.Items ITEMS = DeferredRegister.createItems(MOD_ID);

    private static final DeferredRegister.Blocks BLOCKS = DeferredRegister.createBlocks(MOD_ID);
    private static final DeferredRegister<BlockEntityType<?>> ENTITIES = DeferredRegister.create(Registries.BLOCK_ENTITY_TYPE, MOD_ID);
    public static final DeferredBlock<BoosterBoxBlock> BOX_BLOCK = BLOCKS.register("booster_box", () ->
            new BoosterBoxBlock(BlockBehaviour.Properties.of().strength(.45f).sound(SoundType.BAMBOO_WOOD)
                    .noOcclusion().noLootTable().pushReaction(PushReaction.BLOCK)));
    public static final Supplier<BlockEntityType<BoosterBoxEntity>> BOX_ENTITY = ENTITIES.register("booster_box", () ->
            BlockEntityType.Builder.of(BoosterBoxEntity::new, BOX_BLOCK.get()).build(null));
    public static final DeferredItem<BoosterBoxItem> BOX = ITEMS.register("booster_box", () -> new BoosterBoxItem(BOX_BLOCK.get()));

    public static final DeferredItem<StructureBoxItem> STRUCTURE =
            ITEMS.register("structure_box", () -> new StructureBoxItem(new Item.Properties().stacksTo(64)));

    public static final DeferredItem<BoosterItem> BOOSTER =
            ITEMS.register("booster", () -> new BoosterItem(new Item.Properties().stacksTo(64)));

    public static final DeferredItem<CardItem> CARD =
            ITEMS.register("card", () -> new CardItem(new Item.Properties().stacksTo(1)));

    public static final DeferredItem<DuelistTerminalItem> TERMINAL =
            ITEMS.register("duelist_terminal", () -> new DuelistTerminalItem(new Item.Properties().stacksTo(1)));

    public static final DeferredItem<DuelDiskItem> DUEL_DISK =
            ITEMS.register("duel_disk", () -> new DuelDiskItem(new Item.Properties().stacksTo(1)));

    public static final DeferredItem<DuelDiskItem> DM_DUEL_DISK =
            ITEMS.register("dm_duel_disk", () -> new DuelDiskItem(new Item.Properties().stacksTo(1)));

    public static final DeferredItem<DuelDiskItem> RED_DUEL_DISK =
            ITEMS.register("red_duel_disk", () -> new DuelDiskItem(new Item.Properties().stacksTo(1)));

    public static final DeferredItem<DuelDiskItem> JACK_ATLAS_DUEL_DISK =
            ITEMS.register("jack_atlas_duel_disk", () -> new DuelDiskItem(new Item.Properties().stacksTo(1)));

    public static final DeferredItem<DuelDiskItem> V6_DUEL_DISK =
            ITEMS.register("v6_duel_disk", () -> new DuelDiskItem(new Item.Properties().stacksTo(1)));

    private static final DeferredRegister<CreativeModeTab> TABS =
            DeferredRegister.create(Registries.CREATIVE_MODE_TAB, MOD_ID);

    private McDuelItems() {
    }

    /** Called from the mod constructor with the mod event bus. */
    public static void register(IEventBus modBus) {
        BLOCKS.register(modBus);
        ENTITIES.register(modBus);
        ITEMS.register(modBus);
        NeoForge.EVENT_BUS.addListener(BoosterBoxBlock::allowSneakOpen);
        TABS.register("mcduel", () -> CreativeModeTab.builder()
                .title(Component.translatable("itemGroup.mcduel"))
                .icon(() -> new ItemStack(DM_DUEL_DISK.get()))
                .displayItems((parameters, output) -> {
                    output.accept(DUEL_DISK.get());
                    output.accept(DM_DUEL_DISK.get());
                    output.accept(RED_DUEL_DISK.get());
                    output.accept(JACK_ATLAS_DUEL_DISK.get());
                    output.accept(V6_DUEL_DISK.get());
                    output.accept(TERMINAL.get());
                    // Item pickers index creative entries. Publish the untagged variants first.
                    output.accept(CARD.get());
                    output.accept(BOOSTER.get());
                    output.accept(BOX.get());
                    output.accept(STRUCTURE.get());
                    output.accept(CARD.get().collectionShortcut());
                }).build());
        TABS.register(modBus);
    }
}
