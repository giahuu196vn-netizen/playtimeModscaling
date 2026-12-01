package com.example.playtimescaling;

/**
 * Kết quả tính toán sức mạnh cộng thêm cho quái.
 *
 * @param healthPercent        % máu tối đa cộng thêm
 * @param damagePercent        % sát thương cộng thêm
 * @param speedPercent         % tốc độ di chuyển cộng thêm
 * @param knockbackResistance  kháng đẩy lùi cộng thêm (0.0 - 1.0)
 */
public record ScalingProfile(double healthPercent, double damagePercent,
                             double speedPercent, double knockbackResistance) {

    public static final ScalingProfile ZERO = new ScalingProfile(0, 0, 0, 0);

    public boolean isEmpty() {
        return healthPercent <= 0 && damagePercent <= 0 && speedPercent <= 0 && knockbackResistance <= 0;
    }

    /** Hệ số nhân sát thương (1.0 = không đổi). */
    public double damageMultiplier() {
        return 1.0 + damagePercent / 100.0;
    }
}
