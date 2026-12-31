package com.mcduel.mixin;

import com.mcduel.item.DuelDiskItem;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.model.PlayerModel;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Move the arm before PlayerModel copies it to the sleeve and the held/Curios layers follow it. */
@Mixin(HumanoidModel.class)
abstract class DiskArmPose {
    @Inject(method="setupAnim(Lnet/minecraft/world/entity/LivingEntity;FFFFF)V", at=@At("TAIL"))
    private void mcduel$raiseDisk(LivingEntity entity, float walk, float speed, float age, float yaw,
                                  float pitch, CallbackInfo ci) {
        if (!((Object)this instanceof PlayerModel<?> model) || !(entity instanceof Player player)
                || age==0 || player.isSpectator() || player.isSwimming() || player.isFallFlying()
                || player.isSleeping() || player.isUsingItem()) return;
        var stack=DuelDiskItem.equipped(player);
        if (stack.isEmpty()) return;
        float partial=Math.clamp(age-player.tickCount,0f,1f);
        float lift=DuelDiskItem.visual(stack).lift(player.level().getGameTime(),partial);
        if (lift<=0) return;
        boolean left=player.getMainArm()==HumanoidArm.RIGHT;
        var arm=left?model.leftArm:model.rightArm;
        float side=left?1:-1;
        arm.xRot+=(-1.78f-arm.xRot)*lift;
        arm.yRot+=(side*.52f-arm.yRot)*lift;
        arm.zRot+=(-side*1.05f-arm.zRot)*lift;
    }
}
