package com.example.playtimescaling;

import com.example.playtimescaling.ConfigManager.ScalingMode;
import com.example.playtimescaling.ConfigManager.Settings;
import com.example.playtimescaling.ConfigManager.Tier;
import org.bukkit.Difficulty;

import java.util.List;

/** Tính ScalingProfile từ thời gian chơi + độ khó của world. */
public final class ScalingCalculator {

    private final ConfigManager config;

    public ScalingCalculator(ConfigManager config) {
        this.config = config;
    }

    public ScalingProfile compute(long playtimeSeconds, Difficulty difficulty) {
        Settings s = config.settings();
        double multiplier = s.difficultyMultipliers().getOrDefault(difficulty, 1.0);
        if (multiplier <= 0.0) {
            return ScalingProfile.ZERO;
        }

        double hours = Math.max(0L, playtimeSeconds) / 3600.0;
        double health;
        double damage;
        double speed;
        double knockback;

        if (s.mode() == ScalingMode.TIERS && !s.tiers().isEmpty()) {
            Tier tier = pickTier(s.tiers(), hours);
            if (tier == null) {
                return ScalingProfile.ZERO;
            }
            health = tier.healthPercent();
            damage = tier.damagePercent();
            speed = tier.speedPercent();
            knockback = tier.knockbackResistance();
        } else {
            health = s.health().value(hours);
            damage = s.damage().value(hours);
            speed = s.speed().value(hours);
            knockback = s.knockback().value(hours);
        }

        return new ScalingProfile(
                Math.min(s.health().max(), health * multiplier),
                Math.min(s.damage().max(), damage * multiplier),
                Math.min(s.speed().max(), speed * multiplier),
                Math.min(s.knockback().max(), knockback * multiplier));
    }

    /** Mốc cao nhất có hours <= giờ chơi (danh sách đã sắp xếp tăng dần). */
    private static Tier pickTier(List<Tier> tiers, double hours) {
        Tier best = null;
        for (Tier t : tiers) {
            if (t.hours() <= hours) {
                best = t;
            } else {
                break;
            }
        }
        return best;
    }
}
