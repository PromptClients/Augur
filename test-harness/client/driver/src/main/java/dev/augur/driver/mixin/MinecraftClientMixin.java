package dev.augur.driver.mixin;

import dev.augur.driver.Driver;
import net.minecraft.client.MinecraftClient;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(MinecraftClient.class)
public abstract class MinecraftClientMixin {
    /** Before handleInputEvents: keys and clicks are in place when vanilla reads them. */
    @Inject(method = "tick", at = @At("HEAD"))
    private void augur$tickStart(CallbackInfo ci) {
        Driver.get().tickStart((MinecraftClient) (Object) this);
    }

    /** After the tick's movement packet: mouse movement lands where Mouse.tick puts it. */
    @Inject(method = "tick", at = @At("TAIL"))
    private void augur$tickEnd(CallbackInfo ci) {
        Driver.get().tickEnd((MinecraftClient) (Object) this);
    }
}
