package com.mcduel.client;

import com.google.gson.JsonParser;
import com.mcduel.card.Boosters;
import com.mcduel.item.BoosterItem;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mcduel.item.McDuelItems;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.*;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.client.event.RegisterClientReloadListenersEvent;
import net.neoforged.neoforge.client.extensions.common.*;

/** The foil mesh and the independent 59x86 card surface from the supplied Blockbench model. */
final class BoosterRenderer extends BlockEntityWithoutLevelRenderer {
    private static ResourceLocation id(String path) { return ResourceLocation.fromNamespaceAndPath("mcduel",path); }
    private static final ResourceLocation FOIL=id("textures/item/booster_0.png"), BLANK=id("textures/item/booster_1.png");
    private static final ResourceLocation CASE=id("textures/item/structure_box_0.png"), SLOT=id("textures/item/structure_box_1.png");
    private static GxDiskModel.StaticLayer foil,window,box,slot;
    private BoosterRenderer(Minecraft mc) { super(mc.getBlockEntityRenderDispatcher(),mc.getEntityModels()); }
    static void register(IEventBus bus) {
        BoosterBoxRenderer.register(bus);
        bus.addListener(RegisterClientReloadListenersEvent.class,e->e.registerReloadListener((ResourceManagerReloadListener)resources->{
            try (var r=resources.openAsReader(id("gx/booster.bbmodel"))) {
                var doc=JsonParser.parseReader(r).getAsJsonObject();
                foil=new GxDiskModel.StaticLayer(doc,0); window=new GxDiskModel.StaticLayer(doc,1);
            } catch (Exception ex) { com.mojang.logging.LogUtils.getLogger().error("卡包模型加载失败",ex); }
            try (var r=resources.openAsReader(id("gx/structure_box.bbmodel"))) {
                var doc=JsonParser.parseReader(r).getAsJsonObject();
                // Blockbench rotated the printed top and bottom by half a turn.
                for (var element:doc.getAsJsonArray("elements")) for (var face:element.getAsJsonObject().getAsJsonObject("faces").entrySet()) {
                    var f=face.getValue().getAsJsonObject();
                    if (f.has("rotation") && f.get("rotation").getAsInt()==180) {
                        var uv=f.getAsJsonArray("uv");
                        for (int i=0;i<2;i++) { var a=uv.get(i); uv.set(i,uv.get(i+2)); uv.set(i+2,a); }
                    }
                }
                box=new GxDiskModel.StaticLayer(doc,0); slot=new GxDiskModel.StaticLayer(doc,1);
            } catch (Exception ex) { com.mojang.logging.LogUtils.getLogger().error("预组盒模型加载失败",ex); }
        }));
        bus.addListener(RegisterClientExtensionsEvent.class,e->e.registerItem(new IClientItemExtensions() {
            private BoosterRenderer instance;
            @Override public BlockEntityWithoutLevelRenderer getCustomRenderer() {
                if (instance==null) instance=new BoosterRenderer(Minecraft.getInstance());
                return instance;
            }
            @Override public boolean applyForgeHandTransform(PoseStack p,LocalPlayer player,HumanoidArm arm,
                    ItemStack stack,float partial,float equip,float swing) {
                int side=arm==HumanoidArm.RIGHT?1:-1;
                p.translate(.218*side,-.098-.52*equip,-.49);
                p.mulPose(Axis.YP.rotationDegrees(-19*side));
                p.mulPose(Axis.XP.rotationDegrees(-10-10*(float)Math.sin(swing*Math.PI)));
                p.mulPose(Axis.ZP.rotationDegrees(7*side)); return true;
            }
        },McDuelItems.BOOSTER.get(),McDuelItems.STRUCTURE.get()));
    }
    private record Window(int card,ResourceLocation base,ResourceLocation next,float fade) {}
    private static BoosterCarousel.State probe(int id) {
        if (CollectionArt.ICONS.texture(id)!=null) return BoosterCarousel.State.READY;
        return CollectionArt.ICONS.unavailable(id)?BoosterCarousel.State.MISSING:BoosterCarousel.State.LOADING;
    }
    private static ResourceLocation art(int card,boolean small,boolean rotating) {
        if (card<=0) return null;
        var texture=(small?CollectionArt.ICONS:CollectionArt.HELD).texture(card);
        // Use the preloaded thumbnail while a hand-held or placed model waits for the larger image.
        return texture==null && rotating && !small?CollectionArt.ICONS.texture(card):texture;
    }
    private static Window window(int cover,boolean small,ResourceLocation blank) {
        boolean rotating=cover==Boosters.ROTATING;
        var slide=rotating?BoosterClient.carousel.sample(RuleClient.library(),net.minecraft.Util.getMillis(),BoosterRenderer::probe)
                :new BoosterCarousel.Slide(cover,0,0);
        var base=art(slide.card(),small,rotating);
        var next=art(slide.next(),small,rotating);
        return new Window(slide.blend()<.5f?slide.card():slide.next(),base==null?blank:base,next,next==null?0:slide.blend());
    }
    // Only the printed window fades. Keep the foil, outline and any surrounding interface opaque.
    static void drawWindow(GxDiskModel.StaticLayer layer,int cover,boolean small,ResourceLocation blank,
                           PoseStack pose,MultiBufferSource buffers,int light,int overlay) {
        var pane=window(cover,small,blank);
        layer.draw(pose,buffers.getBuffer(RenderType.entityCutoutNoCull(pane.base)),light,overlay);
        if (pane.fade>0) layer.drawFaded(pose,buffers.getBuffer(RenderType.entityTranslucent(pane.next)),light,overlay,pane.fade);
    }
    // The front occupies pixels [0,760) of the foil atlas. The window spans y=12.16..25.92 of 30 units.
    static int front(GuiGraphics g,int card,int x,int y,int w,int h) {
        g.blit(FOIL,x,y,w,h,0f,0f,760,1500,1520,1500);
        int dx=Math.round(w*144f/760),dy=Math.round(h*204f/1500),pw=w-2*dx,ph=Math.round(h*688f/1500);
        var pane=window(card,h<100,BLANK);
        g.blit(pane.base,x+dx,y+dy,pw,ph,0f,0f,1,1,1,1);
        if (pane.fade>0) {
            RenderSystem.enableBlend(); RenderSystem.defaultBlendFunc();
            g.setColor(1,1,1,pane.fade);
            try { g.blit(pane.next,x+dx,y+dy,pw,ph,0f,0f,1,1,1,1); }
            finally { g.setColor(1,1,1,1); RenderSystem.disableBlend(); }
        }
        return pane.card;
    }
    @Override public void renderByItem(ItemStack stack,ItemDisplayContext context,PoseStack p,MultiBufferSource buffers,int light,int overlay) {
        boolean structure=stack.getItem() instanceof com.mcduel.item.StructureBoxItem;
        if (structure?(box==null || slot==null):(foil==null || window==null)) return;
        p.pushPose(); p.translate(.5,.5,.5);
        float height=switch (context) {
            case FIRST_PERSON_LEFT_HAND,FIRST_PERSON_RIGHT_HAND -> .32f;
            case THIRD_PERSON_LEFT_HAND,THIRD_PERSON_RIGHT_HAND -> {
                p.translate(0,.105,.022); p.mulPose(Axis.XP.rotationDegrees(47)); yield .42f;
            }
            case GUI -> { p.mulPose(Axis.ZP.rotationDegrees(-10)); yield .93f; }
            case GROUND -> .5f;
            default -> .92f;
        };
        boolean small=context==ItemDisplayContext.GUI;
        p.mulPose(Axis.YP.rotationDegrees(structure && small?160:180));
        float scale=height/(structure?15.69f:30);
        p.scale(scale,scale,scale); p.translate(0,structure?-7.845:-15,0);
        if (structure) {
            int card=com.mcduel.item.StructureBoxItem.cover(stack);
            var tex=card>0?(small?CollectionArt.ICONS:CollectionArt.HELD).texture(card):null;
            box.draw(p,buffers.getBuffer(RenderType.entityCutoutNoCull(CASE)),light,overlay);
            slot.draw(p,buffers.getBuffer(RenderType.entityCutoutNoCull(tex==null?SLOT:tex)),light,overlay);
        } else drawPack(BoosterClient.cover(BoosterItem.id(stack)),small,p,buffers,light,overlay);
        p.popPose();
    }
    static void drawPack(int card,boolean small,PoseStack p,MultiBufferSource buffers,int light,int overlay) {
        if (foil==null || window==null) return;
        foil.draw(p,buffers.getBuffer(RenderType.entityCutoutNoCull(FOIL)),light,overlay);
        drawWindow(window,card,small,BLANK,p,buffers,light,overlay);
    }
}
