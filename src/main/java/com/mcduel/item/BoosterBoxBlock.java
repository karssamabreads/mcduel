package com.mcduel.item;

import com.mojang.serialization.MapCodec;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import net.minecraft.world.level.block.state.properties.DirectionProperty;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.shapes.*;
import net.neoforged.neoforge.common.util.TriState;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;

public final class BoosterBoxBlock extends BaseEntityBlock {
    private static final MapCodec<BoosterBoxBlock> CODEC=simpleCodec(BoosterBoxBlock::new);
    public static final DirectionProperty FACING=BlockStateProperties.HORIZONTAL_FACING;
    public static final BooleanProperty OPEN=BlockStateProperties.OPEN;
    private static final VoxelShape NS=box(0,0,1.6,16,5,14.4),EW=box(1.6,0,0,14.4,5,16);
    private static final VoxelShape[] DISPLAY={
            Shapes.or(NS,box(0,5,1.6,16,12.2,2.6)),Shapes.or(EW,box(13.4,5,0,14.4,12.2,16)),
            Shapes.or(NS,box(0,5,13.4,16,12.2,14.4)),Shapes.or(EW,box(1.6,5,0,2.6,12.2,16))};
    public BoosterBoxBlock(Properties properties) {
        super(properties);
        registerDefaultState(stateDefinition.any().setValue(FACING,Direction.NORTH).setValue(OPEN,false));
    }
    @Override protected MapCodec<BoosterBoxBlock> codec() { return CODEC; }
    @Override protected void createBlockStateDefinition(StateDefinition.Builder<Block,BlockState> b) { b.add(FACING,OPEN); }
    @Override public BlockState getStateForPlacement(BlockPlaceContext ctx) {
        return defaultBlockState().setValue(FACING,ctx.getHorizontalDirection().getOpposite());
    }
    @Override protected VoxelShape getShape(BlockState state,BlockGetter level,BlockPos pos,CollisionContext context) {
        var dir=state.getValue(FACING);
        return state.getValue(OPEN)?DISPLAY[dir.get2DDataValue()]:dir.getAxis()==Direction.Axis.Z?NS:EW;
    }
    @Override protected VoxelShape getCollisionShape(BlockState state,BlockGetter level,BlockPos pos,CollisionContext context) {
        return state.getValue(FACING).getAxis()==Direction.Axis.Z?NS:EW;
    }
    @Override protected RenderShape getRenderShape(BlockState state) { return RenderShape.ENTITYBLOCK_ANIMATED; }
    @Override public BoosterBoxEntity newBlockEntity(BlockPos pos,BlockState state) { return new BoosterBoxEntity(pos,state); }
    @Override public void setPlacedBy(Level level,BlockPos pos,BlockState state,LivingEntity placer,ItemStack stack) {
        if (!level.isClientSide && level.getBlockEntity(pos) instanceof BoosterBoxEntity box) box.fill(BoosterBoxItem.id(stack));
    }
    // Vanilla normally bypasses block interaction when crouching with a nonempty hand.
    public static void allowSneakOpen(PlayerInteractEvent.RightClickBlock e) {
        if (e.getUseBlock()==TriState.DEFAULT && e.getEntity().isSecondaryUseActive()
                && e.getLevel().getBlockState(e.getPos()).getBlock() instanceof BoosterBoxBlock) e.setUseBlock(TriState.TRUE);
    }
    @Override protected InteractionResult useWithoutItem(BlockState state,Level level,BlockPos pos,Player player,BlockHitResult hit) {
        if (!level.isClientSide && !player.isSpectator() && level.getBlockEntity(pos) instanceof BoosterBoxEntity box) box.interact(player);
        return InteractionResult.sidedSuccess(level.isClientSide);
    }
    @Override protected void onRemove(BlockState state,Level level,BlockPos pos,BlockState next,boolean moved) {
        // This is the only drop path. Switching to the display state must not spill the box.
        if (!state.is(next.getBlock()) && !level.isClientSide && level.getBlockEntity(pos) instanceof BoosterBoxEntity box) {
            var drop=box.contentsOnBreak();
            if (!drop.isEmpty()) popResource(level,pos,drop);
        }
        super.onRemove(state,level,pos,next,moved);
    }
}
