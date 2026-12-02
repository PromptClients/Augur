package dev.augur;

import com.destroystokyo.paper.event.server.ServerTickEndEvent;
import com.github.retrooper.packetevents.PacketEvents;
import dev.augur.alert.AlertManager;
import dev.augur.command.AugurCommand;
import dev.augur.config.AugurConfig;
import dev.augur.data.PlayerData;
import dev.augur.data.PlayerDataManager;
import dev.augur.packet.PacketHandler;
import dev.augur.world.BlockTable;
import dev.augur.world.EntitySizes;
import dev.augur.world.NmsBlockTableLoader;
import io.github.retrooper.packetevents.factory.spigot.SpigotPacketEventsBuilder;
import io.papermc.paper.event.player.PrePlayerAttackEntityEvent;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.block.BlockDamageEvent;
import org.bukkit.event.player.PlayerFishEvent;
import org.bukkit.inventory.ItemStack;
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
    private dev.augur.record.Recorder recorder;
    private int recorderScan;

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
        if (getConfig().getBoolean("recorder.enabled", false)) {
            try {
                recorder = new dev.augur.record.Recorder(getDataFolder().toPath().resolve(
                        getConfig().getString("recorder.directory", "recordings")),
                        getConfig().getLong("recorder.max-megabytes", 1024L) << 20,
                        getConfig().getBoolean("recorder.all-players", false), getLogger());
                getLogger().info("Recorder on: " + (recorder.recordsEveryone() ? "every player"
                        : "players with augur.record and /augur record"));
            } catch (java.io.IOException e) {
                getLogger().warning("Recorder disabled: " + e);
            }
        }
        PluginCommand command = getCommand("augur");
        if (command != null) {
            AugurCommand executor = new AugurCommand(players, recorder);
            command.setExecutor(executor);
            command.setTabCompleter(executor);
        }
        if (getConfig().getBoolean("performance-log", false)) {
            // Augur's own processing cost on the netty threads, every 30 s.
            getServer().getScheduler().runTaskTimerAsynchronously(this,
                    () -> getLogger().info(dev.augur.util.Perf.drain(30.0)), 600L, 600L);
        }
        getLogger().info("Augur enabled (telemetry=" + config.telemetry + ")");
    }

    /** Block shapes and entity sizes straight from the server registry (prediction, ray traces). */
    private void loadWorldTables() {
        getLogger().info("Inventory slot layouts: " + dev.augur.data.SlotLayout.verify());
        try {
            BlockTable.install(NmsBlockTableLoader.load(getLogger()));
            java.nio.file.Path trigger = getDataFolder().toPath().resolve("dump-block-table");
            if (java.nio.file.Files.exists(trigger)) {
                // Offline tools (real-player replays) read the exact table from this file.
                java.nio.file.Path out = getDataFolder().toPath().resolve("block-table.tsv");
                dev.augur.world.BlockTableDump.write(BlockTable.get(), NmsBlockTableLoader.lastStateNames, out);
                getLogger().info("Block table written to " + out);
            }
        } catch (java.io.IOException e) {
            getLogger().warning("Could not write the block table: " + e);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            getLogger().warning("Could not read block shapes from the server (" + e
                    + "); movement prediction and block checks are disabled");
        }
        EntitySizes.load(getLogger());
        EntitySizes.loadLiving(getLogger());
    }

    @Override
    public void onDisable() {
        if (recorder != null) {
            recorder.shutdown();
        }
        PacketEvents.getAPI().terminate();
        if (alerts != null) {
            alerts.stop();
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onTickEnd(ServerTickEndEvent event) {
        players.onServerTickEnd(getServer().getOnlinePlayers());
        if (recorder != null && ++recorderScan >= 20) {
            // Opted-in players start recording once their data exists (after the first packets).
            recorderScan = 0;
            for (Player p : getServer().getOnlinePlayers()) {
                PlayerData d = players.get(p.getUniqueId());
                if (d != null && d.journal == null && !recorder.recording(p.getUniqueId())
                        && (recorder.recordsEveryone() || recorder.requested(p.getUniqueId())
                        || p.hasPermission("augur.record"))) {
                    recorder.start(d, null);
                }
            }
        }
    }

    /**
     * Server truth at this point of the packet stream: the attack is processed while the server has
     * the attacker blocking with a shield. Vanilla clients discard attack clicks while using an item.
     * Uses that began within two server ticks, or after a recent shield cooldown (whose end the
     * client sees up to a round trip later), are skipped.
     */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onPreAttack(PrePlayerAttackEntityEvent event) {
        Player p = event.getPlayer();
        PlayerData d = players.get(p.getUniqueId());
        if (d == null || !p.isHandRaised()) {
            return;
        }
        GameMode mode = p.getGameMode();
        if (mode != GameMode.SURVIVAL && mode != GameMode.ADVENTURE) {
            return;
        }
        ItemStack active = p.getActiveItem();
        if (active == null || active.getType() != Material.SHIELD) {
            return;
        }
        int used = p.getActiveItemUsedTime();
        long rttTicks = Math.round(d.cachedRttMillis() / 50.0);
        if (used < 2 || Bukkit.getCurrentTick() - d.shieldCooldownTick <= rttTicks + 5) {
            return;
        }
        d.postBlockingAttack(event.getAttacked().getEntityId(), used);
    }

    /**
     * Break progress per tick, computed by the server when it processes START_DESTROY (FastBreak).
     * The server's onGround is the client's claim, which is what getBreakSpeed used; that is why the
     * deprecated (client-controlled) accessor is the right one here.
     */
    @SuppressWarnings("deprecation")
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockDamage(BlockDamageEvent event) {
        Player p = event.getPlayer();
        PlayerData d = players.get(p.getUniqueId());
        if (d == null || event.getInstaBreak()) {
            return;
        }
        Block b = event.getBlock();
        float speed = b.getBreakSpeed(p);
        boolean reliable = p.getGameMode() == GameMode.SURVIVAL && p.isOnGround() && !p.isInWater()
                && !p.isInsideVehicle();
        d.postBreakSpeed(b.getX(), b.getY(), b.getZ(), speed, reliable);
    }

    /** A bite on the hook (AutoFish reaction time is measured from when the client could see it). */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onFish(PlayerFishEvent event) {
        if (event.getState() != PlayerFishEvent.State.BITE) {
            return;
        }
        PlayerData d = players.get(event.getPlayer().getUniqueId());
        if (d != null) {
            d.postFishBite();
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        if (recorder != null) {
            recorder.stop(event.getPlayer().getUniqueId());
        }
        players.remove(event.getPlayer().getUniqueId());
    }
}
