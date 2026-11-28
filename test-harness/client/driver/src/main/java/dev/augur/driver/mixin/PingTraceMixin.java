package dev.augur.driver.mixin;

import dev.augur.driver.Driver;
import net.minecraft.client.network.ClientCommonNetworkHandler;
import net.minecraft.network.packet.s2c.common.CommonPingS2CPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Server pings (Augur's transactions) as the client handles them (trace only). */
@Mixin(ClientCommonNetworkHandler.class)
public abstract class PingTraceMixin {
    @Inject(method = "onPing", at = @At("HEAD"))
    private void augur$tracePing(CommonPingS2CPacket packet, CallbackInfo ci) {
        Driver.get().traceIncoming("Ping", packet);
    }
}
