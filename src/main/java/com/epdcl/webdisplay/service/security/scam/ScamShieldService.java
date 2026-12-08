package com.epdcl.webdisplay.service.security.scam;

import com.epdcl.webdisplay.audit.AuditService;
import com.epdcl.webdisplay.entity.Account;
import com.epdcl.webdisplay.entity.ScamAlert;
import com.epdcl.webdisplay.entity.ScamCheck;
import com.epdcl.webdisplay.entity.User;
import com.epdcl.webdisplay.exception.TransferException;
import com.epdcl.webdisplay.repo.AccountRepository;
import com.epdcl.webdisplay.repo.ScamAlertRepository;
import com.epdcl.webdisplay.repo.ScamCheckRepository;
import com.epdcl.webdisplay.service.security.transfer.TransferOtpService;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import jakarta.servlet.http.HttpServletRequest;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Scam Shield: three safety questions before a risky transfer.
 *
 * Flow (see AccountServiceImpl.transfer and AccountController.transfer):
 *   1. transfer() throws ScamCheckRequiredException (nothing saved, no code sent)
 *   2. issue()    creates a PENDING check for that exact transfer (own transaction)
 *   3. answer()   PENDING -> PASSED (all "No") or BLOCKED (any "Yes": alert + cooling-off)
 *   4. transfer() is sent again with the check id; consumePassed() uses it up
 *      inside the money transaction.
 *
 * LOCK ORDER (prevents deadlocks), the same everywhere:
 *     1. the CUSTOMER row   (cooling-off is per customer, across all their accounts)
 *     2. the account row(s) (the transfer locks sender + recipient in id order)
 *     3. the check / alert row
 * Locking the customer row means a "Yes" answer and a transfer from ANY account
 * of that customer are handled one after the other. (Today the app allows one
 * account per customer, but the database does not enforce that, so the lock does
 * not rely on it.)
 *
 * This is a warning-and-intervention step, not scam detection: it cannot force
 * a coached customer to answer honestly.
 */
@Service
public class ScamShieldService {

    private static final Logger log = LogManager.getLogger("TRANSFER_SECURITY");
    private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("dd MMM yyyy, hh:mm a", Locale.ENGLISH);

    /** The questions. The server owns the text; the browser only sends Yes/No per id. */
    public enum Question {
        ON_CALL("Is someone on a phone or video call with you right now, telling you to make this payment?",
                "Someone is guiding you on a call",
                "Scammers stay on the phone or video call so you cannot stop and think or ask anyone. "
                        + "No genuine bank, police officer or company will tell you to make a payment while they wait on the line."),
        AUTHORITY("Did someone claiming to be police, CBI, customs, RBI or a bank ask you to move money?",
                "Someone claiming to be an official asked you to move money",
                "This is how \"digital arrest\" scams work. Police, CBI, customs and RBI never arrest anyone on a video call "
                        + "and never ask you to move money to a \"safe\" or \"verification\" account."),
        RETURNS("Were you promised high or guaranteed returns, or asked to pay to release your earnings?",
                "You were promised returns or asked to pay to release earnings",
                "Guaranteed or very high returns, and fees to \"release\" profits, are the signs of investment and task scams. "
                        + "Most of the money lost to online fraud in India goes to these schemes.");

        private final String text;
        private final String title;
        private final String explanation;

        Question(String text, String title, String explanation) {
            this.text = text;
            this.title = title;
            this.explanation = explanation;
        }

        public String text() { return text; }
        public String title() { return title; }
        public String explanation() { return explanation; }
    }

    public static final String WARNING = "If anyone told you how to answer these questions, that is a scam. Stop and hang up.";

    public record Issued(String checkId, int expiresInSeconds, boolean reused) { }

    @PersistenceContext
    private EntityManager em;

    private final ScamCheckRepository checks;
    private final ScamAlertRepository alerts;
    private final AccountRepository accounts;
    private final AuditService audit;
    private final boolean enabled;
    private final int coolingOffMinutes;
    private final int checkValidMinutes;

