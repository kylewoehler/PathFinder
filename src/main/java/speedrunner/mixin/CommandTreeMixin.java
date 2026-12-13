package speedrunner.mixin;

import net.minecraft.client.network.ClientPlayNetworkHandler;
import net.minecraft.network.packet.s2c.play.CommandTreeS2CPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import speedrunner.SpeedrunCommand;

@Mixin(ClientPlayNetworkHandler.class)
abstract class CommandTreeMixin {
    @Inject(method = "onCommandTree", at = @At("RETURN"))
    private void speedrunner$addSuggestions(CommandTreeS2CPacket packet, CallbackInfo ci) {
        ClientPlayNetworkHandler handler = (ClientPlayNetworkHandler) (Object) this;
        handler.getCommandDispatcher().getRoot().addChild(SpeedrunCommand.ROOT);
    }
}
