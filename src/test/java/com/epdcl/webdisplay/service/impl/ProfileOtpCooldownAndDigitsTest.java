package com.epdcl.webdisplay.service.impl;

import com.epdcl.webdisplay.entity.ProfileOtpChallenge;
import com.epdcl.webdisplay.exception.OtpCooldownException;
import com.epdcl.webdisplay.repo.ProfileOtpChallengeRepository;
import com.epdcl.webdisplay.service.impl.ProfileOtpService.OtpEntry;
import com.epdcl.webdisplay.testsupport.Fakes;

import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Issues 3, 4 and 5: resend wait (429, nothing sent), time-zone independence, digits only. */
class ProfileOtpCooldownAndDigitsTest {

    /** A clock the test can move forward. */
    static final class MovingClock extends Clock {
        Instant now = Instant.parse("2026-11-27T11:30:00Z");
        final ZoneId zone;
        MovingClock(ZoneId zone) { this.zone = zone; }
        public ZoneId getZone() { return zone; }
        public Clock withZone(ZoneId z) { return this; }
        public Instant instant() { return now; }
        void advance(Duration d) { now = now.plus(d); }
    }

    private final Fakes.Table<ProfileOtpChallenge> table = new Fakes.Table<>();
    private final List<String> issuedCodes = new ArrayList<>();
    private final MovingClock clock = new MovingClock(ZoneId.of("Asia/Kolkata"));
    private final ProfileOtpService service;

    ProfileOtpCooldownAndDigitsTest() {
        table.on("findByChallengeId", a -> table.all().stream()
                        .filter(c -> c.getChallengeId().equals(a[0])).findFirst())
                .on("findFirstByUserIdAndPurposeAndChannelOrderByIdDesc", a -> table.all().stream()
                        .filter(c -> c.getUserId().equals(a[0]) && c.getPurpose().equals(a[1]) && c.getChannel().equals(a[2]))
                        .reduce((x, y) -> y))
                .on("deleteByUserIdAndPurposeAndChannel", a -> {
                    table.rows.values().removeIf(c -> c.getUserId().equals(a[0])
                            && Objects.equals(c.getPurpose(), a[1]) && Objects.equals(c.getChannel(), a[2]));
                    return null;
                });
        PasswordEncoder encoder = new PasswordEncoder() {
            public String encode(CharSequence raw) { issuedCodes.add(raw.toString()); return "h:" + raw; }
            public boolean matches(CharSequence raw, String encoded) { return encoded.equals("h:" + raw); }
        };
        service = new ProfileOtpService(Fakes.repository(ProfileOtpChallengeRepository.class, table), encoder, (d, o, pu) -> { }, clock);
    }

    // ---------- 3: resend wait ----------

    @Test
    void resendWithinTheWaitIsRefusedAndNothingNewIsCreated() {
        String first = service.generateOtp(1L, "PHONE_NEW", "SMS", "9876543210");
        clock.advance(Duration.ofSeconds(20));

        OtpCooldownException wait = assertThrows(OtpCooldownException.class,
                () -> service.generateOtp(1L, "PHONE_NEW", "SMS", "9876543210"));
        assertEquals(40, wait.getRetryAfterSeconds());
        assertTrue(wait.getMessage().startsWith("Please wait before requesting another OTP."));
        assertEquals(1, issuedCodes.size(), "no new code generated or sent");
        assertEquals(1, table.all().size());
        assertEquals(first, table.all().get(0).getChallengeId(), "the code already sent stays valid");
        assertDoesNotThrow(() -> service.verifyOtp(1L, first, issuedCodes.get(0)), "and still works");
    }

    @Test
    void retryAfterIsRoundedUpAndTheWaitEndsAfterSixtySeconds() {
        service.generateOtp(1L, "PHONE_NEW", "SMS", "9876543210");
        clock.advance(Duration.ofMillis(59_001));
        assertEquals(1, assertThrows(OtpCooldownException.class,
                () -> service.generateOtp(1L, "PHONE_NEW", "SMS", "9876543210")).getRetryAfterSeconds());
        clock.advance(Duration.ofSeconds(1));
        String second = service.generateOtp(1L, "PHONE_NEW", "SMS", "9876543210");
        assertEquals(1, table.all().size(), "old code replaced");
        assertEquals(second, table.all().get(0).getChallengeId());
        assertEquals(2, issuedCodes.size());
    }

    @Test
    void otherPurposesAndOtherUsersAreNotBlocked() {
        service.generateOtp(1L, "PHONE_NEW", "SMS", "9876543210");
        assertDoesNotThrow(() -> service.generateOtp(1L, "EMAIL_NEW", "EMAIL", "a@b.in"));
        assertDoesNotThrow(() -> service.generateOtp(2L, "PHONE_NEW", "SMS", "9876543210"));
    }

    // ---------- 4: time zones ----------

    /** created_at as MySQL would have written it with its own clock in another zone. */
    private void setDatabaseCreatedAt(ZoneId databaseZone) {
        ProfileOtpChallenge c = table.all().get(0);
        c.setCreatedAt(LocalDateTime.ofInstant(clock.instant(), databaseZone));
    }

