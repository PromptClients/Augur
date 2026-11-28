package dev.augur.driver.compat;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Headless compatibility for Meteor Client only: its HUD also uses vanilla text (see MeteorFontsMixin). */
@Pseudo
@Mixin(targets = "meteordevelopment.meteorclient.systems.hud.Hud", remap = false)
public abstract class MeteorHudMixin {
    @Inject(method = "<init>", at = @At("RETURN"), remap = false, require = 0)
    private void augur$vanillaText(CallbackInfo ci) {
        try {
            java.lang.reflect.Field f = this.getClass().getDeclaredField("customFont");
            f.setAccessible(true);
            Object setting = f.get(this);
            setting.getClass().getMethod("set", Object.class).invoke(setting, Boolean.FALSE);
        } catch (ReflectiveOperationException | RuntimeException e) {
            System.out.println("[augur-driver] meteor hud compat: " + e);
        }
    }
}
