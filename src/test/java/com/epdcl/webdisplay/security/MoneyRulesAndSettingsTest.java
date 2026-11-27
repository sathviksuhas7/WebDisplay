package com.epdcl.webdisplay.security;

import com.epdcl.webdisplay.entity.AppSetting;
import com.epdcl.webdisplay.exception.AccountException;
import com.epdcl.webdisplay.repo.AppSettingRepository;
import com.epdcl.webdisplay.service.security.SecuritySettingsService;
import com.epdcl.webdisplay.service.security.transfer.TransferOtpService;
import com.epdcl.webdisplay.service.security.transfer.TransferRules;
import com.epdcl.webdisplay.service.security.transfer.TransferRules.Assessment;
import com.epdcl.webdisplay.service.security.transfer.TransferRules.Signals;
import com.epdcl.webdisplay.testsupport.Fakes;
import com.epdcl.webdisplay.util.Money;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MoneyRulesAndSettingsTest {

    // ------------------------------------------------------------------ Money

    @Test
    void doubleCannotAddPaiseButBigDecimalCan() {
        assertNotEquals(0.3, 0.1 + 0.2, "why the old double balance drifted");
        assertEquals(new BigDecimal("0.30"), Money.parsePositive("0.1", "Amount").add(Money.parsePositive(0.2, "Amount")));
    }

    @Test
    void amountsFromBrowsersAreParsedStrictly() {
        assertEquals("1500.00", Money.parsePositive("1500", "Amount").toPlainString());
        assertEquals("1500.50", Money.parsePositive(1500.5, "Amount").toPlainString(), "JSON number");
        assertEquals("1500.50", Money.parsePositive("1500.500", "Amount").toPlainString(), "trailing zero is fine");
        for (Object bad : new Object[]{null, "", "  ", "abc", "1e400", "NaN", "Infinity", "-5", "0", "0.00",
                "10.555", "100000000000.01"}) {
            assertThrows(AccountException.class, () -> Money.parsePositive(bad, "Amount"), "should refuse " + bad);
        }
    }

    // ------------------------------------------------------------------ risk rules

    private static Signals signals(String amount, String balance, boolean newRecipient, int recent, long ageDays,
                                   boolean securityChange) {
        return new Signals(new BigDecimal(amount), new BigDecimal(balance), newRecipient, recent, ageDays,
                securityChange, new BigDecimal("10000.00"), new BigDecimal("50000.00"));
    }

    private static List<String> codes(Assessment a) {
        return a.reasons().stream().map(TransferRules.Reason::code).toList();
    }

    @Test
    void everyRiskRuleFiresOnlyWhenItShould() {
        Assessment normal = TransferRules.assess(signals("2500", "60000", false, 0, 400, false));
        assertEquals(0, normal.score());
        assertFalse(normal.flagged());

        assertEquals(List.of("LARGE_AMOUNT"), codes(TransferRules.assess(signals("50000", "900000", false, 0, 400, false))));
        assertTrue(TransferRules.assess(signals("50000", "900000", false, 0, 400, false)).flagged(), "large alone flags");

        assertEquals(List.of("NEW_RECIPIENT_HIGH_VALUE"), codes(TransferRules.assess(signals("10000", "900000", true, 0, 400, false))));
        assertEquals(List.of(), codes(TransferRules.assess(signals("9999.99", "900000", true, 0, 400, false))));

        Assessment rapid = TransferRules.assess(signals("100", "900000", false, 2, 400, false));
        assertEquals(List.of("RAPID_TRANSFERS"), codes(rapid));
        assertTrue(rapid.flagged(), "the 3rd transfer within 10 minutes is flagged on its own, even if small");
        assertEquals(List.of(), codes(TransferRules.assess(signals("100", "900000", false, 1, 400, false))),
                "two transfers are normal");

        assertEquals(List.of("EMPTIES_ACCOUNT"), codes(TransferRules.assess(signals("9000", "10000", false, 0, 400, false))));
        assertEquals(List.of(), codes(TransferRules.assess(signals("900", "1000", false, 0, 400, false))),
                "small accounts emptied by small amounts are normal");

        assertEquals(List.of("NEW_ACCOUNT"), codes(TransferRules.assess(signals("10000", "900000", false, 0, 3, false))));
        assertEquals(List.of("AFTER_SECURITY_CHANGE"), codes(TransferRules.assess(signals("5000", "900000", false, 0, 400, true))));
    }

    @Test
    void combinationsReachTheFlagScore() {
        Assessment a = TransferRules.assess(signals("12000", "12500", true, 0, 400, false));
        assertEquals(45, a.score());
        assertFalse(a.flagged(), "new recipient + empties account alone: 45 < 50");
        Assessment b = TransferRules.assess(signals("12000", "12500", true, 0, 400, true));
        assertTrue(b.flagged(), "adding a recent phone/e-mail change crosses 50");
        assertTrue(b.reasonsText().contains("AFTER_SECURITY_CHANGE (+30)"));
    }

    @Test
    void otpReasonsAreWrittenForCustomers() {
        assertEquals(List.of(), TransferRules.otpReasons(false, new BigDecimal("9999.99"), new BigDecimal("10000.00")));
        assertEquals(List.of("This is your first transfer to this account.",
                        "Transfers of ₹10,000.00 or more need a one-time code."),
                TransferRules.otpReasons(true, new BigDecimal("10000.00"), new BigDecimal("10000.00")));
    }

    @Test
    void codesAreBoundToOneExactTransferAndDestinationsAreMasked() {
        String a = TransferOtpService.binding(1L, "dc123", new BigDecimal("500"));
        assertEquals(a, TransferOtpService.binding(1L, " DC123 ", new BigDecimal("500.00")));
        assertNotEquals(a, TransferOtpService.binding(1L, "DC123", new BigDecimal("500.01")));
        assertNotEquals(a, TransferOtpService.binding(2L, "DC123", new BigDecimal("500.00")));
        assertNotEquals(a, TransferOtpService.binding(1L, "DC124", new BigDecimal("500.00")));
        assertEquals("98******10", TransferOtpService.mask("9876543210"));
        assertEquals("ra***@example.com", TransferOtpService.mask("ravi@example.com"));
    }

    // ------------------------------------------------------------------ admin settings

    @Test
    void settingsHaveSafeDefaultsAndAreValidated() {
        Fakes.Table<AppSetting> rows = new Fakes.Table<>();
        SecuritySettingsService s = new SecuritySettingsService(Fakes.repository(AppSettingRepository.class, rows));
        assertEquals(SecuritySettingsService.Settings.defaults(), s.get());

        List<String> changes = s.update(Map.of("dailyLimit", "300000", "otpThreshold", "5000.5"));
        assertEquals(2, changes.size(), changes.toString());
        assertEquals(new BigDecimal("5000.50"), s.get().otpThreshold());
        assertEquals(List.of(), s.update(Map.of("dailyLimit", "300000.00")), "unchanged value is not a change");

        assertThrows(IllegalArgumentException.class, () -> s.update(Map.of("perTransferLimit", "400000")),
                "per-transfer above daily");
        assertThrows(IllegalArgumentException.class, () -> s.update(Map.of("otpThreshold", "-1")));
        assertThrows(IllegalArgumentException.class, () -> s.update(Map.of("otpThreshold", "abc")));
        assertThrows(IllegalArgumentException.class, () -> s.update(Map.of("otpThreshold", "1.005")));
        assertThrows(IllegalArgumentException.class, () -> s.update(Map.of("loginMaxAttempts", "2")));
        assertThrows(IllegalArgumentException.class, () -> s.update(Map.of("loginLockMinutes", "1441")));
        assertThrows(IllegalArgumentException.class, () -> s.update(Map.of("loginMaxAttempts", "4.5")));

        AppSetting broken = new AppSetting();
        broken.setSettingKey(SecuritySettingsService.DAILY_LIMIT);
        broken.setSettingValue("not-a-number");
        rows.save(broken);
        assertEquals(new BigDecimal("200000.00"), s.get().dailyLimit(), "a damaged row falls back to the default");
    }
}
