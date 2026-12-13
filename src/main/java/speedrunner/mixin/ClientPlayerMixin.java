package speedrunner.mixin;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.options.KeyBinding;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import speedrunner.Runner;
import speedrunner.SpeedrunCommand;

@Mixin(ClientPlayerEntity.class)
abstract class ClientPlayerMixin implements SpeedrunCommand.Owner {
    @Unique private final Runner speedrunner$runner = new Runner();
    @Unique private boolean speedrunner$sprint;

    @Override
    public Runner speedrunner$getRunner() {
        return speedrunner$runner;
    }

    @Inject(method = "sendChatMessage", at = @At("HEAD"), cancellable = true)
    private void speedrunner$command(String message, CallbackInfo ci) {
        if (SpeedrunCommand.handle(message, (ClientPlayerEntity) (Object) this)) ci.cancel();
    }

    // Sample real input first so the player can take over on the same tick.
    @Inject(method = "tickMovement", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/input/Input;tick(Z)V", shift = At.Shift.AFTER))
    private void speedrunner$move(CallbackInfo ci) {
        speedrunner$sprint = speedrunner$runner.tick((ClientPlayerEntity) (Object) this);
    }

    // Let the chosen input sequence own jump timing without changing the user's option.
    @Inject(method = "shouldAutoJump", at = @At("HEAD"), cancellable = true)
    private void speedrunner$jumpTiming(CallbackInfoReturnable<Boolean> ci) {
        if (speedrunner$runner.controlsJump()) ci.setReturnValue(false);
    }

    @Redirect(method = "tickMovement", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/options/KeyBinding;isPressed()Z"))
    private boolean speedrunner$sprintKey(KeyBinding key) {
        return key.isPressed() || (speedrunner$sprint && key == MinecraftClient.getInstance().options.keySprint);
    }
}
