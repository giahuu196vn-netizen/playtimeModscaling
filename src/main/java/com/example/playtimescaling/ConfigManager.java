package com.example.playtimescaling;

import org.bukkit.Difficulty;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Đọc config.yml một lần vào các đối tượng bất biến để truy cập nhanh, an toàn luồng. */
public final class ConfigManager {

    public enum ScalingMode { LINEAR, TIERS }

    public enum PlayerSelection { NEAREST, HIGHEST }

    /** value = base + max(0, giờ - startHours) * perHour; "max" là trần cuối cùng. */
    public record StatCurve(double base, double startHours, double perHour, double max) {
        public double value(double hours) {
            return base + Math.max(0.0, hours - startHours) * perHour;
        }
    }

    public record Tier(double hours, double healthPercent, double damagePercent,
                       double speedPercent, double knockbackResistance) {
    }

    public record Settings(
            boolean enabled,
            ScalingMode mode,
            double searchRadius,
            PlayerSelection selection,
            boolean includeNonMonsterEnemies,
            boolean ignoreSpectators,
            boolean scaleWithoutPlayers,
            double fallbackHours,
            boolean scaleRangedDamage,
            Set<String> enabledWorlds,
            Set<String> disabledWorlds,
            Set<String> excludedMobs,
            Set<String> ignoredSpawnReasons,
            Map<Difficulty, Double> difficultyMultipliers,
            StatCurve health,
            StatCurve damage,
            StatCurve speed,
            StatCurve knockback,
            List<Tier> tiers,
            int autosaveSeconds) {
    }

    private final JavaPlugin plugin;
    private volatile Settings settings;
    private volatile Map<String, String> messages = Map.of();

    public ConfigManager(JavaPlugin plugin) {
        this.plugin = plugin;
    }

    public Settings settings() {
        return settings;
    }

    public String message(String key) {
        return messages.getOrDefault(key, key);
    }

    public void reload() {
        plugin.reloadConfig();
        FileConfiguration c = plugin.getConfig();
        String root = "mob-scaling.";

        Map<Difficulty, Double> multipliers = new EnumMap<>(Difficulty.class);
        multipliers.put(Difficulty.PEACEFUL, 0.0);
        multipliers.put(Difficulty.EASY, 0.5);
        multipliers.put(Difficulty.NORMAL, 0.8);
        multipliers.put(Difficulty.HARD, 1.25);
        for (Difficulty d : Difficulty.values()) {
            double v = c.getDouble(root + "difficulty-multipliers." + d.name(), multipliers.get(d));
            multipliers.put(d, Math.max(0.0, v));
        }

        ConfigurationSection linear = c.getConfigurationSection(root + "linear");
        StatCurve health = curve(linear, "health", new StatCurve(10, 0, 4, 400));
        StatCurve damage = curve(linear, "damage", new StatCurve(5, 0, 2, 200));
        StatCurve speed = curve(linear, "movement-speed", new StatCurve(0, 10, 0.5, 30));
        StatCurve knockback = curve(linear, "knockback-resistance", new StatCurve(0, 20, 0.01, 0.6));

        List<Tier> tiers = new ArrayList<>();
        for (Map<?, ?> m : c.getMapList(root + "tiers")) {
            tiers.add(new Tier(
                    num(m, "hours", 0),
                    num(m, "health-percent", 0),
                    num(m, "damage-percent", 0),
                    num(m, "speed-percent", 0),
                    num(m, "knockback-resistance", 0)));
        }
        tiers.sort(Comparator.comparingDouble(Tier::hours));

        this.settings = new Settings(
                c.getBoolean(root + "enabled", true),
                parseEnum(c.getString(root + "mode"), ScalingMode.class, ScalingMode.LINEAR),
                Math.max(1.0, c.getDouble(root + "search-radius", 128.0)),
                parseEnum(c.getString(root + "player-selection"), PlayerSelection.class, PlayerSelection.NEAREST),
                c.getBoolean(root + "include-non-monster-enemies", true),
                c.getBoolean(root + "ignore-spectators", true),
                c.getBoolean(root + "scale-when-no-player-nearby", false),
                Math.max(0.0, c.getDouble(root + "fallback-playtime-hours", 0.0)),
                c.getBoolean(root + "scale-ranged-and-explosion-damage", true),
                normalizedSet(c.getStringList(root + "worlds.enabled"), false),
                normalizedSet(c.getStringList(root + "worlds.disabled"), false),
                normalizedSet(c.getStringList(root + "excluded-mobs"), false),
                normalizedSet(c.getStringList(root + "ignored-spawn-reasons"), true),
                Map.copyOf(multipliers),
                health, damage, speed, knockback,
                List.copyOf(tiers),
                Math.max(10, c.getInt("storage.autosave-interval-seconds", 300)));

        Map<String, String> loaded = new HashMap<>();
        ConfigurationSection msg = c.getConfigurationSection("messages");
        if (msg != null) {
            for (String key : msg.getKeys(false)) {
                String value = msg.getString(key);
                if (value != null) {
                    loaded.put(key, value);
                }
            }
        }
        this.messages = Map.copyOf(loaded);
    }

    private static StatCurve curve(ConfigurationSection parent, String path, StatCurve def) {
        ConfigurationSection s = parent == null ? null : parent.getConfigurationSection(path);
        if (s == null) {
            return def;
        }
        return new StatCurve(
                Math.max(0.0, s.getDouble("base", def.base())),
                Math.max(0.0, s.getDouble("start-hours", def.startHours())),
                Math.max(0.0, s.getDouble("per-hour", def.perHour())),
                Math.max(0.0, s.getDouble("max", def.max())));
    }

    private static double num(Map<?, ?> map, String key, double def) {
        return map.get(key) instanceof Number n ? n.doubleValue() : def;
    }

    private <E extends Enum<E>> E parseEnum(String raw, Class<E> type, E def) {
        if (raw == null || raw.isBlank()) {
            return def;
        }
        try {
            return Enum.valueOf(type, raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            plugin.getLogger().warning("Giá trị '" + raw + "' không hợp lệ cho " + type.getSimpleName()
                    + ", dùng mặc định " + def.name());
            return def;
        }
    }

    private static Set<String> normalizedSet(List<String> raw, boolean upper) {
        Set<String> out = new HashSet<>();
        for (String s : raw) {
            if (s == null || s.isBlank()) {
                continue;
            }
            String v = s.trim();
            if (v.regionMatches(true, 0, "minecraft:", 0, 10)) {
                v = v.substring(10);
            }
            out.add(upper ? v.toUpperCase(Locale.ROOT) : v.toLowerCase(Locale.ROOT));
        }
        return Set.copyOf(out);
    }
}
