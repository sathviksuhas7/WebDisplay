package com.epdcl.webdisplay.service.impl;

import com.epdcl.webdisplay.entity.ProfileOtpChallenge;
import com.epdcl.webdisplay.repo.ProfileOtpChallengeRepository;
import com.epdcl.webdisplay.service.impl.ProfileOtpService.OtpEntry;
import com.epdcl.webdisplay.testsupport.Fakes;

import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * E-mail change needs 3 codes (current e-mail, new e-mail, phone). A wrong code
 * must not use up the correct ones, so the corrected retry works.
 */
class ProfileOtpVerifyAllTest {

    private final Fakes.Table<ProfileOtpChallenge> table = new Fakes.Table<>();
    private final List<String> issuedCodes = new ArrayList<>();
    private final ProfileOtpService service;

    ProfileOtpVerifyAllTest() {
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
        PasswordEncoder recordingEncoder = new PasswordEncoder() {
            public String encode(CharSequence raw) {
                issuedCodes.add(raw.toString());
                return "h:" + raw;
            }

            public boolean matches(CharSequence raw, String encoded) {
                return encoded.equals("h:" + raw);
            }
        };
        service = new ProfileOtpService(Fakes.repository(ProfileOtpChallengeRepository.class, table), recordingEncoder, (d, o, pu) -> { });
    }

    private static String wrong(String code) {
        return code.equals("000000") ? "111111" : "000000";
    }

    @Test
    void wrongOrShortCodeDoesNotUseUpTheCorrectOnes() {
        String oldId = service.generateOtp(1L, "EMAIL_OLD", "EMAIL", "old@example.com");
        String newId = service.generateOtp(1L, "EMAIL_NEW", "EMAIL", "new@example.com");
        String phoneId = service.generateOtp(1L, "EMAIL_PHONE", "SMS", "9876543210");
        String oldCode = issuedCodes.get(0), newCode = issuedCodes.get(1), phoneCode = issuedCodes.get(2);

        // 1st try: one code has a digit missing.
        IllegalArgumentException shortCode = assertThrows(IllegalArgumentException.class, () -> service.verifyAll(1L, List.of(
                new OtpEntry("current e-mail", oldId, oldCode),
                new OtpEntry("new e-mail", newId, newCode.substring(0, 5)),
                new OtpEntry("registered phone", phoneId, phoneCode))));
        assertEquals("Enter the 6-digit OTP sent to your new e-mail.", shortCode.getMessage());

        // 2nd try: that code is wrong.
        IllegalArgumentException wrongCode = assertThrows(IllegalArgumentException.class, () -> service.verifyAll(1L, List.of(
                new OtpEntry("current e-mail", oldId, oldCode),
                new OtpEntry("new e-mail", newId, wrong(newCode)),
                new OtpEntry("registered phone", phoneId, phoneCode))));
        assertEquals("Incorrect OTP for your new e-mail (4 attempts left). Your correct OTPs are still valid.",
                wrongCode.getMessage());
        table.all().forEach(c -> assertNull(c.getVerifiedAt(), "nothing used up while a code is wrong"));

        // 3rd try: all correct -> works (this is what failed before with "already been used").
        service.verifyAll(1L, List.of(
                new OtpEntry("current e-mail", oldId, oldCode),
                new OtpEntry("new e-mail", newId, newCode),
                new OtpEntry("registered phone", phoneId, phoneCode)));
        table.all().forEach(c -> assertNotNull(c.getVerifiedAt()));

        // And the codes cannot be used a second time.
        IllegalStateException again = assertThrows(IllegalStateException.class, () -> service.verifyAll(1L, List.of(
                new OtpEntry("current e-mail", oldId, oldCode))));
        assertTrue(again.getMessage().contains("already been used"));
    }

    @Test
    void severalWrongCodesAreAllReportedAndCounted() {
        String a = service.generateOtp(1L, "PHONE_OLD", "SMS", "9876543210");
        String b = service.generateOtp(1L, "PHONE_NEW", "SMS", "9123456780");
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> service.verifyAll(1L, List.of(
                new OtpEntry("current phone number", a, wrong(issuedCodes.get(0))),
                new OtpEntry("new phone number", b, wrong(issuedCodes.get(1))))));
        assertEquals("Incorrect OTP for your current phone number (4 attempts left), new phone number (4 attempts left)."
                + " Your correct OTPs are still valid.", e.getMessage());
    }

    @Test
    void fifthWrongAttemptDestroysThatCode() {
        String a = service.generateOtp(1L, "EMAIL_OLD", "EMAIL", "old@example.com");
        String code = issuedCodes.get(0);
        for (int i = 0; i < 4; i++) {
            assertThrows(IllegalArgumentException.class,
                    () -> service.verifyAll(1L, List.of(new OtpEntry("current e-mail", a, wrong(code)))));
        }
        IllegalStateException last = assertThrows(IllegalStateException.class,
                () -> service.verifyAll(1L, List.of(new OtpEntry("current e-mail", a, wrong(code)))));
        assertTrue(last.getMessage().endsWith("Please resend the OTPs."));
        assertThrows(IllegalStateException.class,
                () -> service.verifyAll(1L, List.of(new OtpEntry("current e-mail", a, code))), "gone, even the right code");
    }
}
