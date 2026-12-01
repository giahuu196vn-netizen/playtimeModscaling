package com.example.playtimescaling;

import com.example.playtimescaling.PlaytimeManager.Target;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.Difficulty;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.OptionalLong;

/** /playtime check|set|add|reload */
public final class PlaytimeCommand implements CommandExecutor, TabCompleter {

    private static final String PERM_CHECK = "playtimescaling.check";
    private static final String PERM_CHECK_OTHERS = "playtimescaling.check.others";
    private static final String PERM_ADMIN = "playtimescaling.admin";

    private static final List<String> TIME_SUGGESTIONS = List.of("30m", "1h", "2h", "1d", "1w");

    private final JavaPlugin plugin;
    private final ConfigManager config;
    private final PlaytimeManager playtime;
    private final ScalingCalculator calculator;
    private final Runnable reloadAction;
    private final MiniMessage mini = MiniMessage.miniMessage();

    public PlaytimeCommand(JavaPlugin plugin, ConfigManager config, PlaytimeManager playtime,
                           ScalingCalculator calculator, Runnable reloadAction) {
        this.plugin = plugin;
        this.config = config;
        this.playtime = playtime;
        this.calculator = calculator;
        this.reloadAction = reloadAction;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 0) {
            send(sender, "usage");
            return true;
        }
        switch (args[0].toLowerCase(Locale.ROOT)) {
            case "check" -> handleCheck(sender, args);
            case "set" -> handleModify(sender, args, false);
            case "add" -> handleModify(sender, args, true);
            case "reload" -> {
                if (!sender.hasPermission(PERM_ADMIN)) {
                    send(sender, "no-permission");
                    return true;
                }
                reloadAction.run();
                send(sender, "reloaded");
            }
            default -> send(sender, "usage");
        }
        return true;
    }

    private void handleCheck(CommandSender sender, String[] args) {
        if (args.length < 2) {
            if (!(sender instanceof Player self)) {
                send(sender, "console-needs-player");
                return;
            }
            if (!sender.hasPermission(PERM_CHECK)) {
                send(sender, "no-permission");
                return;
            }
            long seconds = playtime.getSeconds(self.getUniqueId());
            send(sender, "check-self", time(seconds));
            sendProfile(sender, seconds, self.getWorld().getDifficulty());
            return;
        }

        if (!sender.hasPermission(PERM_CHECK_OTHERS)) {
            send(sender, "no-permission");
            return;
        }
        Optional<Target> target = playtime.findTarget(args[1]);
        if (target.isEmpty()) {
            send(sender, "player-not-found", Placeholder.unparsed("player", args[1]));
            return;
        }
        long seconds = playtime.getSeconds(target.get().uuid());
        send(sender, "check-other", Placeholder.unparsed("player", target.get().name()), time(seconds));

        Player online = plugin.getServer().getPlayer(target.get().uuid());
        Difficulty difficulty = online != null
                ? online.getWorld().getDifficulty()
                : plugin.getServer().getWorlds().getFirst().getDifficulty();
        sendProfile(sender, seconds, difficulty);
    }

    private void handleModify(CommandSender sender, String[] args, boolean add) {
        if (!sender.hasPermission(PERM_ADMIN)) {
            send(sender, "no-permission");
            return;
        }
        if (args.length < 3) {
            send(sender, "usage");
            return;
        }
        Optional<Target> target = playtime.findTarget(args[1]);
        if (target.isEmpty()) {
            send(sender, "player-not-found", Placeholder.unparsed("player", args[1]));
            return;
        }
        OptionalLong parsed = TimeUtil.parseSeconds(args[2]);
        if (parsed.isEmpty()) {
            send(sender, "invalid-time");
            return;
        }

        Target t = target.get();
        if (add) {
            playtime.addSeconds(t.uuid(), t.name(), parsed.getAsLong());
        } else {
            playtime.setSeconds(t.uuid(), t.name(), parsed.getAsLong());
        }
        send(sender, add ? "add-done" : "set-done",
                Placeholder.unparsed("player", t.name()),
                time(playtime.getSeconds(t.uuid())));
    }

    private void sendProfile(CommandSender sender, long seconds, Difficulty difficulty) {
        if (!config.settings().enabled()) {
            return;
        }
        ScalingProfile p = calculator.compute(seconds, difficulty);
        send(sender, "check-profile",
                Placeholder.unparsed("health", fmt(p.healthPercent())),
                Placeholder.unparsed("damage", fmt(p.damagePercent())),
                Placeholder.unparsed("speed", fmt(p.speedPercent())),
                Placeholder.unparsed("knockback", String.format(Locale.ROOT, "%.2f", p.knockbackResistance())));
    }

    private static String fmt(double value) {
        return String.format(Locale.ROOT, "%.1f", value);
    }

    private static TagResolver time(long seconds) {
        return Placeholder.unparsed("time", TimeUtil.format(seconds));
    }

    private void send(CommandSender to, String key, TagResolver... resolvers) {
        to.sendMessage(mini.deserialize(config.message("prefix") + config.message(key), resolvers));
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        List<String> out = new ArrayList<>();
        if (args.length == 1) {
            if (sender.hasPermission(PERM_CHECK)) out.add("check");
            if (sender.hasPermission(PERM_ADMIN)) out.addAll(List.of("set", "add", "reload"));
            return filter(out, args[0]);
        }
        String sub = args[0].toLowerCase(Locale.ROOT);
        if (args.length == 2) {
            boolean allowed = switch (sub) {
                case "check" -> sender.hasPermission(PERM_CHECK_OTHERS);
                case "set", "add" -> sender.hasPermission(PERM_ADMIN);
                default -> false;
            };
            if (allowed) {
                plugin.getServer().getOnlinePlayers().forEach(p -> out.add(p.getName()));
            }
            return filter(out, args[1]);
        }
        if (args.length == 3 && (sub.equals("set") || sub.equals("add")) && sender.hasPermission(PERM_ADMIN)) {
            return filter(new ArrayList<>(TIME_SUGGESTIONS), args[2]);
        }
        return List.of();
    }

    private static List<String> filter(List<String> options, String prefix) {
        String p = prefix.toLowerCase(Locale.ROOT);
        return options.stream().filter(o -> o.toLowerCase(Locale.ROOT).startsWith(p)).toList();
    }
}
