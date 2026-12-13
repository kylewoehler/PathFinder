package speedrunner.mixin;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.render.Camera;
import net.minecraft.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;
import speedrunner.CameraTurn;
import speedrunner.SpeedrunCommand;

@Mixin(Camera.class)
abstract class CameraMixin {
    @Shadow public abstract Entity getFocusedEntity();
    @Shadow protected abstract void setRotation(float yaw, float pitch);

    @Redirect(method = "update", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/render/Camera;setRotation(FF)V", ordinal = 0))
    private void speedrunner$smoothTurn(Camera camera, float yaw, float pitch) {
        ClientPlayerEntity player = MinecraftClient.getInstance().player;
        if (player != null && getFocusedEntity() == player) {
            CameraTurn turn = ((SpeedrunCommand.Owner) player).speedrunner$getRunner().cameraTurn(player);
            if (turn != null) {
                double progress = turn.progress(System.nanoTime());
                yaw = turn.yaw(progress);
                pitch = turn.pitch(progress);
            }
        }
        setRotation(yaw, pitch);
    }
}