    @Test
    void waitIsEnforcedWhenTheDatabaseClockIsBehind() {
        // Java in India (UTC+5:30), MySQL in UTC: old code computed the wait end
        // 5.5 hours in the past and let every resend through.
        service.generateOtp(1L, "PHONE_NEW", "SMS", "9876543210");
        setDatabaseCreatedAt(ZoneOffset.UTC);
        clock.advance(Duration.ofSeconds(10));
        assertEquals(50, assertThrows(OtpCooldownException.class,
                () -> service.generateOtp(1L, "PHONE_NEW", "SMS", "9876543210")).getRetryAfterSeconds());
    }

    @Test
    void waitEndsOnTimeWhenTheDatabaseClockIsAhead() {
        // MySQL ahead of Java: old code would have blocked resends for hours.
        service.generateOtp(1L, "PHONE_NEW", "SMS", "9876543210");
        setDatabaseCreatedAt(ZoneId.of("Pacific/Kiritimati")); // UTC+14
        clock.advance(Duration.ofSeconds(61));
        assertDoesNotThrow(() -> service.generateOtp(1L, "PHONE_NEW", "SMS", "9876543210"));
    }

    @Test
    void sameResultWhateverZoneJavaRunsIn() {
        for (String zone : new String[]{"UTC", "Asia/Kolkata", "America/New_York", "Pacific/Kiritimati"}) {
            MovingClock c = new MovingClock(ZoneId.of(zone));
            Fakes.Table<ProfileOtpChallenge> t = new Fakes.Table<>();
            t.on("findFirstByUserIdAndPurposeAndChannelOrderByIdDesc", a -> t.all().stream().reduce((x, y) -> y))
             .on("deleteByUserIdAndPurposeAndChannel", a -> { t.rows.clear(); return null; });
            ProfileOtpService s = new ProfileOtpService(Fakes.repository(ProfileOtpChallengeRepository.class, t),
                    new PasswordEncoder() {
                        public String encode(CharSequence r) { return "h:" + r; }
                        public boolean matches(CharSequence r, String e) { return e.equals("h:" + r); }
                    }, (d, o, pu) -> { }, c);
            s.generateOtp(1L, "PHONE_NEW", "SMS", "9876543210");
            c.advance(Duration.ofSeconds(30));
            assertEquals(30, assertThrows(OtpCooldownException.class,
                    () -> s.generateOtp(1L, "PHONE_NEW", "SMS", "9876543210")).getRetryAfterSeconds(), zone);
            c.advance(Duration.ofSeconds(30));
            assertDoesNotThrow(() -> s.generateOtp(1L, "PHONE_NEW", "SMS", "9876543210"), zone);
        }
    }

    @Test
    void newRowsGetCreatedAtFromTheApplicationClock() {
        service.generateOtp(1L, "PHONE_NEW", "SMS", "9876543210");
        ProfileOtpChallenge c = table.all().get(0);
        assertNotNull(c.getCreatedAt());
        assertEquals(c.getCreatedAt().plusMinutes(5), c.getExpiresAt());
    }

    @Test
    void expiryStillWorks() {
        String id = service.generateOtp(1L, "PHONE_NEW", "SMS", "9876543210");
        clock.advance(Duration.ofMinutes(5).plusSeconds(1));
        assertEquals("OTP expired. Please request a new OTP",
                assertThrows(IllegalStateException.class, () -> service.verifyOtp(1L, id, issuedCodes.get(0))).getMessage());
    }

    // ---------- 5: digits only ----------

    @Test
    void nonDigitCodesAreRefusedWithoutUsingAnAttempt() {
        String id = service.generateOtp(1L, "PHONE_NEW", "SMS", "9876543210");
        for (String bad : new String[]{"12a456", "abcdef", "12345!", "123 456", "１２３４５６", "١٢٣٤٥٦", "12345", "1234567", "-12345"}) {
            assertEquals("Enter the 6-digit OTP sent to your new phone number.",
                    assertThrows(IllegalArgumentException.class, () -> service.verifyAll(1L,
                            List.of(new OtpEntry("new phone number", id, bad)))).getMessage(), bad);
            assertThrows(IllegalArgumentException.class, () -> service.verifyOtp(1L, id, bad), bad);
        }
        assertEquals(0, table.all().get(0).getAttempts(), "format errors are not counted as wrong guesses");
        assertDoesNotThrow(() -> service.verifyAll(1L, List.of(new OtpEntry("new phone number", id, issuedCodes.get(0)))));
    }

    @Test
    void leadingZerosAreKept() {
        ProfileOtpChallenge c = new ProfileOtpChallenge();
        c.setChallengeId("zero-code");
        c.setUserId(1L);
        c.setPurpose("PHONE_NEW");
        c.setChannel("SMS");
        c.setDestination("9876543210");
        c.setOtpHash("h:001234");
        c.setExpiresAt(LocalDateTime.now(clock).plusMinutes(5));
        table.save(c);
        assertThrows(IllegalArgumentException.class, () -> service.verifyOtp(1L, "zero-code", "1234"));
        assertDoesNotThrow(() -> service.verifyOtp(1L, "zero-code", "001234"));
    }

    @Test
    void generatedCodesAreAlwaysSixDigits() {
        for (int i = 0; i < 200; i++) {
            service.generateOtp((long) i + 10, "PHONE_NEW", "SMS", "9876543210");
        }
        issuedCodes.forEach(code -> assertTrue(code.matches("\\d{6}"), code));
        assertNotEquals(1, issuedCodes.stream().distinct().count());
    }
}
