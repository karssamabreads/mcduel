package com.mcduel.client;

import com.mcduel.item.CardData;
import com.mcduel.item.McDuelItems;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.BlockEntityWithoutLevelRenderer;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.client.resources.model.ModelResourceLocation;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.client.event.ModelEvent;
import net.neoforged.neoforge.client.extensions.common.IClientItemExtensions;
import net.neoforged.neoforge.client.extensions.common.RegisterClientExtensionsEvent;
import net.neoforged.neoforge.client.model.BakedModelWrapper;

/** Draw materialized cards from this viewer's card pack, never from a network image. */
final class HeldCardRenderer extends BlockEntityWithoutLevelRenderer {
    private static final ResourceLocation BACK = ResourceLocation.fromNamespaceAndPath("mcduel", "textures/arena/card_back.png");
    private static final float HALF_WIDTH = 0.5f * 400 / 580;

    private HeldCardRenderer(Minecraft mc) {
        super(mc.getBlockEntityRenderDispatcher(), mc.getEntityModels());
    }

    static void register(IEventBus bus) {
        bus.addListener(ModelEvent.ModifyBakingResult.class, event -> event.getModels().computeIfPresent(
                ModelResourceLocation.inventory(McDuelItems.CARD.getId()), (key, model) -> new HandViews(model)));
        bus.addListener(RegisterClientExtensionsEvent.class, event -> event.registerItem(new IClientItemExtensions() {
            private HeldCardRenderer renderer;

            @Override public BlockEntityWithoutLevelRenderer getCustomRenderer() {
                if (renderer == null) renderer = new HeldCardRenderer(Minecraft.getInstance());
                return renderer;
            }

            @Override public boolean applyForgeHandTransform(PoseStack pose, LocalPlayer player, HumanoidArm arm,
                    ItemStack stack, float partial, float equip, float swing) {
                int side = arm == HumanoidArm.RIGHT ? 1 : -1;
                float reach = (float) Math.sin(Math.PI * swing);
                pose.translate(side * (.279 - .035 * reach), -.115 - .52 * equip + .025 * reach, -.49 - .06 * reach);
                pose.mulPose(Axis.YP.rotationDegrees(-22 * side));
                pose.mulPose(Axis.XP.rotationDegrees(-12 - 10 * reach));
                pose.mulPose(Axis.ZP.rotationDegrees(7 * side));
                return true;
            }
        }, McDuelItems.CARD.get()));
    }

    /** Keep the original generated model, lighting and transforms for slots, drops and frames. */
    private static final class HandViews extends BakedModelWrapper<BakedModel> {
        private final BakedModel held;
        HandViews(BakedModel original) {
            super(original);
            held = new BakedModelWrapper<BakedModel>(original) {
                @Override public boolean isCustomRenderer() { return true; }
            };
        }
        @Override public BakedModel applyTransform(ItemDisplayContext view, PoseStack pose, boolean left) {
            return switch (view) {
                case FIRST_PERSON_LEFT_HAND, FIRST_PERSON_RIGHT_HAND, THIRD_PERSON_LEFT_HAND, THIRD_PERSON_RIGHT_HAND -> held;
                default -> originalModel.applyTransform(view, pose, left);
            };
        }
    }

    @Override public void renderByItem(ItemStack stack, ItemDisplayContext view, PoseStack pose,
                                       MultiBufferSource buffers, int light, int overlay) {
        CardData card = CardData.read(stack);
        var texture = card == null ? null : CollectionArt.HELD.texture(card.cardId());
        boolean missing = card != null && texture == null && CollectionArt.HELD.unavailable(card.cardId());
        if (texture == null) texture = BACK;
        pose.pushPose();
        try {
            pose.translate(.5, .5, .5);
            float height = .267f;
            if (!view.firstPerson()) {
                int side = view == ItemDisplayContext.THIRD_PERSON_RIGHT_HAND ? 1 : -1;
                height = 5.25f / 16;
                // Anchor the middle of the bottom edge at the fingers, just in front of the hand.
                // The vanilla hand origin is at the front of the fist; offsets here are in model pixels.
                pose.translate(side * .5 / 16, .1 / 16, .25 / 16);
                pose.mulPose(Axis.XP.rotationDegrees(74));
                pose.mulPose(Axis.ZP.rotationDegrees(-14 * side));
                pose.mulPose(Axis.YP.rotationDegrees(8 * side));
                pose.translate(0, height / 2, 0);
            }
            pose.scale(height, height, height);
            // Keep the card readable at night while still responding to brighter surroundings.
            int lit = LightTexture.pack(Math.max(9, LightTexture.block(light)), LightTexture.sky(light));
            // Opposite winding and a fresh UV origin on each side keep text readable in both F5 views.
            for (int face = 0; face < 2; face++) {
                if (face == 1) pose.mulPose(Axis.YP.rotationDegrees(180));
                var sink = buffers.getBuffer(RenderType.entityCutout(texture));
                for (int i = 0; i < 4; i++) {
                    int u = i == 1 || i == 2 ? 1 : 0, v = i < 2 ? 1 : 0;
                    sink.addVertex(pose.last(), (2 * u - 1) * HALF_WIDTH, .5f - v, .003f)
                            .setColor(-1).setUv(u, v).setOverlay(overlay).setLight(lit).setNormal(pose.last(), 0, 0, 1);
                }
                if (missing) {
                    var font = Minecraft.getInstance().font;
                    pose.pushPose();
                    pose.translate(0, 0, .005);
                    pose.scale(.032f, -.032f, .032f);
                    font.drawInBatch("?", -font.width("?") / 2f, -4, 0xffffefae, false, pose.last().pose(),
                            buffers, Font.DisplayMode.NORMAL, 0, LightTexture.FULL_BRIGHT);
                    pose.popPose();
                }
            }
        } finally {
            pose.popPose();
        }
    }
}
