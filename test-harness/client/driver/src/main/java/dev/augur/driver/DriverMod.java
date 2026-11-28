package dev.augur.driver;

import net.fabricmc.api.ClientModInitializer;

public final class DriverMod implements ClientModInitializer {
    @Override
    public void onInitializeClient() {
        Driver.get().log("loaded, mode " + Driver.get().mode());
    }
}
