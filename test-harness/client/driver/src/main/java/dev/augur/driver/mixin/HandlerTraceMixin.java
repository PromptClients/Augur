package dev.augur.driver.mixin;

import dev.augur.driver.Driver;
import net.minecraft.client.network.ClientPlayNetworkHandler;
import net.minecraft.network.packet.s2c.play.BlockUpdateS2CPacket;
import net.minecraft.network.packet.s2c.play.EntityVelocityUpdateS2CPacket;
import net.minecraft.network.packet.s2c.play.PlayerActionResponseS2CPacket;
import net.minecraft.network.packet.s2c.play.PlayerPositionLookS2CPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Server packets that change the player's own state, as the client applies them (trace only). */
@Mixin(ClientPlayNetworkHandler.class)
public abstract class HandlerTraceMixin {
    @Inject(method = "onPlayerPositionLook", at = @At("HEAD"))
    private void augur$tracePosition(PlayerPositionLookS2CPacket packet, CallbackInfo ci) {
        Driver.get().traceIncoming("PositionLook", packet);
    }

    /** Totem pops of the own player: a person sees the animation and reacts (crystal mode). */
    @Inject(method = "onEntityStatus", at = @At("HEAD"))
    private void augur$entityStatus(net.minecraft.network.packet.s2c.play.EntityStatusS2CPacket packet, CallbackInfo ci) {
        Driver.get().onEntityStatus(packet);
    }

    @Inject(method = "onBlockUpdate", at = @At("HEAD"))
    private void augur$traceBlock(BlockUpdateS2CPacket packet, CallbackInfo ci) {
        Driver.get().traceIncoming("Block", packet);
    }

    @Inject(method = "onPlayerActionResponse", at = @At("HEAD"))
    private void augur$traceAck(PlayerActionResponseS2CPacket packet, CallbackInfo ci) {
        Driver.get().traceIncoming("Ack", packet);
    }

    @Inject(method = "onEntityVelocityUpdate", at = @At("HEAD"))
    private void augur$traceVelocity(EntityVelocityUpdateS2CPacket packet, CallbackInfo ci) {
        Driver.get().traceIncoming("Velocity", packet);
    }
}
