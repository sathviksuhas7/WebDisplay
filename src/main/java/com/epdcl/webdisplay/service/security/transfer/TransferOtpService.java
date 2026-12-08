package com.epdcl.webdisplay.service.security.transfer;

import com.epdcl.webdisplay.entity.TransferOtpChallenge;
import com.epdcl.webdisplay.exception.TransferException;
import com.epdcl.webdisplay.repo.TransferOtpChallengeRepository;
import com.epdcl.webdisplay.service.impl.OtpDeliveryService;
import com.epdcl.webdisplay.service.impl.OtpPurpose;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.Locale;
import java.util.UUID;

/**
 * One-time codes for transfers.
 *
 *   issue()   creates a code for exactly one transfer and sends it.
 *   verify()  checks the code the customer typed (wrong tries are counted even
 *             though the transfer itself does not happen).
 *   consume() is called INSIDE the money transaction: the verified code is used
 *             up together with the transfer, so it can authorise only one.
 */
@Service
public class TransferOtpService {

    private static final Logger log = LogManager.getLogger("TRANSFER_SECURITY");

    static final int EXPIRY_MINUTES = 5;
    static final int MAX_ATTEMPTS = 5;
    /** A verified code must be used within this time. */
    static final int USE_WITHIN_MINUTES = 10;

    private static final SecureRandom RANDOM = new SecureRandom();

    public record Issued(String challengeId, String sentTo, int expiresInSeconds) { }

    private final TransferOtpChallengeRepository repository;
    private final PasswordEncoder passwordEncoder;
    private final OtpDeliveryService delivery;

    public TransferOtpService(
            TransferOtpChallengeRepository repository,
            PasswordEncoder passwordEncoder,
            OtpDeliveryService delivery) {
        this.repository = repository;
        this.passwordEncoder = passwordEncoder;
        this.delivery = delivery;
    }

    @Transactional
    public Issued issue(Long userId, String bindingHash, String destination) {
        if (destination == null || destination.isBlank()) {
            throw new TransferException(HttpStatus.UNPROCESSABLE_ENTITY, "NO_OTP_DESTINATION",
                    "We need a verified phone number or e-mail address to send you a one-time code. "
                            + "Please update your profile or contact the Helpdesk.");
        }
        repository.deleteUnusedForUser(userId);
        return create(userId, bindingHash, destination, OtpPurpose.TRANSFER);
    }

    /**
     * Issues a code for one specific purpose (binding) WITHOUT touching the user's
     * other codes. Used for TrustCircle approvals, so approving someone else's
     * payment never invalidates the trusted person's own transfer code.
     */
    @Transactional
    public Issued issueScoped(Long userId, String bindingHash, String destination) {
        if (destination == null || destination.isBlank()) {
            throw new TransferException(HttpStatus.UNPROCESSABLE_ENTITY, "NO_OTP_DESTINATION",
                    "We need a phone number on your profile to send you a one-time code. "
                            + "Please update your profile or contact the Helpdesk.");
        }
        repository.deleteUnusedForUserAndBinding(userId, bindingHash);
        return create(userId, bindingHash, destination, OtpPurpose.TRUSTED_APPROVAL);
    }

    private Issued create(Long userId, String bindingHash, String destination, OtpPurpose purpose) {
        String code = String.format("%06d", RANDOM.nextInt(1_000_000));
        TransferOtpChallenge c = new TransferOtpChallenge();
        c.setChallengeId(UUID.randomUUID().toString());
        c.setUserId(userId);
        c.setBindingHash(bindingHash);
        c.setSentTo(mask(destination));
        c.setOtpHash(passwordEncoder.encode(code));
        c.setAttempts(0);
        c.setExpiresAt(LocalDateTime.now().plusMinutes(EXPIRY_MINUTES));
        repository.save(c);

        delivery.deliverOtp(destination.trim(), code, purpose);
        log.info("TRANSFER_OTP_ISSUED userId={} challenge={} sentTo={}", userId, c.getChallengeId(), c.getSentTo());
        return new Issued(c.getChallengeId(), c.getSentTo(), EXPIRY_MINUTES * 60);
    }

