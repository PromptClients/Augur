package dev.augur.world;

import java.lang.reflect.Field;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Entity ids for client-only entities (the decoy probe, 0.10.0), taken from the server's own counter
 * ({@code Entity.ENTITY_COUNTER}, Mojang mappings), so a decoy's id looks like any other new entity's
 * and the server never hands that id to a real entity. Falls back to a random id far above the
 * counter when the field cannot be reached (tests, other server software).
 */
public final class NmsEntityIds {
    private static volatile AtomicInteger counter;
    private static volatile boolean tried;

    private NmsEntityIds() {
    }

    public static int next() {
        AtomicInteger c = counter;
        if (c == null && !tried) {
            synchronized (NmsEntityIds.class) {
                if (!tried) {
                    try {
                        Field f = Class.forName("net.minecraft.world.entity.Entity").getDeclaredField("ENTITY_COUNTER");
                        f.setAccessible(true);
                        counter = (AtomicInteger) f.get(null);
                    } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                        counter = null;
                    }
                    tried = true;
                }
            }
            c = counter;
        }
        if (c != null) {
            return c.incrementAndGet();
        }
        return 0x3000_0000 + ThreadLocalRandom.current().nextInt(0x0FFF_FFFF);
    }
}
