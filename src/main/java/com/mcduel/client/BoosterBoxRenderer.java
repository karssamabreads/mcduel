package com.mcduel.client;

import com.google.gson.*;
import com.mcduel.item.*;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.*;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.client.event.EntityRenderersEvent;
import net.neoforged.neoforge.client.event.RegisterClientReloadListenersEvent;
import net.neoforged.neoforge.client.extensions.common.*;
import static com.mcduel.client.GxDiskModel.StaticLayer;

/** Fold the original display back down over the tray for the sealed item. Units are model pixels. */
final class BoosterBoxRenderer extends BlockEntityWithoutLevelRenderer implements BlockEntityRenderer<BoosterBoxEntity> {
    private static ResourceLocation id(String path) { return ResourceLocation.fromNamespaceAndPath("mcduel",path); }
    private static final ResourceLocation FOIL=id("textures/item/booster_box_0.png"), BLANK=id("textures/item/booster_box_1.png");
    private static StaticLayer tray,back,seal,frame,window,layer;
    private BoosterBoxRenderer(Minecraft mc) { super(mc.getBlockEntityRenderDispatcher(),mc.getEntityModels()); }
    static void register(IEventBus bus) {
        bus.addListener(RegisterClientReloadListenersEvent.class,e->e.registerReloadListener((ResourceManagerReloadListener)resources->{
            try (var r=resources.openAsReader(id("gx/booster_box.bbmodel"))) {
                bake(JsonParser.parseReader(r).getAsJsonObject());
            } catch (Exception ex) { com.mojang.logging.LogUtils.getLogger().error("卡盒模型加载失败",ex); }
        }));
        bus.addListener(EntityRenderersEvent.RegisterRenderers.class,e->e.registerBlockEntityRenderer(McDuelItems.BOX_ENTITY.get(),
                context->new BoosterBoxRenderer(Minecraft.getInstance())));
        bus.addListener(RegisterClientExtensionsEvent.class,e->e.registerItem(new IClientItemExtensions() {
            private BoosterBoxRenderer instance;
            @Override public BlockEntityWithoutLevelRenderer getCustomRenderer() {
                if (instance==null) instance=new BoosterBoxRenderer(Minecraft.getInstance());
                return instance;
            }
            @Override public boolean applyForgeHandTransform(PoseStack p,LocalPlayer player,HumanoidArm arm,
                    ItemStack stack,float partial,float equip,float swing) {
                int side=arm==HumanoidArm.RIGHT?1:-1;
                p.translate(.24*side,-.14-.52*equip,-.57);
                p.mulPose(Axis.YP.rotationDegrees(-14*side));
                p.mulPose(Axis.XP.rotationDegrees(-7*(float)Math.sin(swing*Math.PI)));
                return true;
            }
        },McDuelItems.BOX.get()));
    }
    private static StaticLayer part(JsonObject doc,JsonArray pieces,int texture) {
        var section=new JsonObject(); section.add("textures",doc.get("textures")); section.add("elements",pieces);
        return new StaticLayer(section,texture);
    }
    private static void bake(JsonObject doc) {
        var shell=new JsonArray(); var arch=new JsonArray(); var plaque=new JsonArray(); var packet=new JsonArray();
        for (var element:doc.getAsJsonArray("elements")) {
            var piece=element.getAsJsonObject(); String name=piece.get("name").getAsString();
            switch(name) {
                case "圆拱折页","烫印铭牌","千年之眼" -> arch.add(piece);
                case "底边","底烫金" -> shell.add(piece);
                case "侧挡","前后挡" -> {
                    shell.add(piece);
                    // Extend just the inner liner down to the floor, not the printed exterior.
                    var liner=piece.deepCopy(); var from=liner.getAsJsonArray("from");
                    boolean side=name.equals("侧挡");
                    String inside=side?(from.get(0).getAsFloat()<0?"east":"west"):(from.get(2).getAsFloat()<0?"south":"north");
                    liner.getAsJsonObject("faces").keySet().removeIf(key->!key.equals(inside));
                    from.set(1,new JsonPrimitive(.20)); liner.getAsJsonArray("to").set(1,new JsonPrimitive(3.78));
                    shell.add(liner);
                }
                case "盒身","折边" -> {
                    if (name.equals("折边")) {
                        var sleeve=new JsonArray(); sleeve.add(piece);
                        seal=part(doc,sleeve,0);
                    }
                    // The source tray is solid. Remove the horizontal caps so stock can recede to its base.
                    var faces=piece.getAsJsonObject("faces"); faces.remove("up"); faces.remove("down"); shell.add(piece);
                }
                case "封装_0","压封" -> {
                    // One original foil layer including both crimped ends, centred below each visible pack.
                    var from=piece.getAsJsonArray("from");
                    if (from.get(0).getAsFloat()<0 && from.get(1).getAsFloat()<3.9f) packet.add(piece);
                }
                case "封装_1","内包","赤龙箔面" -> { }
                default -> plaque.add(piece);
            }
        }
        tray=part(doc,shell,0); back=part(doc,arch,0); frame=part(doc,plaque,0);
        window=part(doc,plaque,1); layer=part(doc,packet,0);
    }
    private static float ease(float f) {
        f=Math.clamp(f,0f,1f); return f*f*(3-2*f);
    }
    @Override public void render(BoosterBoxEntity box,float partial,PoseStack p,MultiBufferSource buffers,int light,int overlay) {
        p.pushPose(); p.translate(.5,0,.5);
        var dir=box.getBlockState().getValue(BoosterBoxBlock.FACING);
        p.mulPose(Axis.YP.rotationDegrees(180-dir.toYRot()));
        p.scale(.0625f,.0625f,.0625f);
        draw(p,buffers,light,overlay,box.packId(),box.progress(partial),box.remaining(),false);
        p.popPose();
    }
    @Override public void renderByItem(ItemStack stack,ItemDisplayContext context,PoseStack p,MultiBufferSource buffers,int light,int overlay) {
        p.pushPose(); p.translate(.5,.5,.5);
        float width=switch (context) {
            case FIRST_PERSON_LEFT_HAND,FIRST_PERSON_RIGHT_HAND -> .36f;
            case THIRD_PERSON_LEFT_HAND,THIRD_PERSON_RIGHT_HAND -> { p.translate(0,.09,.015); yield .47f; }
            case GUI -> .79f;
            case GROUND -> .49f;
            default -> .8f;
        };
        boolean gui=context==ItemDisplayContext.GUI;
        p.mulPose(Axis.XP.rotationDegrees(gui?47:28));
        p.mulPose(Axis.YP.rotationDegrees(gui?155:180));
        p.scale(width/16,width/16,width/16); p.translate(0,-2.65,0);
        draw(p,buffers,light,overlay,BoosterBoxItem.id(stack),0,BoosterBoxItem.SIZE,gui);
        p.popPose();
    }
    private static void draw(PoseStack p,MultiBufferSource buffers,int light,int overlay,String id,float t,int remaining,boolean gui) {
        if (layer==null) return;
        int cover=BoosterClient.cover(id);
        var material=RenderType.entityCutoutNoCull(FOIL);
        var out=buffers.getBuffer(material);
        tray.draw(p,out,light,overlay);
        // Rear crease: spring up, overshoot by four degrees, then settle against the back stop.
        float rise=ease((t-.34f)/.47f),settle=ease((t-.81f)/.19f);
        if (rise<1) {
            p.pushPose(); p.translate(0,.66,6.3*rise); p.scale(.995f,1,1-rise);
            seal.draw(p,out,light,overlay); p.popPose();
        }
        p.pushPose(); p.translate(0,4.76-.62*rise,6.14);
        p.mulPose(Axis.XP.rotationDegrees(-90+94*rise-4*settle));
        p.scale(1,1.52f-.52f*rise,1); p.translate(0,-4.14,-6.14);
        back.draw(p,out,light,overlay); p.popPose();
        // The framed cover lifts clear first, then docks on the upright display, still facing the customer.
        float tilt=ease(t/.38f),dock=ease((t-.65f)/.35f),lift=ease(t/.33f);
        float scale=1-.65f*tilt;
        p.pushPose(); p.translate(0,5.12+5.65*lift-.51*dock,9.45*dock-4*tilt);
        p.mulPose(Axis.XP.rotationDegrees(-90*tilt));
        p.scale(scale,1,scale); p.translate(0,-4.54,0);
        frame.draw(p,out,light,overlay);
        BoosterRenderer.drawWindow(window,cover,gui,BLANK,p,buffers,light,overlay);
        p.popPose();
        if (t==0 || remaining<=0) return;
        for (int i=0;i<2;i++) {
            int count=(remaining+1-i)/2;
            if (count==0) continue;
            float x=i==0?3.84f:-3.84f;
            float h=.27f+count*.264f;
            // A maximum of four crimped layers underneath the real pack mesh in each column.
            int layers=Math.ceilDiv(count-1,4);
            float stride=(h-.27f-.26f)/Math.max(layers,1);
            for (int j=0;j<layers;j++) {
                p.pushPose(); p.translate(x,.27+j*stride,0); p.scale(1,stride/.17f,1); p.translate(3.84,-3.8,0);
                layer.draw(p,buffers.getBuffer(material),light,overlay); p.popPose();
            }
            p.pushPose(); p.translate(x,h-.125,0);
            p.mulPose(Axis.XP.rotationDegrees(90)); p.scale(.47f,.39f,.12f); p.translate(0,-15,0);
            BoosterRenderer.drawPack(cover,false,p,buffers,light,overlay); p.popPose();
        }
    }
}
