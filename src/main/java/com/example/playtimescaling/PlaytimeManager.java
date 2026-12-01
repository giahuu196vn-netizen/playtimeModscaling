package com.example.playtimescaling;

import org.bukkit.OfflinePlayer;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;

/**
 * Quản lý thời gian chơi.
 *
 * <p>Không dùng task đếm từng giây: mỗi người chơi online có {@code base} (giây đã lưu) và mốc bắt đầu
 * phiên (nanoTime, đơn điệu). Thời gian hiện tại = base + (bây giờ - mốc). Cách này chính xác, không tốn CPU,
 * và khi admin set lại thì chỉ cần đặt base mới + reset mốc phiên về "bây giờ" để đếm tiếp từ giá trị mới.
 */
public final class PlaytimeManager implements Listener {

    public record Target(UUID uuid, String name) {
    }

    private record Snapshot(long seconds, String name) {
    }

    private static final String FILE_NAME = "playtime.yml";

    private final JavaPlugin plugin;
    private final ConfigManager config;
    private final File dataFile;

    // Mọi truy cập các map dưới đây đều qua "synchronized (this)".
    private final Map<UUID, Long> baseSeconds = new HashMap<>();
    private final Map<UUID, Long> sessionStartNanos = new HashMap<>();
    private final Map<UUID, String> names = new HashMap<>();

    private final Object fileLock = new Object();
    private final AtomicBoolean saveQueued = new AtomicBoolean(false);
    private BukkitTask autosaveTask;

    public PlaytimeManager(JavaPlugin plugin, ConfigManager config) {
        this.plugin = plugin;
        this.config = config;
        this.dataFile = new File(plugin.getDataFolder(), FILE_NAME);
    }

    // ------------------------------------------------------------------ vòng đời

    public void load() {
        if (dataFile.isFile()) {
            YamlConfiguration yaml = YamlConfiguration.loadConfiguration(dataFile);
            ConfigurationSection players = yaml.getConfigurationSection("players");
            if (players != null) {
                synchronized (this) {
                    for (String key : players.getKeys(false)) {
                        UUID id;
                        try {
                            id = UUID.fromString(key);
                        } catch (IllegalArgumentException ex) {
                            plugin.getLogger().warning("Bỏ qua UUID không hợp lệ trong " + FILE_NAME + ": " + key);
                            continue;
                        }
                        baseSeconds.put(id, Math.max(0L, players.getLong(key + ".seconds", 0L)));
                        String name = players.getString(key + ".name");
                        if (name != null && !name.isBlank()) {
                            names.put(id, name);
                        }
                    }
                }
            }
        }
        // Trường hợp /reload: người chơi đã online sẵn.
        for (Player player : plugin.getServer().getOnlinePlayers()) {
            startSession(player);
        }
    }

    public void startAutosave() {
        stopAutosave();
        long ticks = Math.max(200L, config.settings().autosaveSeconds() * 20L);
        autosaveTask = plugin.getServer().getScheduler()
                .runTaskTimerAsynchronously(plugin, this::save, ticks, ticks);
    }

    public void stopAutosave() {
        if (autosaveTask != null) {
            autosaveTask.cancel();
            autosaveTask = null;
        }
    }

    /** Gọi trong onDisable: lưu đồng bộ (đã tính cả phiên đang chạy). */
    public void shutdown() {
        stopAutosave();
        save();
    }

    // ------------------------------------------------------------------ sự kiện

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        startSession(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        endSession(event.getPlayer().getUniqueId());
        saveAsync();
    }

    // ------------------------------------------------------------------ truy vấn / chỉnh sửa

    public synchronized long getSeconds(UUID id) {
        return effective(id);
    }

    /** Đặt thời gian chơi mới; bộ đếm tiếp tục tăng từ mốc này. Lưu ngay (bất đồng bộ). */
    public void setSeconds(UUID id, String name, long seconds) {
        synchronized (this) {
            baseSeconds.put(id, Math.max(0L, seconds));
            if (sessionStartNanos.containsKey(id)) {
                sessionStartNanos.put(id, System.nanoTime());
            }
            if (name != null && !name.isBlank()) {
                names.put(id, name);
            }
        }
        saveAsync();
    }

