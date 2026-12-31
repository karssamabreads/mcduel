package com.mcduel.client;

import com.google.gson.JsonParser;
import com.mcduel.item.McDuelItems;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.logging.LogUtils;
import com.mojang.math.Axis;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.BlockEntityWithoutLevelRenderer;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.client.event.RegisterClientReloadListenersEvent;
import net.neoforged.neoforge.client.extensions.common.IClientItemExtensions;
import net.neoforged.neoforge.client.extensions.common.RegisterClientExtensionsEvent;

/** Original two-material terminal, with independent screen UVs and a readable display in either hand. */
final class TerminalRenderer extends BlockEntityWithoutLevelRenderer {
    private static final ResourceLocation ALLOY=id("textures/item/terminal_0.png"), SCREEN=id("textures/item/terminal_1.png");
    private static GxDiskModel.StaticLayer body,screen;
    private static ResourceLocation id(String path) { return ResourceLocation.fromNamespaceAndPath("mcduel",path); }
    private TerminalRenderer(Minecraft mc) { super(mc.getBlockEntityRenderDispatcher(),mc.getEntityModels()); }
    static void register(IEventBus bus) {
        bus.addListener(RegisterClientReloadListenersEvent.class,e->e.registerReloadListener((ResourceManagerReloadListener)TerminalRenderer::load));
        bus.addListener(RegisterClientExtensionsEvent.class,e->e.registerItem(new IClientItemExtensions() {
            private TerminalRenderer renderer;
            @Override public BlockEntityWithoutLevelRenderer getCustomRenderer() {
                if (renderer==null) renderer=new TerminalRenderer(Minecraft.getInstance());
                return renderer;
            }
            @Override public boolean applyForgeHandTransform(PoseStack p,LocalPlayer player,HumanoidArm arm,
                    ItemStack stack,float partial,float equip,float swing) {
                int side=arm==HumanoidArm.RIGHT?1:-1;
                float use=(float)Math.sin(Math.PI*swing);
                p.translate(side*(.225-.028*use),-.116-.49*equip+.023*use,-.475);
                // Change wrist angle, never mirror the printed screen when switching hands.
                p.mulPose(Axis.YP.rotationDegrees(-21*side));
                p.mulPose(Axis.XP.rotationDegrees(-13-7*use));
                p.mulPose(Axis.ZP.rotationDegrees(8*side));
                return true;
            }
        },McDuelItems.TERMINAL.get()));
    }
    private static void load(ResourceManager resources) {
        try (var reader=resources.openAsReader(id("gx/duelist_terminal.bbmodel"))) {
            var doc=JsonParser.parseReader(reader).getAsJsonObject();
            var frame=new GxDiskModel.StaticLayer(doc,0);
            screen=new GxDiskModel.StaticLayer(doc,1); body=frame;
        } catch (Exception ex) {
            LogUtils.getLogger().error("无法加载决斗者信息终端",ex);
        }
    }
    @Override public void renderByItem(ItemStack stack,ItemDisplayContext context,PoseStack p,MultiBufferSource buffers,int light,int overlay) {
        if (body==null) return;
        p.pushPose();
        p.translate(.5,.5,.5);
        float height;
        switch (context) {
            case FIRST_PERSON_LEFT_HAND,FIRST_PERSON_RIGHT_HAND -> height=.278f;
            case THIRD_PERSON_LEFT_HAND,THIRD_PERSON_RIGHT_HAND -> {
                int side=context==ItemDisplayContext.THIRD_PERSON_RIGHT_HAND?1:-1;
                p.translate(0,.084,.018);
                p.mulPose(Axis.YP.rotationDegrees(-10*side));
                p.mulPose(Axis.XP.rotationDegrees(46));
                height=.355f;
            }
            case GUI -> { p.mulPose(Axis.ZP.rotationDegrees(-13)); height=.89f; }
            case GROUND -> height=.43f;
            default -> height=.85f;
        }
        p.mulPose(Axis.YP.rotationDegrees(180));
        p.scale(height/16,height/16,height/16); p.translate(0,-8,0);
        body.draw(p,buffers.getBuffer(RenderType.entityCutoutNoCull(ALLOY)),light,overlay);
        screen.draw(p,buffers.getBuffer(RenderType.entityCutoutNoCull(SCREEN)),LightTexture.FULL_BRIGHT,overlay);
        p.popPose();
    }
}
