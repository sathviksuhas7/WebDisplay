package com.epdcl.webdisplay.service.security.incident;

import com.epdcl.webdisplay.entity.AppSetting;
import com.epdcl.webdisplay.repo.AppSettingRepository;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Emergency Security Mode: switches an admin turns on during an attack and off
 * again afterwards. Each switch is separate so only what is needed is restricted.
 *
 * <p>Never restricted: signing in, viewing accounts and statements, the Security
 * Center, "This wasn't me", Helpdesk tickets and all staff work.
 *
 * <p>Stored in the existing app_settings table, so every server sees the same
 * state; read through a 3-second cache because transfers and sign-ins check it.
 */
@Service
public class EmergencyModeService {

    public static final String PAUSE_ALL_TRANSFERS = "emergency.pause_all_transfers";
    public static final String PAUSE_NEW_RECIPIENTS = "emergency.pause_new_recipients";
    public static final String OTP_ALL_TRANSFERS = "emergency.otp_all_transfers";
    public static final String STRICT_LOGIN = "emergency.strict_login";
    public static final String CUSTOMER_NOTICE = "emergency.customer_notice";
    public static final String CHANGED_BY = "emergency.changed_by";

    public static final String DEFAULT_NOTICE =
            "For your security, some services are temporarily restricted. Your money is safe.";

    /** Strict sign-in: at most this many wrong passwords before the lock... */
    public static final int STRICT_MAX_ATTEMPTS = 3;
    /** ...and a first lock of at least this many minutes. */
    public static final int STRICT_LOCK_MINUTES = 15;

