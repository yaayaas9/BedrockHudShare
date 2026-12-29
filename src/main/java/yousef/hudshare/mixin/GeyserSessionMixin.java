package yousef.hudshare.mixin;

import org.geysermc.geyser.session.GeyserSession;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import yousef.hudshare.HudShare;

@Mixin(value = GeyserSession.class, remap = false)
public abstract class GeyserSessionMixin {
    @Inject(method = "sendJsonUIData", at = @At("HEAD"), cancellable = true)
    private void hudshare$together(String key, String value, CallbackInfo ci) {
        if (HudShare.take((GeyserSession) (Object) this, key, value)) {
            ci.cancel();
        }
    }
}
