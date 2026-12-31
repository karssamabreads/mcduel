package com.mcduel.item;

import com.mcduel.network.BoosterWire;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;

/** Only the host changes stock. Game time lets nearby viewers share one opening animation. */
public final class BoosterBoxEntity extends BlockEntity {
    public static final int OPEN_TICKS=24;
    private String packId="";
    private int remaining;
    private long openedAt=-1;
    public BoosterBoxEntity(BlockPos pos,BlockState state) { super(McDuelItems.BOX_ENTITY.get(),pos,state); }
    public String packId() { return packId; }
    public int remaining() { return remaining; }
    public float progress(float partial) {
        if (openedAt<0 || level==null) return 0;
        return Math.clamp((level.getGameTime()-openedAt+partial)/OPEN_TICKS,0f,1f);
    }
    void fill(String id) {
        packId=id; remaining=BoosterBoxItem.SIZE; openedAt=-1;
        sync();
    }
    private void sync() {
        setChanged();
        level.sendBlockUpdated(worldPosition,getBlockState(),getBlockState(),Block.UPDATE_CLIENTS);
    }
    void interact(Player p) {
        if (!(level instanceof ServerLevel server) || !(p instanceof ServerPlayer player)) return;
        if (!BoosterWire.usable(player,packId,()->{
            remaining=0; // onRemove must not refund a deleted box or its remaining packs.
            server.removeBlock(worldPosition,false);
        })) return;
        if (openedAt<0) {
            if (!p.isSecondaryUseActive()) {
                p.displayClientMessage(Component.literal("潜行右键开封 · 共 "+remaining+" 包"),true); return;
            }
            openedAt=server.getGameTime();
            server.setBlock(worldPosition,getBlockState().setValue(BoosterBoxBlock.OPEN,true),Block.UPDATE_ALL);
            sync();
            server.playSound(null,worldPosition,SoundEvents.BOOK_PAGE_TURN,SoundSource.BLOCKS,1f,.72f);
            server.playSound(null,worldPosition,SoundEvents.BUNDLE_DROP_CONTENTS,SoundSource.BLOCKS,.75f,1.25f);
            var center=worldPosition.getCenter();
            server.sendParticles(ParticleTypes.WAX_OFF,center.x,center.y-.16,center.z,14,.28,.03,.24,.06);
            p.displayClientMessage(Component.literal("已开封 · 右键取包 · 剩余 "+remaining+" 包"),true);
            return;
        }
        if (progress(0)<1) return;
        if (remaining==0) { p.displayClientMessage(Component.literal("卡盒已空"),true); return; }
        if (p.isSecondaryUseActive()) { p.displayClientMessage(Component.literal("剩余 "+remaining+" 包 · 右键取包"),true); return; }
        var pack=BoosterItem.create(packId,1);
        if (!BoosterBoxItem.fits(p,pack) || !p.getInventory().add(pack)) {
            p.displayClientMessage(Component.literal("背包已满，未取出卡包"),true); return;
        }
        remaining--; sync(); p.inventoryMenu.broadcastChanges();
        server.playSound(null,worldPosition,SoundEvents.BUNDLE_REMOVE_ONE,SoundSource.BLOCKS,.7f,1.16f);
        p.displayClientMessage(Component.literal("已取出 1 包 · 剩余 "+remaining+" 包"),true);
    }
    ItemStack contentsOnBreak() {
        if (remaining<=0 || packId.isBlank()) return ItemStack.EMPTY;
        var drop=openedAt<0?BoosterBoxItem.create(packId,1):BoosterItem.create(packId,remaining);
        remaining=0;
        return drop;
    }
    @Override protected void saveAdditional(CompoundTag tag,HolderLookup.Provider lookup) {
        super.saveAdditional(tag,lookup);
        tag.putString("packId",packId); tag.putInt("remaining",remaining); tag.putLong("openedAt",openedAt);
    }
    @Override protected void loadAdditional(CompoundTag tag,HolderLookup.Provider lookup) {
        super.loadAdditional(tag,lookup);
        packId=tag.getString("packId"); remaining=Math.clamp(tag.getInt("remaining"),0,BoosterBoxItem.SIZE);
        openedAt=tag.contains("openedAt")?tag.getLong("openedAt"):-1;
    }
    @Override public CompoundTag getUpdateTag(HolderLookup.Provider lookup) { return saveCustomOnly(lookup); }
    @Override public ClientboundBlockEntityDataPacket getUpdatePacket() { return ClientboundBlockEntityDataPacket.create(this); }
}
