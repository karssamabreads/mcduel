package com.mcduel.client;

import com.mcduel.item.DiskMotion;
import com.mcduel.item.DuelDiskItem;
import com.mcduel.item.McDuelItems;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import com.mojang.logging.LogUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.model.PlayerModel;
import net.minecraft.client.model.geom.ModelLayers;
import net.minecraft.client.resources.PlayerSkin;
import net.minecraft.world.entity.player.PlayerModelPart;
import net.minecraft.client.renderer.BlockEntityWithoutLevelRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.client.resources.model.ModelResourceLocation;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.client.event.ModelEvent;
import net.neoforged.neoforge.client.model.BakedModelWrapper;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.client.event.RegisterClientReloadListenersEvent;
import net.neoforged.neoforge.client.extensions.common.IClientItemExtensions;
import net.neoforged.neoforge.client.extensions.common.RegisterClientExtensionsEvent;

/** The hand layer already tracks the animated arm; mount the cuff relative to that layer. */
final class GxDiskRenderer extends BlockEntityWithoutLevelRenderer {
    private enum Style {
        GX("gx", "gx_white_wing", "duel_disk", 1.65f, 3.8f),
        RED("red", "gx_crimson", "red_duel_disk", 1.65f, 3.8f),
        DM("dm", "dm_disk_atlas", "dm_duel_disk", 1.55f, 3.5f),
        JACK("jack_atlas", "jack_atlas_disk_atlas", "jack_atlas_duel_disk", 1.85f, 2.45f),
        V6("v6", "v6_disk_atlas", "v6_duel_disk", 1.20f, 3.8f);

        final ResourceLocation path,atlas,icon;
        final float size, wristOffset;
        GxDiskModel model;
        Style(String folder,String texture,String item,float size,float wristOffset) {
            path=id(folder+"/duel_disk.bbmodel");
            atlas=id("textures/item/"+texture+".png");
            icon=id("textures/item/"+item+".png");
            this.size=size;
            this.wristOffset=wristOffset;
        }
        // Put the original cuff centre at the origin. Never reshape the mesh to fit the arm.
        void alignCuff(PoseStack pose) {
            switch (this) {
                case GX, RED -> pose.translate(2.90336,-8,0);
                case DM -> pose.translate(0,-6,-2.35);
                case JACK -> {
                    pose.mulPose(Axis.ZP.rotationDegrees(15));
                    pose.translate(-.73639,-2.55045,-1.168);
                }
                case V6 -> pose.translate(0,-10,-2.47);
            }
        }
        void mount(PoseStack pose) {
            // Seat Jack's narrow plate a little off-centre so the front strap clears the sleeve.
            pose.translate(-wristOffset,this==JACK?.32f:0,0);
            pose.scale(size,size,size);
            alignCuff(pose);
        }
        static Style of(ItemStack stack) {
            if (stack.is(McDuelItems.DM_DUEL_DISK.get())) return DM;
            if (stack.is(McDuelItems.RED_DUEL_DISK.get())) return RED;
            if (stack.is(McDuelItems.JACK_ATLAS_DUEL_DISK.get())) return JACK;
            if (stack.is(McDuelItems.V6_DUEL_DISK.get())) return V6;
            return GX;
        }
    }
    private static ResourceLocation id(String path) { return ResourceLocation.fromNamespaceAndPath("mcduel",path); }
    private GxDiskRenderer(Minecraft mc) { super(mc.getBlockEntityRenderDispatcher(),mc.getEntityModels()); }

