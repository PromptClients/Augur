package dev.augur.driver.mixin;

import dev.augur.driver.Driver;
import net.minecraft.network.ClientConnection;
import net.minecraft.network.PacketCallbacks;
import net.minecraft.network.packet.Packet;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Ground truth for debugging: every packet the real client sends, in order (trace only). */
@Mixin(ClientConnection.class)
public abstract class ConnectionTraceMixin {
    @Inject(method = "send(Lnet/minecraft/network/packet/Packet;Lnet/minecraft/network/PacketCallbacks;Z)V",
            at = @At("HEAD"))
    private void augur$traceSend(Packet<?> packet, PacketCallbacks callbacks, boolean flush, CallbackInfo ci) {
        Driver.get().traceOutgoing(packet);
    }
}
