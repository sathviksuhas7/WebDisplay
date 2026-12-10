package com.epdcl.webdisplay.service.impl;

import java.util.List;
import java.util.ArrayList;
import com.epdcl.webdisplay.entity.ProfileOtpChallenge;
import com.epdcl.webdisplay.exception.OtpCooldownException;
import com.epdcl.webdisplay.repo.ProfileOtpChallengeRepository;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.UUID;

@Service
public class ProfileOtpService {

    private static final Logger log =
            LoggerFactory.getLogger(ProfileOtpService.class);

    private static final SecureRandom RANDOM = new SecureRandom();

    private static final int OTP_EXPIRY_MINUTES = 5;
    private static final int RESEND_COOLDOWN_SECONDS = 60;
    private static final int MAX_ATTEMPTS = 5;

    private final ProfileOtpChallengeRepository repository;
    private final PasswordEncoder passwordEncoder;
    /** Sends the code: the console in development, an SMS/e-mail provider in production. */
    private final OtpDeliveryService delivery;

    /**
     * Every time used by this service (expiry, resend wait, created/verified
     * stamps) comes from this one clock. The database clock (CURRENT_TIMESTAMP)
     * is never mixed in, so the result is the same whatever time zone MySQL and
     * Java each run in.
     */
    private final Clock clock;

    @Autowired
    public ProfileOtpService(
            ProfileOtpChallengeRepository repository,
            PasswordEncoder passwordEncoder,
            OtpDeliveryService delivery) {
        this(repository, passwordEncoder, delivery, Clock.systemDefaultZone());
    }

    /** For tests: a fixed or moving clock. */
    public ProfileOtpService(
            ProfileOtpChallengeRepository repository,
            PasswordEncoder passwordEncoder,
            OtpDeliveryService delivery,
            Clock clock) {

        this.repository = repository;
        this.passwordEncoder = passwordEncoder;
        this.delivery = delivery;
        this.clock = clock;
    }

    /** Maps this service's purpose names to the delivery purposes. */
    private static OtpPurpose deliveryPurpose(String purpose) {
        return "EMAIL_PHONE".equals(purpose) ? OtpPurpose.PHONE_FOR_EMAIL : OtpPurpose.valueOf(purpose);
    }

    private LocalDateTime now() {
        return LocalDateTime.now(clock);
    }

    private Instant instant(LocalDateTime value) {
        return value.atZone(clock.getZone()).toInstant();
    }

    /**
     * When a challenge was issued, worked out from its expiry time. expires_at is
     * always written by this service (issue time + OTP_EXPIRY_MINUTES) with the
     * application clock, also for rows created before this change, whereas the
     * old created_at column was filled by MySQL's own clock and time zone.
     */
    private Instant issuedAt(ProfileOtpChallenge challenge) {
        return instant(challenge.getExpiresAt()).minus(Duration.ofMinutes(OTP_EXPIRY_MINUTES));
    }

    /** Seconds still to wait before another code may be sent, or 0 if none. */
    long secondsUntilResendAllowed(ProfileOtpChallenge previous) {
        if (previous == null || previous.getExpiresAt() == null) {
            return 0;
        }
        Instant allowedFrom = issuedAt(previous).plusSeconds(RESEND_COOLDOWN_SECONDS);
        Duration left = Duration.between(clock.instant(), allowedFrom);
        if (left.isNegative() || left.isZero()) {
            return 0;
        }
        // Round up so "Retry-After: N" is never too short.
        return (left.toMillis() + 999) / 1000;
    }

