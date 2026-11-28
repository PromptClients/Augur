package dev.augur.driver.mixin;

import net.minecraft.client.option.KeyBinding;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** A click is one increment of {@code timesPressed}, exactly what the GLFW mouse callback does. */
@Mixin(KeyBinding.class)
public interface KeyBindingAccessor {
    @Accessor("timesPressed")
    int augur$getTimesPressed();

    @Accessor("timesPressed")
    void augur$setTimesPressed(int value);
}
