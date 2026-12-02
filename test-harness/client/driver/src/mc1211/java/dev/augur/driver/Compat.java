package dev.augur.driver;

import java.util.Locale;
import net.minecraft.entity.LivingEntity;
import net.minecraft.network.packet.Packet;
import net.minecraft.network.packet.s2c.play.PlayerPositionLookS2CPacket;

/** Calls whose names differ between game versions (this copy: 1.21.1). */
final class Compat {
    private Compat() {
    }

    static boolean isGliding(LivingEntity e) {
        return e.isFallFlying();
    }

    static String describeTeleport(PlayerPositionLookS2CPacket p) {
        return String.format(Locale.ROOT, "%.4f %.4f %.4f yaw=%s pitch=%s flags=%s id=%d", p.getX(), p.getY(),
                p.getZ(), Float.toString(p.getYaw()), Float.toString(p.getPitch()), p.getFlags(), p.getTeleportId());
    }

    static String packetName(Packet<?> p) {
        return String.valueOf(p.getPacketId().id());
    }
}