    /**
     * Creates an OTP challenge and returns its challenge ID.
     * OTP itself is never returned to the frontend.
     */
    @Transactional
    public String generateOtp(
            Long userId,
            String purpose,
            String channel,
            String destination) {

        if (userId == null || purpose == null || purpose.isBlank()
                || channel == null || destination == null
                || destination.isBlank()) {
            throw new IllegalArgumentException(
                    "Invalid OTP request");
        }

        String normalizedChannel = channel.trim().toUpperCase();
        // Unknown purposes are refused before anything is stored.
        OtpPurpose otpPurpose = deliveryPurpose(purpose.trim().toUpperCase());

        if (!normalizedChannel.equals("SMS")
                && !normalizedChannel.equals("EMAIL")) {
            throw new IllegalArgumentException(
                    "Unsupported OTP channel");
        }

        // Resend wait: checked BEFORE anything is deleted or created, so a
        // refused request leaves the current code valid and sends nothing.
        repository
                .findFirstByUserIdAndPurposeAndChannelOrderByIdDesc(
                        userId, purpose, normalizedChannel)
                .ifPresent(previous -> {
                    long wait = secondsUntilResendAllowed(previous);
                    if (wait > 0) {
                        throw new OtpCooldownException(wait);
                    }
                });

        // Invalidate the previous challenge for this purpose and channel.
        repository.deleteByUserIdAndPurposeAndChannel(
                userId, purpose, normalizedChannel);

        String otp = String.format("%06d", RANDOM.nextInt(1_000_000));

        ProfileOtpChallenge challenge = new ProfileOtpChallenge();
        challenge.setChallengeId(UUID.randomUUID().toString());
        challenge.setUserId(userId);
        challenge.setPurpose(purpose.trim().toUpperCase());
        challenge.setChannel(normalizedChannel);
        challenge.setDestination(destination.trim());
        challenge.setOtpHash(passwordEncoder.encode(otp));
        LocalDateTime issued = now();
        challenge.setCreatedAt(issued);
        challenge.setExpiresAt(issued.plusMinutes(OTP_EXPIRY_MINUTES));
        challenge.setAttempts(0);

        repository.save(challenge);

        // The code itself is never written to the logs.
        log.info(
                "OTP challenge generated | userId={} | purpose={} | channel={}",
                userId, purpose, normalizedChannel);
        delivery.deliverOtp(destination.trim(), otp, otpPurpose);

        return challenge.getChallengeId();
    }

    /**
     * Verifies an OTP. Returns true only when the code is correct.
     */
    @Transactional(noRollbackFor = {IllegalArgumentException.class, IllegalStateException.class})
    public boolean verifyOtp(
            Long userId,
            String challengeId,
            String submittedOtp) {

        if (userId == null || challengeId == null
                || challengeId.isBlank()
                || submittedOtp == null
                || !submittedOtp.matches("\\d{6}")) {
            throw new IllegalArgumentException(
                    "Enter a valid 6-digit OTP");
        }

        ProfileOtpChallenge challenge =
                repository.findByChallengeId(challengeId.trim())
                        .orElseThrow(() ->
                                new IllegalArgumentException(
                                        "OTP challenge not found or expired"));

        if (!challenge.getUserId().equals(userId)) {
            throw new IllegalArgumentException(
                    "Invalid OTP challenge");
        }

        if (challenge.getVerifiedAt() != null) {
            throw new IllegalStateException(
                    "This OTP has already been used");
        }

        if (now().isAfter(challenge.getExpiresAt())) {
            repository.delete(challenge);
            throw new IllegalStateException(
                    "OTP expired. Please request a new OTP");
        }

        if (challenge.getAttempts() >= MAX_ATTEMPTS) {
            repository.delete(challenge);
            throw new IllegalStateException(
                    "Maximum OTP attempts exceeded. Request a new OTP");
        }

        if (!passwordEncoder.matches(
                submittedOtp, challenge.getOtpHash())) {

            challenge.setAttempts(challenge.getAttempts() + 1);
            repository.save(challenge);

            if (challenge.getAttempts() >= MAX_ATTEMPTS) {
                repository.delete(challenge);
                throw new IllegalStateException(
                        "Maximum OTP attempts exceeded. Request a new OTP");
            }

            throw new IllegalArgumentException(
                    "Incorrect OTP. Attempts remaining: "
                            + (MAX_ATTEMPTS - challenge.getAttempts()));
        }

        challenge.setVerifiedAt(now());
        repository.save(challenge);

        return true;
    }

