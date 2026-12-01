package com.example.playtimescaling;

import com.example.playtimescaling.ConfigManager.PlayerSelection;
import com.example.playtimescaling.ConfigManager.Settings;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.entity.Enemy;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Monster;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.entity.EntityDamageEvent.DamageCause;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.inventory.EquipmentSlotGroup;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.List;
import java.util.Locale;
import java.util.OptionalLong;

/**
 * Tăng sức mạnh quái khi spawn dựa trên playtime của người chơi gần nhất.
 *
 * <p>Dùng AttributeModifier (có key cố định, lưu cùng entity) thay vì ghi đè base value:
 * không phá vỡ giá trị vanilla/plugin khác và không bị cộng dồn hai lần.
 */
public final class MobScalingListener implements Listener {

    private final ConfigManager config;
    private final PlaytimeManager playtime;
    private final ScalingCalculator calculator;

    private final NamespacedKey scaledKey;
    private final NamespacedKey damageMultKey;
    private final NamespacedKey healthModKey;
    private final NamespacedKey damageModKey;
    private final NamespacedKey speedModKey;
    private final NamespacedKey knockbackModKey;

    public MobScalingListener(JavaPlugin plugin, ConfigManager config,
                              PlaytimeManager playtime, ScalingCalculator calculator) {
        this.config = config;
        this.playtime = playtime;
        this.calculator = calculator;
        this.scaledKey = new NamespacedKey(plugin, "scaled");
        this.damageMultKey = new NamespacedKey(plugin, "damage_multiplier");
        this.healthModKey = new NamespacedKey(plugin, "playtime_health");
        this.damageModKey = new NamespacedKey(plugin, "playtime_damage");
        this.speedModKey = new NamespacedKey(plugin, "playtime_speed");
        this.knockbackModKey = new NamespacedKey(plugin, "playtime_knockback");
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onSpawn(CreatureSpawnEvent event) {
        Settings s = config.settings();
        if (!s.enabled()) {
            return;
        }
        LivingEntity mob = event.getEntity();
        if (!isScalable(mob, s)) {
            return;
        }
        if (s.ignoredSpawnReasons().contains(event.getSpawnReason().name())) {
            return;
        }
        World world = mob.getWorld();
        if (!isWorldEnabled(world, s)) {
            return;
        }
        if (s.excludedMobs().contains(mob.getType().getKey().getKey().toLowerCase(Locale.ROOT))) {
            return;
        }
        PersistentDataContainer pdc = mob.getPersistentDataContainer();
        if (pdc.has(scaledKey, PersistentDataType.BYTE)) {
            return;
        }

        OptionalLong seconds = resolvePlaytime(mob.getLocation(), world, s);
        if (seconds.isEmpty()) {
            return;
        }
        ScalingProfile profile = calculator.compute(seconds.getAsLong(), world.getDifficulty());
        if (profile.isEmpty()) {
            return;
        }

        applyModifier(mob, Attribute.MAX_HEALTH, healthModKey,
                profile.healthPercent() / 100.0, AttributeModifier.Operation.MULTIPLY_SCALAR_1);
        applyModifier(mob, Attribute.ATTACK_DAMAGE, damageModKey,
                profile.damagePercent() / 100.0, AttributeModifier.Operation.MULTIPLY_SCALAR_1);
        applyModifier(mob, Attribute.MOVEMENT_SPEED, speedModKey,
                profile.speedPercent() / 100.0, AttributeModifier.Operation.MULTIPLY_SCALAR_1);

        AttributeInstance knockback = mob.getAttribute(Attribute.KNOCKBACK_RESISTANCE);
        if (knockback != null) {
            double room = Math.max(0.0, 1.0 - knockback.getBaseValue());
            applyModifier(mob, Attribute.KNOCKBACK_RESISTANCE, knockbackModKey,
                    Math.min(profile.knockbackResistance(), room), AttributeModifier.Operation.ADD_NUMBER);
        }

        // Hồi đầy máu theo máu tối đa mới.
        AttributeInstance maxHealth = mob.getAttribute(Attribute.MAX_HEALTH);
        if (maxHealth != null) {
            mob.setHealth(maxHealth.getValue());
        }

        pdc.set(scaledKey, PersistentDataType.BYTE, (byte) 1);
        pdc.set(damageMultKey, PersistentDataType.DOUBLE, profile.damageMultiplier());
    }

    /**
     * Mob không có thuộc tính ATTACK_DAMAGE cho đòn tầm xa/nổ (tên Skeleton, Creeper...) nên
     * nhân sát thương ở đây. Đòn cận chiến đã được attribute xử lý, bỏ qua để không nhân đôi.
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDamage(EntityDamageByEntityEvent event) {
        if (!config.settings().scaleRangedDamage()) {
            return;
        }
        DamageCause cause = event.getCause();
        if (cause == DamageCause.ENTITY_ATTACK || cause == DamageCause.ENTITY_SWEEP_ATTACK) {
            return;
        }
        Entity damager = event.getDamager();
        if (damager instanceof Projectile projectile && projectile.getShooter() instanceof LivingEntity shooter) {
            damager = shooter;
        }
        if (!(damager instanceof LivingEntity living) || living instanceof Player) {
            return;
        }
        Double multiplier = living.getPersistentDataContainer().get(damageMultKey, PersistentDataType.DOUBLE);
        if (multiplier != null && multiplier > 1.0) {
            event.setDamage(event.getDamage() * multiplier);
        }
    }

    // ------------------------------------------------------------------ nội bộ

    private static boolean isScalable(LivingEntity mob, Settings s) {
        return mob instanceof Monster || (s.includeNonMonsterEnemies() && mob instanceof Enemy);
    }

    private static boolean isWorldEnabled(World world, Settings s) {
        String name = world.getName().toLowerCase(Locale.ROOT);
        if (s.disabledWorlds().contains(name)) {
            return false;
        }
        return s.enabledWorlds().isEmpty() || s.enabledWorlds().contains(name);
    }

    private OptionalLong resolvePlaytime(Location spawn, World world, Settings s) {
        double radius = s.searchRadius();
        double radiusSq = radius * radius;
        long bestSeconds = -1L;
        double bestDistSq = Double.MAX_VALUE;

        for (Player player : world.getNearbyPlayers(spawn, radius)) {
            if (player.isDead()) {
                continue;
            }
            if (s.ignoreSpectators() && player.getGameMode() == GameMode.SPECTATOR) {
                continue;
            }
            double distSq = player.getLocation().distanceSquared(spawn);
            if (distSq > radiusSq) {
                continue;
            }
            long seconds = playtime.getSeconds(player.getUniqueId());
            if (s.selection() == PlayerSelection.NEAREST) {
                if (distSq < bestDistSq) {
                    bestDistSq = distSq;
                    bestSeconds = seconds;
                }
            } else if (seconds > bestSeconds) {
                bestSeconds = seconds;
            }
        }

        if (bestSeconds >= 0L) {
            return OptionalLong.of(bestSeconds);
        }
        if (s.scaleWithoutPlayers()) {
            return OptionalLong.of((long) (s.fallbackHours() * 3600.0));
        }
        return OptionalLong.empty();
    }

    private static void applyModifier(LivingEntity mob, Attribute attribute, NamespacedKey key,
                                      double amount, AttributeModifier.Operation operation) {
        if (amount <= 0.0) {
            return;
        }
        AttributeInstance instance = mob.getAttribute(attribute);
        if (instance == null) {
            return; // mob này không có thuộc tính đó (ví dụ Creeper không có ATTACK_DAMAGE)
        }
        for (AttributeModifier existing : List.copyOf(instance.getModifiers())) {
            if (key.equals(existing.getKey())) {
                instance.removeModifier(existing);
            }
        }
        instance.addModifier(new AttributeModifier(key, amount, operation, EquipmentSlotGroup.ANY));
    }
}
