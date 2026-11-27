package dev.augur;

import com.destroystokyo.paper.event.server.ServerTickEndEvent;
import com.github.retrooper.packetevents.PacketEvents;
import dev.augur.alert.AlertManager;
import dev.augur.command.AugurCommand;
import dev.augur.config.AugurConfig;
import dev.augur.data.PlayerDataManager;
import dev.augur.packet.PacketHandler;
import dev.augur.world.BlockTable;
import dev.augur.world.EntitySizes;
import dev.augur.world.NmsBlockTableLoader;
import io.github.retrooper.packetevents.factory.spigot.SpigotPacketEventsBuilder;
import org.bukkit.command.PluginCommand;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;

/** Plugin bootstrap. PacketEvents is shaded and relocated into this jar. */
public final class AugurPlugin extends JavaPlugin implements Listener {
    private AlertManager alerts;
    private PlayerDataManager players;

    @Override
    public void onLoad() {
        PacketEvents.setAPI(SpigotPacketEventsBuilder.build(this));
        PacketEvents.getAPI().getSettings()
                .checkForUpdates(false)
                .reEncodeByDefault(false);
        PacketEvents.getAPI().load();
    }

    @Override
    public void onEnable() {
        saveDefaultConfig();
        AugurConfig config = AugurConfig.load(getConfig());
        alerts = new AlertManager(this, config);
        alerts.start();
        loadWorldTables();
        players = new PlayerDataManager(config, alerts);

        PacketEvents.getAPI().getEventManager().registerListener(new PacketHandler(players));
        PacketEvents.getAPI().init();

        getServer().getPluginManager().registerEvents(this, this);
        PluginCommand command = getCommand("augur");
        if (command != null) {
            AugurCommand executor = new AugurCommand(players);
            command.setExecutor(executor);
            command.setTabCompleter(executor);
        }
        getLogger().info("Augur enabled (telemetry=" + config.telemetry + ")");
    }

    /** Block shapes and entity sizes straight from the server registry (prediction, ray traces). */
    private void loadWorldTables() {
        try {
            BlockTable.install(NmsBlockTableLoader.load(getLogger()));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            getLogger().warning("Could not read block shapes from the server (" + e
                    + "); movement prediction and block checks are disabled");
        }
        EntitySizes.load(getLogger());
    }

    @Override
    public void onDisable() {
        PacketEvents.getAPI().terminate();
        if (alerts != null) {
            alerts.stop();
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onTickEnd(ServerTickEndEvent event) {
        players.onServerTickEnd(getServer().getOnlinePlayers());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        players.remove(event.getPlayer().getUniqueId());
    }
}
