package dev.augur.driver.compat;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Headless compatibility for Meteor Client only: with the font scan skipped there is no custom font
 * renderer, so Meteor's "custom font" display option defaults to off (vanilla text instead).
 */
@Pseudo
@Mixin(targets = "meteordevelopment.meteorclient.systems.config.Config", remap = false)
public abstract class MeteorConfigMixin {
    @Inject(method = "<init>", at = @At("RETURN"), remap = false, require = 0)
    private void augur$vanillaText(CallbackInfo ci) {
        try {
            Object setting = this.getClass().getField("customFont").get(this);
            setting.getClass().getMethod("set", Object.class).invoke(setting, Boolean.FALSE);
        } catch (ReflectiveOperationException | RuntimeException e) {
            System.out.println("[augur-driver] meteor compat: " + e);
        }
    }
}
