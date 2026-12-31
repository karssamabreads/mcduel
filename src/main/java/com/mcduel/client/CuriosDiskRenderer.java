package com.mcduel.client;

import com.mcduel.item.DuelDiskItem;
import com.mcduel.item.McDuelItems;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.ArmedModel;
import net.minecraft.client.model.EntityModel;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.RenderLayerParent;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;
import net.neoforged.neoforge.client.event.RenderHandEvent;
import net.neoforged.neoforge.common.NeoForge;
import top.theillusivec4.curios.api.SlotContext;
import top.theillusivec4.curios.api.client.CuriosRendererRegistry;
import top.theillusivec4.curios.api.client.ICurioRenderer;

/** Loaded only on a client with Curios. Both perspectives reuse the real GX item renderer. */
final class CuriosDiskRenderer implements ICurioRenderer {
    static void register(IEventBus bus) {
        bus.addListener(FMLClientSetupEvent.class,e->e.enqueueWork(()-> {
            CuriosRendererRegistry.register(McDuelItems.DUEL_DISK.get(),CuriosDiskRenderer::new);
            CuriosRendererRegistry.register(McDuelItems.DM_DUEL_DISK.get(),CuriosDiskRenderer::new);
            CuriosRendererRegistry.register(McDuelItems.RED_DUEL_DISK.get(),CuriosDiskRenderer::new);
            CuriosRendererRegistry.register(McDuelItems.JACK_ATLAS_DUEL_DISK.get(),CuriosDiskRenderer::new);
            CuriosRendererRegistry.register(McDuelItems.V6_DUEL_DISK.get(),CuriosDiskRenderer::new);
        }));
        NeoForge.EVENT_BUS.addListener(RenderHandEvent.class,CuriosDiskRenderer::firstPerson);
    }
    private static void firstPerson(RenderHandEvent event) {
        if (event.getHand()!=InteractionHand.OFF_HAND || event.getItemStack().getItem() instanceof DuelDiskItem) return;
        var mc=Minecraft.getInstance(); var p=mc.player;
        if (p==null || p.isSpectator() || p.getOffhandItem().getItem() instanceof DuelDiskItem) return;
        var disk=DuelDiskItem.equipped(p);
        long time=p.level().getGameTime();
        if (disk.isEmpty() || DuelDiskItem.visual(disk).lift(time,event.getPartialTick())<=0) return;
        HumanoidArm arm=p.getMainArm().getOpposite();
        boolean left=arm==HumanoidArm.LEFT;
        var pose=event.getPoseStack();
        pose.pushPose();
        GxDiskRenderer.wristPose(pose,arm,disk,time,event.getPartialTick(),0,event.getSwingProgress());
        mc.gameRenderer.itemInHandRenderer.renderItem(p,disk,left?ItemDisplayContext.FIRST_PERSON_LEFT_HAND:
                ItemDisplayContext.FIRST_PERSON_RIGHT_HAND,left,pose,event.getMultiBufferSource(),event.getPackedLight());
        pose.popPose();
        // Do not cancel or replace the actual offhand item (including shields and maps).
    }
    @Override public <T extends LivingEntity,M extends EntityModel<T>> void render(ItemStack disk,SlotContext slot,
            PoseStack pose,RenderLayerParent<T,M> parent,MultiBufferSource buffers,int light,
            float swing,float amount,float partial,float age,float yaw,float pitch) {
        if (!(slot.entity() instanceof Player p) || !(parent.getModel() instanceof ArmedModel model)
                || !slot.identifier().equals("duel_disk") || slot.index()!=0 || p.getOffhandItem().getItem() instanceof DuelDiskItem) return;
        HumanoidArm arm=p.getMainArm().getOpposite(); boolean left=arm==HumanoidArm.LEFT;
        pose.pushPose();
        model.translateToHand(arm,pose);
        pose.mulPose(Axis.XP.rotationDegrees(-90)); pose.mulPose(Axis.YP.rotationDegrees(180));
        pose.translate((left?-1:1)/16f,.125f,-.625f);
        Minecraft.getInstance().gameRenderer.itemInHandRenderer.renderItem(p,disk,left?ItemDisplayContext.THIRD_PERSON_LEFT_HAND:
                ItemDisplayContext.THIRD_PERSON_RIGHT_HAND,left,pose,buffers,light);
        pose.popPose();
    }
}