    public ScamShieldService(ScamCheckRepository checks, ScamAlertRepository alerts, AccountRepository accounts,
                             AuditService audit,
                             @Value("${app.scam-shield.enabled:true}") boolean enabled,
                             @Value("${app.scam-shield.cooling-off-minutes:30}") int coolingOffMinutes,
                             @Value("${app.scam-shield.check-valid-minutes:10}") int checkValidMinutes) {
        if (coolingOffMinutes < 1 || checkValidMinutes < 1) {
            throw new IllegalArgumentException("app.scam-shield.cooling-off-minutes and check-valid-minutes must be at least 1");
        }
        this.checks = checks;
        this.alerts = alerts;
        this.accounts = accounts;
        this.audit = audit;
        this.enabled = enabled;
        this.coolingOffMinutes = coolingOffMinutes;
        this.checkValidMinutes = checkValidMinutes;
    }

    public boolean enabled() {
        return enabled;
    }

    public static List<Map<String, String>> questions() {
        List<Map<String, String>> out = new ArrayList<>();
        for (Question q : Question.values()) {
            Map<String, String> m = new LinkedHashMap<>();
            m.put("id", q.name());
            m.put("text", q.text());
            out.add(m);
        }
        return out;
    }

    // ================================================================ inside the transfer transaction

    /**
     * Step 1 of the lock order: locks the customer's row (SELECT ... FOR UPDATE).
     * Called first by the transfer, issue(), answer() and decide().
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void lockCustomer(Long customerId) {
        if (customerId == null) {
            return;
        }
        em.createNativeQuery("SELECT customer_id FROM customers WHERE customer_id = ? FOR UPDATE")
                .setParameter(1, customerId)
                .getResultList();
    }

    /**
     * Refuses the transfer while the customer is in a cooling-off period: new
     * recipients, and the recipient named in any active alert. People the
     * customer has paid before can still be paid. Runs inside the transfer
     * transaction AFTER the sender account is locked, so a "Yes" committed
     * just before is always seen.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void enforceCoolingOff(Long customerId, boolean newRecipient, String recipientAccountNumber) {
        if (!enabled || customerId == null) {
            return;
        }
        List<ScamAlert> active = alerts.findByCustomerIdAndStatusAndCoolingUntilAfter(
                customerId, ScamAlert.OPEN, LocalDateTime.now());
        if (active.isEmpty()) {
            return;
        }
        boolean sameRecipient = active.stream()
                .anyMatch(a -> a.getRecipientAccountNumber().equalsIgnoreCase(recipientAccountNumber.trim()));
        if (newRecipient || sameRecipient) {
            LocalDateTime until = active.stream().map(ScamAlert::getCoolingUntil).max(LocalDateTime::compareTo).get();
            long minutes = Math.max(1, (Duration.between(LocalDateTime.now(), until).getSeconds() + 59) / 60);
            throw new TransferException(HttpStatus.LOCKED, "SCAM_COOLING_OFF",
                    "For your safety, payments to new recipients are paused for about " + minutes
                            + " more minute(s) after your answers to the safety questions. "
                            + "If someone is pressuring you, hang up and call the cybercrime helpline 1930. "
                            + "Payments to people you have paid before still work.");
        }
    }

    /**
     * Uses up an answered (PASSED) check for this exact transfer. Called inside
     * the transfer transaction after the accounts are locked. False = not valid
     * (missing, invented, another user's, other transfer, expired, already used,
     * not answered or blocked).
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean consumePassed(Long userId, String checkId, String bindingHash) {
        if (checkId == null || checkId.isBlank() || checkId.length() > 36) {
            return false;
        }
        return checks.consume(checkId.trim(), userId, bindingHash, LocalDateTime.now()) == 1;
    }

    // ================================================================ issue (own transaction)

    /**
     * Creates (or reuses) the PENDING check for one exact transfer. Called by the
     * controller AFTER the transfer transaction rolled back, so the check is kept.
     *
     * The customer row, then the sender account row, are locked first: two
     * identical requests at the same moment are handled one after the other, and
     * the second finds and reuses the first one's check instead of creating a
     * duplicate.
     */
    @Transactional
    public Issued issue(Long userId, Long customerId, Long senderAccountId, String recipientAccountNumber,
                        BigDecimal amount) {
        lockCustomer(customerId);
        accounts.findByIdForUpdate(senderAccountId)
                .orElseThrow(() -> new TransferException(HttpStatus.NOT_FOUND, "ACCOUNT_NOT_FOUND", "Account not found"));
        String recipient = recipientAccountNumber.trim();
        String binding = TransferOtpService.binding(senderAccountId, recipient, amount);
        LocalDateTime now = LocalDateTime.now();

        ScamCheck existing = checks.findFirstByUserIdAndBindingHashAndStatusAndExpiresAtAfterOrderByIdDesc(
                userId, binding, ScamCheck.PENDING, now).orElse(null);
        if (existing != null) {
            return new Issued(existing.getCheckId(), secondsLeft(existing.getExpiresAt(), now), true);
        }
        ScamCheck c = new ScamCheck();
        c.setCheckId(UUID.randomUUID().toString());
        c.setUserId(userId);
        c.setCustomerId(customerId);
        c.setSenderAccountId(senderAccountId);
        c.setRecipientAccountNumber(recipient);
        c.setAmount(amount);
        c.setBindingHash(binding);
        c.setStatus(ScamCheck.PENDING);
        c.setExpiresAt(now.plusMinutes(checkValidMinutes));
        checks.save(c);
        return new Issued(c.getCheckId(), checkValidMinutes * 60, false);
    }

