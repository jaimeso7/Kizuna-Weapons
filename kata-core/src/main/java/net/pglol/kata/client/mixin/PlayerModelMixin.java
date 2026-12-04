package net.pglol.kata.client.mixin;

import net.minecraft.client.model.ModelPart;
import net.minecraft.client.render.entity.model.BipedEntityModel;
import net.minecraft.client.render.entity.model.PlayerEntityModel;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.entity.LivingEntity;
import net.minecraft.util.Arm;
import net.pglol.kata.client.Rig;
import net.pglol.kata.rig.Bone;
import net.pglol.kata.rig.Pose;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * The player model: its outer skin layer gets roles too, the pose's shoulder, hip and head turns are
 * added after Minecraft's own animation, and held items follow the chest and the forearm.
 */
@Mixin(PlayerEntityModel.class)
public abstract class PlayerModelMixin {
    @Shadow @Final public ModelPart leftSleeve;
    @Shadow @Final public ModelPart rightSleeve;
    @Shadow @Final public ModelPart leftPants;
    @Shadow @Final public ModelPart rightPants;
    @Shadow @Final public ModelPart jacket;

    @Inject(method = "<init>", at = @At("RETURN"))
    private void kata$roles(ModelPart root, boolean thinArms, CallbackInfo ci) {
        Rig.tag(leftSleeve, Rig.Role.LEFT_SLEEVE);
        Rig.tag(rightSleeve, Rig.Role.RIGHT_SLEEVE);
        Rig.tag(leftPants, Rig.Role.LEFT_PANTS);
        Rig.tag(rightPants, Rig.Role.RIGHT_PANTS);
        Rig.tag(jacket, Rig.Role.JACKET);
    }