    /** One code typed by the customer, with a label used in messages ("new e-mail"). */
    public record OtpEntry(String label, String challengeId, String submittedOtp) { }

    /**
     * Verifies SEVERAL codes for one change (e.g. old e-mail + new e-mail + phone)
     * as a unit: the codes are only marked used when ALL of them are correct.
     *
     * Verifying them one by one would use up the correct ones even when another
     * is wrong, and the customer's corrected retry would then fail with
     * "already used". Wrong codes still count as attempts.
     */
    @Transactional(noRollbackFor = {IllegalArgumentException.class, IllegalStateException.class})
    public void verifyAll(Long userId, List<OtpEntry> entries) {
        if (userId == null || entries == null || entries.isEmpty()) {
            throw new IllegalArgumentException("Invalid OTP request");
        }

        // 1) Every code must be present, 6 digits, and belong to a live challenge.
        List<ProfileOtpChallenge> challenges = new ArrayList<>();
        for (OtpEntry e : entries) {
            if (e.challengeId() == null || e.challengeId().isBlank()
                    || e.submittedOtp() == null || !e.submittedOtp().trim().matches("\\d{6}")) {
                throw new IllegalArgumentException("Enter the 6-digit OTP sent to your " + e.label() + ".");
            }
            ProfileOtpChallenge c = repository.findByChallengeId(e.challengeId().trim())
                    .orElseThrow(() -> new IllegalStateException("The OTP for your " + e.label()
                            + " has expired or was replaced. Please resend the OTPs."));
            if (!c.getUserId().equals(userId)) {
                throw new IllegalArgumentException("Invalid OTP challenge");
            }
            if (c.getVerifiedAt() != null) {
                throw new IllegalStateException("The OTP for your " + e.label()
                        + " has already been used. Please resend the OTPs.");
            }
            if (now().isAfter(c.getExpiresAt())) {
                repository.delete(c);
                throw new IllegalStateException("The OTP for your " + e.label()
                        + " has expired. Please resend the OTPs.");
            }
            if (c.getAttempts() >= MAX_ATTEMPTS) {
                repository.delete(c);
                throw new IllegalStateException("Too many wrong attempts for your " + e.label()
                        + ". Please resend the OTPs.");
            }
            challenges.add(c);
        }

        // 2) Check all codes; count a wrong attempt on each wrong one.
        List<String> wrong = new ArrayList<>();
        boolean exhausted = false;
        for (int i = 0; i < entries.size(); i++) {
            OtpEntry e = entries.get(i);
            ProfileOtpChallenge c = challenges.get(i);
            if (passwordEncoder.matches(e.submittedOtp().trim(), c.getOtpHash())) {
                continue;
            }
            c.setAttempts(c.getAttempts() + 1);
            int left = MAX_ATTEMPTS - c.getAttempts();
            if (left <= 0) {
                repository.delete(c);
                exhausted = true;
                wrong.add(e.label() + " (no attempts left)");
            } else {
                repository.save(c);
                wrong.add(e.label() + " (" + left + (left == 1 ? " attempt" : " attempts") + " left)");
            }
        }
        if (!wrong.isEmpty()) {
            String text = "Incorrect OTP for your " + String.join(", ", wrong) + ".";
            if (exhausted) {
                throw new IllegalStateException(text + " Please resend the OTPs.");
            }
            throw new IllegalArgumentException(text + " Your correct OTPs are still valid.");
        }

        // 3) All correct: only now are they used up.
        LocalDateTime now = now();
        for (ProfileOtpChallenge c : challenges) {
            c.setVerifiedAt(now);
            repository.save(c);
        }
    }
}
