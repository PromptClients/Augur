package dev.augur.driver.compat;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Headless compatibility for Meteor Client only (does nothing without it): its font scan reads
 * font names through STB, which the headless launcher stubs out, and then fails to start. Skipping
 * the scan leaves Meteor on vanilla text rendering. No module or setting of the client is touched.
 */
@Pseudo
@Mixin(targets = "meteordevelopment.meteorclient.renderer.Fonts", remap = false)
public abstract class MeteorFontsMixin {
    @Inject(method = "refresh", at = @At("HEAD"), cancellable = true, remap = false, require = 0)
    private static void augur$skipFontScan(CallbackInfo ci) {
        ci.cancel();
    }
}
