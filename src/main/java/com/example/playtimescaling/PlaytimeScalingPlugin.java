package com.example.playtimescaling;

import org.bukkit.command.PluginCommand;
import org.bukkit.plugin.java.JavaPlugin;

public final class PlaytimeScalingPlugin extends JavaPlugin {

    private ConfigManager configManager;
    private PlaytimeManager playtimeManager;

    @Override
    public void onEnable() {
        saveDefaultConfig();

        configManager = new ConfigManager(this);
        configManager.reload();

        playtimeManager = new PlaytimeManager(this, configManager);
        playtimeManager.load();
        playtimeManager.startAutosave();

        ScalingCalculator calculator = new ScalingCalculator(configManager);

        getServer().getPluginManager().registerEvents(playtimeManager, this);
        getServer().getPluginManager().registerEvents(
                new MobScalingListener(this, configManager, playtimeManager, calculator), this);

        PluginCommand command = getCommand("playtime");
        if (command == null) {
            getLogger().severe("Không tìm thấy lệnh 'playtime' trong plugin.yml - tắt plugin.");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        PlaytimeCommand handler = new PlaytimeCommand(this, configManager, playtimeManager, calculator, this::reloadAll);
        command.setExecutor(handler);
        command.setTabCompleter(handler);

        getLogger().info("PlaytimeMobScaling đã bật.");
    }

    @Override
    public void onDisable() {
        if (playtimeManager != null) {
            playtimeManager.shutdown();
        }
    }

    /** Dùng cho /playtime reload. */
    private void reloadAll() {
        configManager.reload();
        playtimeManager.startAutosave();
    }
}
