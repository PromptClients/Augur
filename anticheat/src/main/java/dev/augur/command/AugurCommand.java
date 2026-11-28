package dev.augur.command;

import dev.augur.check.Check;
import dev.augur.data.PlayerData;
import dev.augur.data.PlayerDataManager;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;

/**
 * {@code /augur [player]}: ping, sensitivity and per-check VL summary.
 * {@code /augur record <player> start [label] | stop}: gameplay recording (recorder enabled only).
 */
public final class AugurCommand implements TabExecutor {
    private final PlayerDataManager players;
    private final dev.augur.record.Recorder recorder;

    public AugurCommand(PlayerDataManager players, dev.augur.record.Recorder recorder) {
        this.players = players;
        this.recorder = recorder;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 0) {
            sender.sendMessage("§8[§cAugur§8] §7Tracking §f" + players.all().size() + "§7 players.");
            for (PlayerData d : players.all()) {
                sender.sendMessage(summary(d));
            }
            return true;
        }
        if (args[0].equalsIgnoreCase("record")) {
            return record(sender, args);
        }
        Player target = Bukkit.getPlayerExact(args[0]);
        PlayerData d = target == null ? null : players.get(target.getUniqueId());
        if (d == null) {
            sender.sendMessage("§cNo data for " + args[0]);
            return true;
        }
        sender.sendMessage(summary(d));
        for (Check c : d.checks()) {
            sender.sendMessage(String.format(Locale.ROOT, "  §7%s (%s): §f%.2f§7 / %.1f, flags %d",
                    c.name(), c.type(), c.vl(), c.alertVl(), c.flagCount()));
        }
        return true;
    }

    private boolean record(CommandSender sender, String[] args) {
        if (recorder == null) {
            sender.sendMessage("§cThe recorder is off (recorder.enabled in config.yml).");
            return true;
        }
        if (args.length < 3) {
            sender.sendMessage("§7/augur record <player> start [label] §8| §7/augur record <player> stop");
            return true;
        }
        Player target = Bukkit.getPlayerExact(args[1]);
        PlayerData d = target == null ? null : players.get(target.getUniqueId());
        if (d == null) {
            sender.sendMessage("§cNo data for " + args[1]);
            return true;
        }
        if (args[2].equalsIgnoreCase("start")) {
            String label = args.length > 3 ? String.join(" ", java.util.Arrays.copyOfRange(args, 3, args.length)) : "";
            recorder.stop(d);
            recorder.request(d.uuid, label);
            sender.sendMessage("§7Recording §f" + d.name + "§7 as §f" + recorder.anonymousId(d.uuid)
                    + (label.isEmpty() ? "" : "§7 (" + label + ")") + "§7 from the next second.");
        } else {
            recorder.stop(d);
            sender.sendMessage("§7Stopped recording §f" + d.name);
        }
        return true;
    }

    private static String summary(PlayerData d) {
        double sens = d.sensitivity.sensitivity();
        return String.format(Locale.ROOT, "§f%s §7ping §f%.0fms§7 sens §f%s§7 pending tx %d",
                d.name, d.transactionPingMillis(),
                Double.isNaN(sens) ? "?" : String.format(Locale.ROOT, "%.0f%%", sens * 200.0),
                d.transactions.pendingCount());
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        List<String> out = new ArrayList<>();
        if (args.length == 1) {
            for (Player p : Bukkit.getOnlinePlayers()) {
                if (p.getName().toLowerCase(Locale.ROOT).startsWith(args[0].toLowerCase(Locale.ROOT))) {
                    out.add(p.getName());
                }
            }
        }
        return out;
    }
}