    // ================================================================ answer (own transaction)

    /**
     * Records the customer's answers. Body: {"checkId": "...", "answers": {"ON_CALL": false, ...}}.
     * All three questions must be answered with true/false.
     *
     * Lock order: customer, sender account, then the check row. A "Yes" saves the
     * BLOCKED check, the alert and the cooling-off in this one transaction.
     */
    @Transactional
    public Map<String, Object> answer(User user, String checkId, Object answersObject, HttpServletRequest request) {
        Map<Question, Boolean> answers = parseAnswers(answersObject);
        String id = checkId == null ? "" : checkId.trim();
        if (id.isEmpty() || id.length() > 36) {
            throw new TransferException(HttpStatus.BAD_REQUEST, "SCAM_CHECK_ID_REQUIRED",
                    "The safety check is missing. Please start the transfer again.");
        }

        // 1) Which customer and sender account? Read without locking (scalar: no entity is loaded).
        Long senderAccountId = checks.findSenderAccountId(id, user.getId()).orElseThrow(() ->
                new TransferException(HttpStatus.NOT_FOUND, "SCAM_CHECK_NOT_FOUND",
                        "This safety check was not found. Please start the transfer again."));
        lockCustomer(checks.findCustomerId(id, user.getId()).orElse(null));
        // 2) Lock the sender account (same order as transfer and issue).
        Account sender = accounts.findByIdForUpdate(senderAccountId).orElseThrow(() ->
                new TransferException(HttpStatus.NOT_FOUND, "ACCOUNT_NOT_FOUND", "Account not found"));
        // 3) Lock the check and validate again under the lock.
        ScamCheck c = checks.findForUpdate(id).orElseThrow(() ->
                new TransferException(HttpStatus.NOT_FOUND, "SCAM_CHECK_NOT_FOUND",
                        "This safety check was not found. Please start the transfer again."));
        if (!c.getUserId().equals(user.getId())) {
            throw new TransferException(HttpStatus.NOT_FOUND, "SCAM_CHECK_NOT_FOUND",
                    "This safety check was not found. Please start the transfer again.");
        }
        if (!ScamCheck.PENDING.equals(c.getStatus())) {
            throw new TransferException(HttpStatus.CONFLICT, "SCAM_CHECK_ALREADY_ANSWERED",
                    "These questions were already answered. Please start the transfer again.");
        }
        LocalDateTime now = LocalDateTime.now();
        if (!c.getExpiresAt().isAfter(now)) {
            throw new TransferException(HttpStatus.GONE, "SCAM_CHECK_EXPIRED",
                    "The safety questions expired. Please start the transfer again.");
        }

        StringBuilder stored = new StringBuilder();
        List<Question> yes = new ArrayList<>();
        for (Question q : Question.values()) {
            boolean y = answers.get(q);
            if (stored.length() > 0) stored.append(',');
            stored.append(q.name()).append('=').append(y ? 'Y' : 'N');
            if (y) yes.add(q);
        }
        c.setAnswers(stored.toString());
        c.setAnsweredAt(now);

        Map<String, Object> out = new LinkedHashMap<>();
        if (yes.isEmpty()) {
            c.setStatus(ScamCheck.PASSED);
            c.setExpiresAt(now.plusMinutes(checkValidMinutes));     // time for the one-time code step
            checks.save(c);
            audit.recordActivity(user, "SCAM_CHECK_PASSED", "Answered No to all safety questions for a transfer of "
                    + c.getAmount().toPlainString() + " to account " + mask(c.getRecipientAccountNumber()), request);
            out.put("result", ScamCheck.PASSED);
            out.put("scamCheckId", c.getCheckId());
            out.put("expiresInSeconds", checkValidMinutes * 60);
            out.put("message", "Thank you. Continue with your transfer.");
            return out;
        }

        c.setStatus(ScamCheck.BLOCKED);
        checks.save(c);
        String yesCodes = String.join(",", yes.stream().map(Enum::name).toList());
        LocalDateTime until = now.plusMinutes(coolingOffMinutes);
        ScamAlert a = new ScamAlert();
        a.setCheckId(c.getCheckId());
        a.setCustomerId(c.getCustomerId());
        a.setUserId(c.getUserId());
        a.setSenderAccountId(sender.getId());
        a.setSenderAccountNumber(sender.getAccountNumber());
        a.setSenderName(sender.getAccountHolderName());
        a.setRecipientAccountNumber(c.getRecipientAccountNumber());
        a.setRecipientName(accounts.findByAccountNumber(c.getRecipientAccountNumber())
                .map(Account::getAccountHolderName).orElse(null));
        a.setAmount(c.getAmount());
        a.setAnsweredYes(yesCodes);
        a.setStatus(ScamAlert.OPEN);
        a.setCoolingUntil(until);
        alerts.save(a);
        audit.recordActivity(user, "SCAM_CHECK_BLOCKED", "Transfer of " + c.getAmount().toPlainString()
                + " to account " + mask(c.getRecipientAccountNumber()) + " stopped: answered Yes to " + yesCodes
                + ". New recipients paused for " + coolingOffMinutes + " minutes.", request);
        log.warn("SCAM_CHECK_BLOCKED alert={} customer={} account={} amount={} yes={}",
                a.getId(), c.getCustomerId(), mask(sender.getAccountNumber()), c.getAmount(), yesCodes);

        List<Map<String, String>> explained = new ArrayList<>();
        for (Question q : yes) {
            Map<String, String> m = new LinkedHashMap<>();
            m.put("id", q.name());
            m.put("title", q.title());
            m.put("explanation", q.explanation());
            explained.add(m);
        }
        out.put("result", ScamCheck.BLOCKED);
        out.put("explanations", explained);
        out.put("coolingOffMinutes", coolingOffMinutes);
        out.put("helpline", "1930");
        out.put("reportUrl", "https://cybercrime.gov.in");
        out.put("message", "We stopped this payment to protect you. No money has left your account.");
        return out;
    }

