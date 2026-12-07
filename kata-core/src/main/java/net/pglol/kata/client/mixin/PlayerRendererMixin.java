package net.pglol.kata.client.mixin;

import net.minecraft.client.network.AbstractClientPlayerEntity;
import net.minecraft.client.render.VertexConsumerProvider;
import net.minecraft.client.render.entity.PlayerEntityRenderer;
import net.minecraft.client.util.math.MatrixStack;
import net.pglol.kata.client.Rig;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** While a player is being drawn (body, armour, held items), the rig has their pose for this frame. */
@Mixin(PlayerEntityRenderer.class)
public abstract class PlayerRendererMixin {
    /** Dead: not drawn (its body lies in its place, see Corpses), never the red tip-over. */
    @Inject(method = "render(Lnet/minecraft/client/network/AbstractClientPlayerEntity;FFLnet/minecraft/client/util/math/MatrixStack;Lnet/minecraft/client/render/VertexConsumerProvider;I)V", at = @At("HEAD"), cancellable = true)
    private void kata$dead(net.minecraft.client.network.AbstractClientPlayerEntity player, float yaw, float tickDelta, net.minecraft.client.util.math.MatrixStack ms, net.minecraft.client.render.VertexConsumerProvider vcp, int light, org.spongepowered.asm.mixin.injection.callback.CallbackInfo ci) {
        if (net.pglol.kata.client.Corpses.hidden(player.getId()) || net.pglol.kata.client.Dissolve.hiding(player.getId())) {
            net.pglol.kata.client.Rig.current = null;
            ci.cancel();
        }
    }

    @Inject(method = "render(Lnet/minecraft/client/network/AbstractClientPlayerEntity;FFLnet/minecraft/client/util/math/MatrixStack;Lnet/minecraft/client/render/VertexConsumerProvider;I)V", at = @At("HEAD"))
    private void kata$begin(AbstractClientPlayerEntity player, float yaw, float tickDelta, MatrixStack matrices, VertexConsumerProvider vcp, int light, CallbackInfo ci) {
        Rig.current = net.pglol.kata.client.Animator.pose(player, tickDelta);
    }

    @Inject(method = "render(Lnet/minecraft/client/network/AbstractClientPlayerEntity;FFLnet/minecraft/client/util/math/MatrixStack;Lnet/minecraft/client/render/VertexConsumerProvider;I)V", at = @At("RETURN"))
    private void kata$end(AbstractClientPlayerEntity player, float yaw, float tickDelta, MatrixStack matrices, VertexConsumerProvider vcp, int light, CallbackInfo ci) {
        Rig.current = null;
    }

    /** Limp, crouch held: Minecraft would draw a sneaking body lower; a limp body lies where it lies. */
    @Inject(method = "getPositionOffset(Lnet/minecraft/client/network/AbstractClientPlayerEntity;F)Lnet/minecraft/util/math/Vec3d;", at = @At("HEAD"), cancellable = true)
    private void kata$noSneakDrop(AbstractClientPlayerEntity player, float tickDelta, CallbackInfoReturnable<net.minecraft.util.math.Vec3d> cir) {
        if (net.pglol.kata.client.Parkour.view(player).mode() == net.pglol.kata.client.Parkour.Mode.RAGDOLL
            || net.pglol.kata.client.Ragdoll.of(player) != null) cir.setReturnValue(net.minecraft.util.math.Vec3d.ZERO);
    }
}