    static void register(IEventBus bus) {
        bus.addListener(RegisterClientReloadListenersEvent.class,e->e.registerReloadListener(
                (net.minecraft.server.packs.resources.ResourceManagerReloadListener)GxDiskRenderer::load));
        // GUI is projected with the authored display already. Worn disks follow the animated
        // wrist instead of receiving a second, static hand transform on top of that pose.
        bus.addListener(ModelEvent.ModifyBakingResult.class,e->e.getModels().computeIfPresent(
                ModelResourceLocation.inventory(McDuelItems.DUEL_DISK.getId()),(key,original)->new BakedModelWrapper<>(original) {
                    @Override public BakedModel applyTransform(ItemDisplayContext context,PoseStack pose,boolean left) {
                        if (context==ItemDisplayContext.GUI || context.firstPerson() || onArm(context)) return this;
                        return super.applyTransform(context,pose,left);
                    }
                }));
        bus.addListener(RegisterClientExtensionsEvent.class,e->e.registerItem(new IClientItemExtensions() {
            private GxDiskRenderer renderer;
            @Override public BlockEntityWithoutLevelRenderer getCustomRenderer() {
                if (renderer==null) renderer=new GxDiskRenderer(Minecraft.getInstance());
                return renderer;
            }
            @Override public boolean applyForgeHandTransform(PoseStack poses,LocalPlayer player,HumanoidArm arm,
                    ItemStack stack,float partial,float equip,float swing) {
                wristPose(poses,arm,stack,player.level().getGameTime(),partial,equip,swing);
                return true;
            }
        },McDuelItems.DUEL_DISK.get(),McDuelItems.DM_DUEL_DISK.get(),McDuelItems.RED_DUEL_DISK.get(),
                McDuelItems.JACK_ATLAS_DUEL_DISK.get(),McDuelItems.V6_DUEL_DISK.get()));
    }
    private static boolean onArm(ItemDisplayContext context) {
        return context==ItemDisplayContext.THIRD_PERSON_LEFT_HAND || context==ItemDisplayContext.THIRD_PERSON_RIGHT_HAND;
    }
    static void wristPose(PoseStack poses,HumanoidArm arm,ItemStack stack,long time,float partial,float equip,float swing) {
        // Finish lifting the folded disk before playing the supplied deployment clip.
        float down=1-DuelDiskItem.visual(stack).lift(time,partial);
        if (arm==HumanoidArm.RIGHT) poses.scale(-1,1,1);
        // Frame the wrist, not the bounds of the blade. Long tips can leave the screen.
        double height=switch (Style.of(stack)) {
            case JACK -> -.232;
            case V6 -> -.350;
            case DM -> -.332;
            case GX -> -.433;
            case RED -> -.381;
        };
        poses.translate(-.09-.18*down,height-.49*down-.45*equip-.022*Math.sin(swing*Math.PI),-.56);
        poses.mulPose(Axis.XP.rotationDegrees(113));
        poses.mulPose(Axis.YP.rotationDegrees(-7));
        poses.mulPose(Axis.ZP.rotationDegrees(-21));
    }
    // Private vanilla arm meshes: never change the pose or visibility of the shared player renderer.
    private static PlayerModel<LocalPlayer> wideArms,slimArms;
    private static void load(ResourceManager resources) {
        wideArms=slimArms=null;
        for (Style style:Style.values()) style.model=loadModel(resources,style.path);
    }
    private static void firstPersonArm(Minecraft mc,boolean left,PoseStack pose,MultiBufferSource buffers,int light,int overlay) {
        var player=mc.player;
        if (player==null || player.isInvisible() || player.isSpectator()) return;
        var skin=player.getSkin();
        boolean slim=skin.model()==PlayerSkin.Model.SLIM;
        if (slim && slimArms==null) slimArms=new PlayerModel<>(mc.getEntityModels().bakeLayer(ModelLayers.PLAYER_SLIM),true);
        if (!slim && wideArms==null) wideArms=new PlayerModel<>(mc.getEntityModels().bakeLayer(ModelLayers.PLAYER),false);
        var model=slim?slimArms:wideArms;
        var arm=left?model.leftArm:model.rightArm;
        var sleeve=left?model.leftSleeve:model.rightSleeve;
        pose.pushPose();
        // Same wrist coordinates as third person: fingertips at X=0, sleeve centred in the band.
        pose.scale(16,16,left?16:-16);
        pose.mulPose(Axis.XP.rotationDegrees(90));
        pose.mulPose(Axis.ZP.rotationDegrees(-90));
        float centre=(left?1:-1)*(slim?.5f:1f);
        arm.setPos(-centre,-10,0);
        arm.render(pose,buffers.getBuffer(RenderType.entityCutoutNoCull(skin.texture())),light,overlay);
        if (player.isModelPartShown(left?PlayerModelPart.LEFT_SLEEVE:PlayerModelPart.RIGHT_SLEEVE)) {
            sleeve.setPos(-centre,-10,0);
            sleeve.render(pose,buffers.getBuffer(RenderType.entityTranslucent(skin.texture())),light,overlay);
        }
        pose.popPose();
    }
    private static GxDiskModel loadModel(ResourceManager resources,ResourceLocation path) {
        try (var reader=resources.openAsReader(path)) {
            return new GxDiskModel(reader);
        } catch (Exception ex) {
            LogUtils.getLogger().error("决斗盘模型 {} 加载失败，保留物品图标",path,ex);
            return null;
        }
    }
    @Override public void renderByItem(ItemStack stack,ItemDisplayContext context,PoseStack pose,
                                       MultiBufferSource buffers,int light,int overlay) {
        var mc=Minecraft.getInstance();
        long time=mc.level==null?0:mc.level.getGameTime();
        float partial=mc.getTimer().getGameTimeDeltaPartialTick(false);
        boolean arm=onArm(context);
        var style=Style.of(stack);
        var model=style.model;
        var motion=arm||context.firstPerson()?DuelDiskItem.visual(stack):DiskMotion.FOLDED;
        if (context.firstPerson() && motion.lift(time,partial)<=0) return;
        // Avoid rebuilding the full mesh for every hotbar / inventory slot.
        if (context==ItemDisplayContext.GUI || model==null) {
            var sink=buffers.getBuffer(RenderType.entityCutoutNoCull(style.icon));
            for (int i=0;i<4;i++) {
                int x=(i==1||i==2)?1:0, y=i<2?0:1;
                sink.addVertex(pose.last(),x,y,.5f).setColor(-1).setUv(x,1-y).setOverlay(overlay).setLight(light)
                        .setNormal(pose.last(),0,0,1);
            }
            return;
        }
        pose.pushPose();
        pose.translate(.5,.5,.5);
        if (arm) {
            // Hand pivot is two pixels ahead of the wrist. +X follows the forearm, -Z faces out.
            pose.translate(0,-2/16f,0);
            pose.mulPose(Axis.YP.rotationDegrees(90));
            if (context==ItemDisplayContext.THIRD_PERSON_RIGHT_HAND) pose.scale(1,1,-1);
            pose.scale(1/16f,1/16f,1/16f);
            style.mount(pose);
        } else if (context.firstPerson()) {
            // A single camera scale for the whole arm and disk; the mount is identical in both views.
            float scale=.62f/16;
            pose.scale(scale,scale,scale);
            firstPersonArm(mc,context==ItemDisplayContext.FIRST_PERSON_LEFT_HAND,pose,buffers,light,overlay);
            style.mount(pose);
        } else if (style==Style.GX) {
            // Free-format origin: add (8,0,8) in model units, then centre the Java item.
            pose.scale(1/16f,1/16f,1/16f);
            pose.translate(0,-8,0);
            motion=DiskMotion.DEPLOYED;
        } else {
            pose.mulPose(Axis.YP.rotationDegrees(180));
            float scale=(context==ItemDisplayContext.GROUND?.85f:1.3f)/16;
            pose.scale(scale,scale,scale);
            pose.translate(0,0,2.5);
            style.alignCuff(pose);
        }
        var layer=style==Style.V6?RenderType.entityTranslucent(style.atlas):RenderType.entityCutoutNoCull(style.atlas);
        model.render(motion,time,partial,pose,buffers.getBuffer(layer),light,overlay);
        pose.popPose();
    }
}