    public record State(boolean pauseAllTransfers, boolean pauseNewRecipients, boolean otpAllTransfers,
                        boolean strictLogin, String customerNotice, String changedBy, LocalDateTime changedAt) {

        public static final State NORMAL = new State(false, false, false, false, "", "", null);

        public boolean active() {
            return pauseAllTransfers || pauseNewRecipients || otpAllTransfers || strictLogin;
        }

        /** The text customers see while any switch is on ("" when everything is normal). */
        public String noticeForCustomers() {
            if (!active()) return "";
            return customerNotice == null || customerNotice.isBlank() ? DEFAULT_NOTICE : customerNotice;
        }

        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("active", active());
            m.put("pauseAllTransfers", pauseAllTransfers);
            m.put("pauseNewRecipients", pauseNewRecipients);
            m.put("otpAllTransfers", otpAllTransfers);
            m.put("strictLogin", strictLogin);
            m.put("customerNotice", customerNotice == null ? "" : customerNotice);
            m.put("noticeShownToCustomers", noticeForCustomers());
            m.put("changedBy", changedBy == null ? "" : changedBy);
            m.put("changedAt", changedAt == null ? "" : changedAt.toString());
            return m;
        }
    }

    private final AppSettingRepository repository;
    private final Clock clock;
    private volatile State cached;
    private volatile Instant cachedAt = Instant.EPOCH;

    @org.springframework.beans.factory.annotation.Autowired
    public EmergencyModeService(AppSettingRepository repository) {
        this(repository, Clock.systemDefaultZone());
    }

    public EmergencyModeService(AppSettingRepository repository, Clock clock) {
        this.repository = repository;
        this.clock = clock;
    }

    /**
     * Used only when the switches cannot be read and have never been read since
     * start-up: money stays where it is (all transfers and new beneficiaries
     * paused) until the settings can be read again. Sign-in, viewing accounts
     * and everything else keep working.
     */
    public static final State FAIL_SAFE = new State(true, true, false, false,
            "Some services are temporarily unavailable. Your money is safe; please try again shortly.", "system", null);

    /**
     * Current switches. If they cannot be read, the last state read is kept (for
     * as long as needed); if none was ever read, FAIL_SAFE is used. It never
     * quietly falls back to "normal".
     */
    public State get() {
        State c = cached;
        if (c != null && Instant.now(clock).isBefore(cachedAt.plusSeconds(3))) {
            return c;
        }
        try {
            State fresh = load();
            cached = fresh;
            cachedAt = Instant.now(clock);
            return fresh;
        } catch (RuntimeException ex) {
            org.apache.logging.log4j.LogManager.getLogger("INCIDENT").error(
                    "Emergency Mode settings could not be read ({}); using {}", ex.toString(),
                    c == null ? "FAIL-SAFE (transfers paused)" : "the last known settings");
            return c == null ? FAIL_SAFE : c;
        }
    }

    @Transactional(readOnly = true)
    public State load() {
        LocalDateTime changedAt = repository.findById(PAUSE_ALL_TRANSFERS).map(AppSetting::getUpdatedAt).orElse(null);
        for (String key : new String[]{PAUSE_NEW_RECIPIENTS, OTP_ALL_TRANSFERS, STRICT_LOGIN, CUSTOMER_NOTICE, CHANGED_BY}) {
            LocalDateTime t = repository.findById(key).map(AppSetting::getUpdatedAt).orElse(null);
            if (t != null && (changedAt == null || t.isAfter(changedAt))) changedAt = t;
        }
        return new State(flag(PAUSE_ALL_TRANSFERS), flag(PAUSE_NEW_RECIPIENTS), flag(OTP_ALL_TRANSFERS),
                flag(STRICT_LOGIN), text(CUSTOMER_NOTICE), text(CHANGED_BY), changedAt);
    }

    /**
     * Applies the switches present in the body (missing ones keep their value).
     * Returns what changed, for the audit history; empty when nothing changed.
     */
    @Transactional
    public List<String> update(Map<String, Object> body, String changedBy) {
        if (body == null) throw new IllegalArgumentException("Emergency settings are required.");
        State current = load();
        boolean pauseAll = bool(body, "pauseAllTransfers", current.pauseAllTransfers());
        boolean pauseNew = bool(body, "pauseNewRecipients", current.pauseNewRecipients());
        boolean otpAll = bool(body, "otpAllTransfers", current.otpAllTransfers());
        boolean strict = bool(body, "strictLogin", current.strictLogin());
        String notice = body.containsKey("customerNotice")
                ? (body.get("customerNotice") == null ? "" : body.get("customerNotice").toString().trim())
                : current.customerNotice();
        if (notice.length() > 250) {
            throw new IllegalArgumentException("The customer notice can be at most 250 characters.");
        }

        List<String> changes = new ArrayList<>();
        save(PAUSE_ALL_TRANSFERS, current.pauseAllTransfers(), pauseAll, "Pause all transfers", changes);
        save(PAUSE_NEW_RECIPIENTS, current.pauseNewRecipients(), pauseNew, "Pause transfers to new recipients", changes);
        save(OTP_ALL_TRANSFERS, current.otpAllTransfers(), otpAll, "One-time code for every transfer", changes);
        save(STRICT_LOGIN, current.strictLogin(), strict, "Strict sign-in", changes);
        if (!notice.equals(current.customerNotice() == null ? "" : current.customerNotice())) {
            put(CUSTOMER_NOTICE, notice);
            changes.add("Customer notice: \"" + notice + "\"");
        }
        if (!changes.isEmpty()) {
            put(CHANGED_BY, changedBy == null ? "" : changedBy);
        }
        cached = null;
        return changes;
    }

    /** Turns every switch off (the "back to normal" button). */
    @Transactional
    public List<String> allOff(String changedBy) {
        Map<String, Object> off = new LinkedHashMap<>();
        off.put("pauseAllTransfers", false);
        off.put("pauseNewRecipients", false);
        off.put("otpAllTransfers", false);
        off.put("strictLogin", false);
        return update(off, changedBy);
    }

    private void save(String key, boolean before, boolean after, String label, List<String> changes) {
        if (before == after && repository.existsById(key)) return;
        put(key, String.valueOf(after));
        if (before != after) changes.add(label + ": " + (after ? "ON" : "off"));
    }

    private void put(String key, String value) {
        AppSetting s = repository.findById(key).orElseGet(() -> {
            AppSetting created = new AppSetting();
            created.setSettingKey(key);
            return created;
        });
        s.setSettingValue(value == null ? "" : value);
        repository.save(s);
    }

    private boolean flag(String key) {
        return repository.findById(key).map(AppSetting::getSettingValue).map("true"::equalsIgnoreCase).orElse(false);
    }

    private String text(String key) {
        return repository.findById(key).map(AppSetting::getSettingValue).orElse("");
    }

    private static boolean bool(Map<String, Object> body, String name, boolean current) {
        if (!body.containsKey(name) || body.get(name) == null) return current;
        Object v = body.get(name);
        if (v instanceof Boolean b) return b;
        String s = v.toString().trim();
        if (s.equalsIgnoreCase("true")) return true;
        if (s.equalsIgnoreCase("false")) return false;
        throw new IllegalArgumentException(name + " must be true or false.");
    }
}
