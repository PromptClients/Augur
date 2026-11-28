package dev.augur.driver.compat;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Headless compatibility for Meteor Client only: its click-GUI icons are decoded with STB, which
 * the headless launcher stubs out. The GUI is never opened in the harness, so packing its icon
 * atlas is skipped. Modules and their settings are untouched.
 */
@Pseudo
@Mixin(targets = "meteordevelopment.meteorclient.gui.renderer.GuiRenderer", remap = false)
public abstract class MeteorGuiRendererMixin {
    @Inject(method = "init", at = @At("HEAD"), cancellable = true, remap = false, require = 0)
    private static void augur$skipIconAtlas(CallbackInfo ci) {
        ci.cancel();
    }
}