    private static Map<Question, Boolean> parseAnswers(Object answersObject) {
        if (!(answersObject instanceof Map<?, ?> raw)) {
            throw new TransferException(HttpStatus.BAD_REQUEST, "SCAM_ANSWERS_INVALID",
                    "Please answer all the safety questions.");
        }
        Map<Question, Boolean> out = new java.util.EnumMap<>(Question.class);
        for (Map.Entry<?, ?> e : raw.entrySet()) {
            Question q;
            try {
                q = Question.valueOf(String.valueOf(e.getKey()));
            } catch (IllegalArgumentException unknown) {
                throw new TransferException(HttpStatus.BAD_REQUEST, "SCAM_ANSWERS_INVALID",
                        "Unknown safety question. Please refresh the page and start the transfer again.");
            }
            if (!(e.getValue() instanceof Boolean b)) {
                throw new TransferException(HttpStatus.BAD_REQUEST, "SCAM_ANSWERS_INVALID",
                        "Please answer every safety question with Yes or No.");
            }
            out.put(q, b);
        }
        if (out.size() != Question.values().length) {
            throw new TransferException(HttpStatus.BAD_REQUEST, "SCAM_ANSWERS_INVALID",
                    "Please answer all the safety questions.");
        }
        return out;
    }

    // ================================================================ bank manager

    @Transactional(readOnly = true)
    public Map<String, Object> queue(boolean open) {
        List<ScamAlert> list = open
                ? alerts.findTop100ByStatusOrderByCreatedAtDesc(ScamAlert.OPEN)
                : alerts.findTop100ByStatusNotOrderByReviewedAtDesc(ScamAlert.OPEN);
        LocalDateTime now = LocalDateTime.now();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("openCount", alerts.countByStatus(ScamAlert.OPEN));
        out.put("alerts", list.stream().map(a -> toMap(a, now)).toList());
        return out;
    }

