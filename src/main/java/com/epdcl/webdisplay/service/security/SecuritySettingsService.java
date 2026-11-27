package com.epdcl.webdisplay.service.security;

import com.epdcl.webdisplay.entity.AppSetting;
import com.epdcl.webdisplay.repo.AppSettingRepository;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Admin-configurable security limits, stored in the existing app_settings table
 * (the same place as the site theme). Missing rows fall back to safe defaults.
 */
@Service
public class SecuritySettingsService {

    public static final String PER_TRANSFER_LIMIT = "transfer.per_transaction_limit";
    public static final String DAILY_LIMIT = "transfer.daily_limit";
    public static final String OTP_THRESHOLD = "transfer.otp_threshold";
    public static final String REVIEW_THRESHOLD = "transfer.review_threshold";
    public static final String LOGIN_MAX_ATTEMPTS = "login.max_failed_attempts";
    public static final String LOGIN_LOCK_MINUTES = "login.lock_minutes";

    private static final BigDecimal MAX_MONEY = new BigDecimal("100000000000.00");

    /** Current values. Amounts in rupees with 2 decimals. */
    public record Settings(
            BigDecimal perTransferLimit,
            BigDecimal dailyLimit,
            BigDecimal otpThreshold,
            BigDecimal reviewThreshold,
            int loginMaxAttempts,
            int loginLockMinutes) {

        public static Settings defaults() {
            return new Settings(
                    new BigDecimal("100000.00"),
                    new BigDecimal("200000.00"),
                    new BigDecimal("10000.00"),
                    new BigDecimal("50000.00"),
                    5,
                    15);
        }

        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("perTransferLimit", perTransferLimit);
            m.put("dailyLimit", dailyLimit);
            m.put("otpThreshold", otpThreshold);
            m.put("reviewThreshold", reviewThreshold);
            m.put("loginMaxAttempts", loginMaxAttempts);
            m.put("loginLockMinutes", loginLockMinutes);
            return m;
        }
    }

    private final AppSettingRepository repository;

    public SecuritySettingsService(AppSettingRepository repository) {
        this.repository = repository;
    }

    @Transactional(readOnly = true)
    public Settings get() {
        Settings d = Settings.defaults();
        return new Settings(
                money(PER_TRANSFER_LIMIT, d.perTransferLimit()),
                money(DAILY_LIMIT, d.dailyLimit()),
                money(OTP_THRESHOLD, d.otpThreshold()),
                money(REVIEW_THRESHOLD, d.reviewThreshold()),
                integer(LOGIN_MAX_ATTEMPTS, d.loginMaxAttempts(), 3, 20),
                integer(LOGIN_LOCK_MINUTES, d.loginLockMinutes(), 1, 1440));
    }

    /**
     * Validates and saves new values. Returns a human-readable list of what
     * changed (for the audit log); empty when nothing changed.
     */
    @Transactional
    public List<String> update(Map<String, Object> body) {
        if (body == null) {
            throw new IllegalArgumentException("Settings are required.");
        }
        Settings current = get();
        Settings next = new Settings(
                parseMoney(body.get("perTransferLimit"), "Per-transfer limit", current.perTransferLimit()),
                parseMoney(body.get("dailyLimit"), "Daily limit", current.dailyLimit()),
                parseMoney(body.get("otpThreshold"), "OTP threshold", current.otpThreshold()),
                parseMoney(body.get("reviewThreshold"), "Review threshold", current.reviewThreshold()),
                parseInt(body.get("loginMaxAttempts"), "Failed sign-ins before lock", current.loginMaxAttempts(), 3, 20),
                parseInt(body.get("loginLockMinutes"), "Lock duration (minutes)", current.loginLockMinutes(), 1, 1440));

        if (next.perTransferLimit().compareTo(next.dailyLimit()) > 0) {
            throw new IllegalArgumentException("The per-transfer limit cannot be higher than the daily limit.");
        }

        List<String> changes = new ArrayList<>();
        save(PER_TRANSFER_LIMIT, current.perTransferLimit().toPlainString(), next.perTransferLimit().toPlainString(), changes);
        save(DAILY_LIMIT, current.dailyLimit().toPlainString(), next.dailyLimit().toPlainString(), changes);
        save(OTP_THRESHOLD, current.otpThreshold().toPlainString(), next.otpThreshold().toPlainString(), changes);
        save(REVIEW_THRESHOLD, current.reviewThreshold().toPlainString(), next.reviewThreshold().toPlainString(), changes);
        save(LOGIN_MAX_ATTEMPTS, String.valueOf(current.loginMaxAttempts()), String.valueOf(next.loginMaxAttempts()), changes);
        save(LOGIN_LOCK_MINUTES, String.valueOf(current.loginLockMinutes()), String.valueOf(next.loginLockMinutes()), changes);
        return changes;
    }

    private void save(String key, String oldValue, String newValue, List<String> changes) {
        boolean exists = repository.existsById(key);
        if (exists && oldValue.equals(newValue)) {
            return;
        }
        AppSetting setting = repository.findById(key).orElseGet(() -> {
            AppSetting created = new AppSetting();
            created.setSettingKey(key);
            return created;
        });
        setting.setSettingValue(newValue);
        repository.save(setting);
        if (!oldValue.equals(newValue)) {
            changes.add(key + ": " + oldValue + " -> " + newValue);
        }
    }

    private BigDecimal money(String key, BigDecimal fallback) {
        return repository.findById(key)
                .map(AppSetting::getSettingValue)
                .map(v -> {
                    try {
                        BigDecimal b = new BigDecimal(v.trim()).setScale(2, RoundingMode.HALF_UP);
                        return b.signum() > 0 && b.compareTo(MAX_MONEY) <= 0 ? b : fallback;
                    } catch (NumberFormatException ex) {
                        return fallback;
                    }
                })
                .orElse(fallback);
    }

    private int integer(String key, int fallback, int min, int max) {
        return repository.findById(key)
                .map(AppSetting::getSettingValue)
                .map(v -> {
                    try {
                        int i = Integer.parseInt(v.trim());
                        return i >= min && i <= max ? i : fallback;
                    } catch (NumberFormatException ex) {
                        return fallback;
                    }
                })
                .orElse(fallback);
    }

    static BigDecimal parseMoney(Object raw, String label, BigDecimal current) {
        if (raw == null || raw.toString().isBlank()) {
            return current;
        }
        BigDecimal value;
        try {
            value = new BigDecimal(raw.toString().trim());
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException(label + " must be a number.");
        }
        if (value.signum() <= 0) {
            throw new IllegalArgumentException(label + " must be greater than zero.");
        }
        if (value.stripTrailingZeros().scale() > 2) {
            throw new IllegalArgumentException(label + " can have at most 2 decimal places.");
        }
        if (value.compareTo(MAX_MONEY) > 0) {
            throw new IllegalArgumentException(label + " is too large.");
        }
        return value.setScale(2, RoundingMode.UNNECESSARY);
    }

    static int parseInt(Object raw, String label, int current, int min, int max) {
        if (raw == null || raw.toString().isBlank()) {
            return current;
        }
        int value;
        try {
            value = new BigDecimal(raw.toString().trim()).intValueExact();
        } catch (NumberFormatException | ArithmeticException ex) {
            throw new IllegalArgumentException(label + " must be a whole number.");
        }
        if (value < min || value > max) {
            throw new IllegalArgumentException(label + " must be between " + min + " and " + max + ".");
        }
        return value;
    }
}