    public void addSeconds(UUID id, String name, long delta) {
        long current;
        synchronized (this) {
            current = effective(id);
        }
        long result;
        try {
            result = Math.addExact(current, delta);
        } catch (ArithmeticException ex) {
            result = Long.MAX_VALUE / 4;
        }
        setSeconds(id, name, result);
    }

    public Optional<Target> findTarget(String input) {
        if (input == null || input.isBlank()) {
            return Optional.empty();
        }
        Player online = plugin.getServer().getPlayerExact(input);
        if (online != null) {
            return Optional.of(new Target(online.getUniqueId(), online.getName()));
        }
        synchronized (this) {
            for (Map.Entry<UUID, String> entry : names.entrySet()) {
                if (entry.getValue().equalsIgnoreCase(input)) {
                    return Optional.of(new Target(entry.getKey(), entry.getValue()));
                }
            }
        }
        OfflinePlayer cached = plugin.getServer().getOfflinePlayerIfCached(input);
        if (cached != null) {
            String name = cached.getName() != null ? cached.getName() : input;
            return Optional.of(new Target(cached.getUniqueId(), name));
        }
        return Optional.empty();
    }

    // ------------------------------------------------------------------ nội bộ

    private long effective(UUID id) {
        long base = baseSeconds.getOrDefault(id, 0L);
        Long start = sessionStartNanos.get(id);
        if (start == null) {
            return base;
        }
        long elapsed = Math.max(0L, (System.nanoTime() - start) / 1_000_000_000L);
        return base + elapsed;
    }

    private synchronized void startSession(Player player) {
        UUID id = player.getUniqueId();
        names.put(id, player.getName());
        baseSeconds.putIfAbsent(id, 0L);
        sessionStartNanos.put(id, System.nanoTime());
    }

    private synchronized void endSession(UUID id) {
        Long start = sessionStartNanos.remove(id);
        if (start != null) {
            long elapsed = Math.max(0L, (System.nanoTime() - start) / 1_000_000_000L);
            baseSeconds.merge(id, elapsed, Long::sum);
        }
    }

    private synchronized Map<UUID, Snapshot> snapshot() {
        Map<UUID, Snapshot> copy = new HashMap<>(baseSeconds.size() * 2);
        for (UUID id : baseSeconds.keySet()) {
            copy.put(id, new Snapshot(effective(id), names.get(id)));
        }
        return copy;
    }

    /** Gom nhiều yêu cầu lưu liên tiếp (ví dụ nhiều người thoát cùng lúc) thành một lần ghi file. */
    public void saveAsync() {
        if (!plugin.isEnabled()) {
            save();
            return;
        }
        if (saveQueued.compareAndSet(false, true)) {
            plugin.getServer().getScheduler().runTaskAsynchronously(plugin, () -> {
                saveQueued.set(false);
                save();
            });
        }
    }

    /** Ghi file an toàn (ghi file tạm rồi đổi tên) - có thể gọi từ bất kỳ luồng nào. */
    public void save() {
        Map<UUID, Snapshot> snap = snapshot();
        YamlConfiguration yaml = new YamlConfiguration();
        for (Map.Entry<UUID, Snapshot> entry : snap.entrySet()) {
            String path = "players." + entry.getKey();
            yaml.set(path + ".seconds", entry.getValue().seconds());
            if (entry.getValue().name() != null) {
                yaml.set(path + ".name", entry.getValue().name());
            }
        }

        synchronized (fileLock) {
            try {
                Path target = dataFile.toPath();
                Files.createDirectories(target.getParent());
                Path temp = target.resolveSibling(FILE_NAME + ".tmp");
                Files.writeString(temp, yaml.saveToString(), StandardCharsets.UTF_8);
                try {
                    Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                } catch (AtomicMoveNotSupportedException ex) {
                    Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
                }
            } catch (IOException ex) {
                plugin.getLogger().log(Level.SEVERE, "Không thể lưu " + FILE_NAME, ex);
            }
        }
    }
}