    /**
     * Checks a typed code. Runs in its own transaction so that wrong attempts
     * are remembered even though no transfer happens.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW, noRollbackFor = TransferException.class)
    public void verify(Long userId, String challengeId, String code, String bindingHash) {
        if (challengeId == null || challengeId.isBlank() || code == null || !code.trim().matches("\\d{6}")) {
            throw new TransferException(HttpStatus.BAD_REQUEST, "OTP_INVALID", "Enter the 6-digit code we sent you.");
        }
        TransferOtpChallenge c = repository.findForUpdate(challengeId.trim())
                .filter(x -> x.getUserId().equals(userId))
                .orElseThrow(() -> new TransferException(HttpStatus.BAD_REQUEST, "OTP_NOT_FOUND",
                        "This code has expired or was replaced. Please request a new code."));

        if (!c.getBindingHash().equals(bindingHash)) {
            throw new TransferException(HttpStatus.BAD_REQUEST, "OTP_DIFFERENT_TRANSFER",
                    "This code was sent for a different transfer (account, recipient or amount changed). "
                            + "Please request a new code.");
        }
        if (c.getUsedAt() != null) {
            // A browser retry of the SAME completed transfer: let the transfer's
            // duplicate-request check answer with the original result. The code
            // itself can never authorise anything again (consume() refuses it).
            if (passwordEncoder.matches(code.trim(), c.getOtpHash())) {
                return;
            }
            throw new TransferException(HttpStatus.BAD_REQUEST, "OTP_USED", "This code has already been used.");
        }
        if (LocalDateTime.now().isAfter(c.getExpiresAt())) {
            repository.delete(c);
            throw new TransferException(HttpStatus.BAD_REQUEST, "OTP_EXPIRED", "This code has expired. Please request a new code.");
        }
        if (c.getVerifiedAt() != null) {
            return; // already verified (e.g. the transfer is being retried)
        }
        if (c.getAttempts() >= MAX_ATTEMPTS) {
            repository.delete(c);
            throw new TransferException(HttpStatus.BAD_REQUEST, "OTP_TOO_MANY_ATTEMPTS",
                    "Too many wrong codes. Please request a new code.");
        }
        if (!passwordEncoder.matches(code.trim(), c.getOtpHash())) {
            c.setAttempts(c.getAttempts() + 1);
            int left = MAX_ATTEMPTS - c.getAttempts();
            log.warn("TRANSFER_OTP_WRONG userId={} challenge={} attemptsLeft={}", userId, c.getChallengeId(), left);
            if (left <= 0) {
                repository.delete(c);
                throw new TransferException(HttpStatus.BAD_REQUEST, "OTP_TOO_MANY_ATTEMPTS",
                        "Too many wrong codes. Please request a new code.");
            }
            repository.save(c);
            throw new TransferException(HttpStatus.BAD_REQUEST, "OTP_WRONG",
                    "Incorrect code. " + left + (left == 1 ? " attempt" : " attempts") + " left.");
        }
        c.setVerifiedAt(LocalDateTime.now());
        repository.save(c);
    }

    /**
     * Uses up a verified code inside the transfer transaction. If the transfer
     * then fails and rolls back, the code is NOT used up and can be retried.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void consume(Long userId, String challengeId, String bindingHash) {
        TransferOtpChallenge c = challengeId == null ? null
                : repository.findForUpdate(challengeId.trim()).orElse(null);
        LocalDateTime now = LocalDateTime.now();
        if (c == null || !c.getUserId().equals(userId) || !c.getBindingHash().equals(bindingHash)
                || c.getVerifiedAt() == null || c.getUsedAt() != null
                || c.getVerifiedAt().plusMinutes(USE_WITHIN_MINUTES).isBefore(now)) {
            throw new TransferException(HttpStatus.BAD_REQUEST, "OTP_NOT_VERIFIED",
                    "The one-time code for this transfer is missing or no longer valid. Please request a new code.");
        }
        c.setUsedAt(now);
        repository.save(c);
    }

    @Scheduled(cron = "0 23 * * * *")
    @Transactional
    public void purgeExpired() {
        repository.deleteExpiredBefore(LocalDateTime.now().minusDays(1));
    }

    /** Ties a code to one exact transfer. */
    public static String binding(Long senderAccountId, String recipientAccountNumber, BigDecimal amount) {
        String text = senderAccountId + "|" + recipientAccountNumber.trim().toUpperCase(Locale.ROOT)
                + "|" + amount.setScale(2).toPlainString();
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** "98******21" for phones, "ra***@gmail.com" for e-mail. */
    public static String mask(String destination) {
        String d = destination.trim();
        int at = d.indexOf('@');
        if (at > 0) {
            String name = d.substring(0, at);
            String shown = name.length() <= 2 ? name.substring(0, 1) : name.substring(0, 2);
            String masked = shown + "***" + d.substring(at);
            return masked.length() > 80 ? masked.substring(0, 80) : masked;
        }
        String digits = d.replaceAll("[^0-9+]", "");
        if (digits.length() <= 4) return "****";
        return digits.substring(0, 2) + "*".repeat(Math.max(2, digits.length() - 4)) + digits.substring(digits.length() - 2);
    }
}