    /**
     * CLEAR closes only this alert (its cooling-off no longer applies; other
     * active alerts still do). ESCALATE closes it and freezes outgoing transfers
     * on the sender's account (restored with the existing unfreeze flow).
     * Lock order: customer, sender account, then the alert row.
     */
    @Transactional
    public Map<String, Object> decide(Long alertId, boolean escalate, String note, User manager, HttpServletRequest request) {
        String cleanNote = note == null ? "" : note.trim();
        if (cleanNote.length() < 5) {
            throw new IllegalArgumentException("Please write a short note (at least 5 characters) explaining your decision.");
        }
        if (cleanNote.length() > 500) {
            cleanNote = cleanNote.substring(0, 500);
        }
        // Scalar read (no entity loaded), so the locked read below returns fresh state.
        Long senderAccountId = alerts.findSenderAccountId(alertId)
                .orElseThrow(() -> new IllegalArgumentException("Scam alert not found."));
        lockCustomer(alerts.findCustomerId(alertId).orElse(null));
        accounts.findByIdForUpdate(senderAccountId);
        ScamAlert a = alerts.findForUpdate(alertId).orElseThrow(() -> new IllegalArgumentException("Scam alert not found."));
        if (!ScamAlert.OPEN.equals(a.getStatus())) {
            throw new IllegalArgumentException("This alert was already closed by " + a.getReviewedBy() + ".");
        }
        LocalDateTime now = LocalDateTime.now();
        a.setStatus(escalate ? ScamAlert.ESCALATED : ScamAlert.CLEARED);
        a.setReviewedBy(manager.getUsername());
        a.setReviewNote(cleanNote);
        a.setReviewedAt(now);
        alerts.save(a);
        int frozen = 0;
        if (escalate) {
            frozen = accounts.freeze(a.getSenderAccountId(), "scam alert #" + a.getId()
                    + ": customer answered Yes to the scam safety questions", now);
        }
        audit.recordActivity(manager, escalate ? "SCAM_ALERT_ESCALATED" : "SCAM_ALERT_CLEARED",
                "Scam alert #" + a.getId() + " (" + a.getAmount().toPlainString() + " from "
                        + mask(a.getSenderAccountNumber()) + " to " + mask(a.getRecipientAccountNumber()) + ", answered Yes to "
                        + a.getAnsweredYes() + "): " + cleanNote
                        + (frozen > 0 ? " | outgoing transfers frozen on the sender's account" : ""), request);
        return toMap(a, now);
    }

    private static Map<String, Object> toMap(ScamAlert a, LocalDateTime now) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", a.getId());
        m.put("checkId", a.getCheckId());
        m.put("createdAt", a.getCreatedAt() == null ? "-" : a.getCreatedAt().format(WHEN));
        m.put("senderAccountNumber", a.getSenderAccountNumber());
        m.put("senderName", a.getSenderName());
        m.put("recipientAccountNumber", a.getRecipientAccountNumber());
        m.put("recipientName", a.getRecipientName());
        m.put("amount", a.getAmount());
        List<String> titles = new ArrayList<>();
        for (String code : a.getAnsweredYes().split(",")) {
            try {
                titles.add(Question.valueOf(code).title());
            } catch (IllegalArgumentException e) {
                titles.add(code);
            }
        }
        m.put("answeredYes", titles);
        m.put("coolingUntil", a.getCoolingUntil().format(WHEN));
        m.put("coolingActive", ScamAlert.OPEN.equals(a.getStatus()) && a.getCoolingUntil().isAfter(now));
        m.put("status", a.getStatus());
        m.put("reviewedBy", a.getReviewedBy());
        m.put("reviewNote", a.getReviewNote());
        m.put("reviewedAt", a.getReviewedAt() == null ? null : a.getReviewedAt().format(WHEN));
        return m;
    }

    // ================================================================ housekeeping

    @Scheduled(cron = "0 27 * * * *")
    @Transactional
    public void purgeExpired() {
        checks.deleteExpiredBefore(LocalDateTime.now().minusDays(1));
    }

    private static int secondsLeft(LocalDateTime expiresAt, LocalDateTime now) {
        return (int) Math.max(1, Duration.between(now, expiresAt).getSeconds());
    }

    /** "XXXXXX1234": enough for the customer and staff to recognise the account in logs. */
    static String mask(String accountNumber) {
        if (accountNumber == null) return "-";
        String a = accountNumber.trim();
        if (a.length() <= 4) return "****";
        return "X".repeat(a.length() - 4) + a.substring(a.length() - 4);
    }
}
