package dev.augur.driver;

import java.util.Locale;
import net.minecraft.entity.LivingEntity;
import net.minecraft.network.packet.Packet;
import net.minecraft.entity.player.PlayerPosition;
import net.minecraft.network.packet.s2c.play.PlayerPositionLookS2CPacket;

/** Calls whose names differ between game versions (this copy: 1.21.2-1.21.4). */
final class Compat {
    private Compat() {
    }

    static boolean isGliding(LivingEntity e) {
        return e.isGliding();
    }

    static String describeTeleport(PlayerPositionLookS2CPacket p) {
        PlayerPosition c = p.change();
        return String.format(Locale.ROOT, "%.4f %.4f %.4f yaw=%s pitch=%s flags=%s id=%d", c.position().x,
                c.position().y, c.position().z, Float.toString(c.yaw()), Float.toString(c.pitch()), p.relatives(),
                p.teleportId());
    }

    static String packetName(Packet<?> p) {
        return String.valueOf(p.getPacketType().id());
    }
}