    @Inject(method = "setAngles(Lnet/minecraft/entity/LivingEntity;FFFFF)V", at = @At("TAIL"))
    private void kata$pose(LivingEntity entity, float limbAngle, float limbDistance, float age, float headYaw, float headPitch, CallbackInfo ci) {
        // The pose of the player being drawn (set by the renderer for this frame).
        Pose p = Rig.current;
        if (p == null || !(entity instanceof net.minecraft.entity.player.PlayerEntity || entity instanceof net.pglol.kata.Dummy)) return;
        BipedEntityModel<?> m = (BipedEntityModel<?>) (Object) this;
        if (!p.gait && entity instanceof net.pglol.kata.Dummy d && (d.fighting() || d.inFight() || d.move() >= 0 || d.guarding())) {
            // A dummy squared up: its guard stays still as it walks (Minecraft's arm swing would hide its
            // wind-ups in the bobbing).
            float c = net.minecraft.util.math.MathHelper.cos(limbAngle * 0.6662f);
            m.rightArm.pitch -= -c * limbDistance;
            m.leftArm.pitch -= c * limbDistance;
        }
        // Minecraft's own walk swing (and its sneak tilt) is taken out wherever Kata poses the limbs: walking,
        // and anything else that poses them itself (a chain, a rope, a grapple, a bow). Only riding, gliding,
        // swimming and flying keep Minecraft's.
        boolean vanillaLimbs = entity.hasVehicle() || entity.isFallFlying() || (entity.isInSwimmingPose() && !(entity instanceof net.minecraft.entity.player.PlayerEntity ps && net.pglol.kata.KataNet.sliding(ps)))
            || (entity instanceof net.minecraft.entity.player.PlayerEntity pf && pf.getAbilities().flying);
        if (p.gait || (!vanillaLimbs && entity instanceof net.minecraft.entity.player.PlayerEntity)) {
            // Our walk cycle replaces Minecraft's stick-leg swing (everything else it does stays).
            float c = net.minecraft.util.math.MathHelper.cos(limbAngle * 0.6662f);
            m.rightArm.pitch -= -c * limbDistance;
            m.leftArm.pitch -= c * limbDistance;
            m.rightLeg.pitch -= c * 1.4f * limbDistance;
            m.leftLeg.pitch -= -c * 1.4f * limbDistance;
            // Sneaking is our Crouch pose (Animator); take out Minecraft's stiff forward tilt so they don't stack.
            if (m.sneaking) {
                m.body.pitch = 0;
                m.rightArm.pitch -= 0.4f;
                m.leftArm.pitch -= 0.4f;
                m.rightLeg.pivotZ = 0;
                m.leftLeg.pivotZ = 0;
                m.rightLeg.pivotY = 12;
                m.leftLeg.pivotY = 12;
                m.head.pivotY = 0;
                m.body.pivotY = 0;
                m.rightArm.pivotY = 2;
                m.leftArm.pivotY = 2;
            }
        }
        // Minecraft sets the head's pitch and yaw every frame but never its roll: start it level, or a
        // tilt (from a ragdoll, say) would stay on forever.
        m.head.roll = 0;
        add(m.head, p, Bone.HEAD);
        // The look turns the head only as far as a neck can: about 45 degrees either side of where the
        // chest faces, 60 up and 70 down. (A limp body's head isn't looking anywhere; Ragdoll poses it.)
        boolean limp = entity instanceof net.minecraft.entity.player.PlayerEntity pl
            ? net.pglol.kata.client.Parkour.view(pl).mode() == net.pglol.kata.client.Parkour.Mode.RAGDOLL
            : entity instanceof net.pglol.kata.Dummy d && net.pglol.kata.client.Ragdoll.of(d) != null;
        if (!limp) {
            float bodyYaw = p.rad(Bone.ROOT, Pose.YAW) + p.rad(Bone.CHEST, Pose.YAW);
            float bodyPitch = p.rad(Bone.ROOT, Pose.PITCH) + p.rad(Bone.CHEST, Pose.PITCH);
            float y = net.minecraft.util.math.MathHelper.wrapDegrees((float) Math.toDegrees(m.head.yaw - bodyYaw));
            m.head.yaw = bodyYaw + (float) Math.toRadians(net.minecraft.util.math.MathHelper.clamp(y, -45, 45));
            float pt = (float) Math.toDegrees(m.head.pitch - bodyPitch);
            m.head.pitch = bodyPitch + (float) Math.toRadians(net.minecraft.util.math.MathHelper.clamp(pt, -60, 70));
        }
        add(m.rightArm, p, Bone.RIGHT_ARM);
        add(m.leftArm, p, Bone.LEFT_ARM);
        add(m.rightLeg, p, Bone.RIGHT_LEG);
        add(m.leftLeg, p, Bone.LEFT_LEG);
        m.hat.copyTransform(m.head);
        rightSleeve.copyTransform(m.rightArm);
        leftSleeve.copyTransform(m.leftArm);
        rightPants.copyTransform(m.rightLeg);
        leftPants.copyTransform(m.leftLeg);
        jacket.copyTransform(m.body);
    }

    private static void add(ModelPart part, Pose p, Bone b) {
        part.pitch += p.rad(b, Pose.PITCH);
        part.yaw += p.rad(b, Pose.YAW);
        part.roll += p.rad(b, Pose.ROLL);
    }

    @Inject(method = "setArmAngle", at = @At("HEAD"))
    private void kata$itemChest(Arm arm, MatrixStack matrices, CallbackInfo ci) {
        Rig.root(matrices, Rig.current);
        Rig.chest(matrices, Rig.current);
    }

    @Inject(method = "setArmAngle", at = @At("TAIL"))
    private void kata$itemForearm(Arm arm, MatrixStack matrices, CallbackInfo ci) {
        BipedEntityModel<?> m = (BipedEntityModel<?>) (Object) this;
        Rig.forearm(matrices, arm == Arm.RIGHT ? m.rightArm : m.leftArm, arm == Arm.RIGHT, Rig.current);
    }
}
