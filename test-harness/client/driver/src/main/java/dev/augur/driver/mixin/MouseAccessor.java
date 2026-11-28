package dev.augur.driver.mixin;

import net.minecraft.client.Mouse;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Sensor counts go where the GLFW cursor callback puts them, so every mouse hook sees them. */
@Mixin(Mouse.class)
public interface MouseAccessor {
    @Accessor("cursorDeltaX")
    double augur$getCursorDeltaX();

    @Accessor("cursorDeltaX")
    void augur$setCursorDeltaX(double value);

    @Accessor("cursorDeltaY")
    double augur$getCursorDeltaY();

    @Accessor("cursorDeltaY")
    void augur$setCursorDeltaY(double value);
}
