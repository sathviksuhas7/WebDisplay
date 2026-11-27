package com.epdcl.webdisplay.security;

import com.epdcl.webdisplay.entity.TransferOtpChallenge;
import com.epdcl.webdisplay.entity.TransferReview;
import com.epdcl.webdisplay.exception.AccountException;
import com.epdcl.webdisplay.exception.TransferException;
import com.epdcl.webdisplay.service.impl.AccountService.TransferResult;
import com.epdcl.webdisplay.service.security.transfer.TransferOtpRequiredException;
import com.epdcl.webdisplay.service.security.transfer.TransferOtpService;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Transfer rules with the default limits:
 * per transfer 1,00,000; per day 2,00,000; OTP from 10,000 or for a new recipient;
 * staff review from 50,000.
 */
class TransferProtectionTest {

    private final TransferWorld w = new TransferWorld();

    private static BigDecimal bd(String s) {
        return new BigDecimal(s);
    }

    private void assertBalances(String ravi, String sita) {
        assertEquals(0, w.raviAcc.getBalance().compareTo(bd(ravi)), "Ravi balance " + w.raviAcc.getBalance());
        assertEquals(0, w.sitaAcc.getBalance().compareTo(bd(sita)), "Sita balance " + w.sitaAcc.getBalance());
    }

    /** Runs the full two-step flow like the browser does: get the code, then confirm. */
    private TransferResult transferWithOtp(String amount, String key) {
        TransferOtpRequiredException needed = assertThrows(TransferOtpRequiredException.class,
                () -> w.service.transfer(w.cmd(amount, key, null)));
        assertFalse(needed.getReasons().isEmpty());
        String binding = TransferOtpService.binding(w.raviAcc.getId(), w.sitaAcc.getAccountNumber(), bd(amount));
        TransferOtpService.Issued issued = w.otpService.issue(w.raviUser.getId(), binding, w.ravi.getPhone());
        String code = w.deliveredCodes.get(w.deliveredCodes.size() - 1);
        w.otpService.verify(w.raviUser.getId(), issued.challengeId(), code, binding);
        return w.service.transfer(w.cmd(amount, key, issued.challengeId()));
    }

    @Test
    void knownRecipientSmallAmountNeedsNoCodeAndMovesExactMoney() {
        w.paidBefore(w.raviAcc, w.sitaAcc);
        TransferResult r = w.service.transfer(w.cmd("0.10", "k-000001", null));
        w.service.transfer(w.cmd("0.20", "k-000002", null));
        assertNotNull(r.referenceNumber());
        assertFalse(r.otpVerified());
        assertBalances("49999.70", "1000.30");
        assertEquals("49999.70", w.raviAcc.getBalance().toPlainString(), "exactly 2 decimals, no drift");
        assertEquals(4, w.ledger.rows.size(), "debit + credit for each transfer");
        assertTrue(w.reviews.rows.isEmpty());
    }

    @Test
    void firstTransferToANewRecipientNeedsACodeAndMovesNoMoneyUntilConfirmed() {
        TransferOtpRequiredException e = assertThrows(TransferOtpRequiredException.class,
                () -> w.service.transfer(w.cmd("500.00", "k-000003", null)));
        assertTrue(e.getReasons().contains("This is your first transfer to this account."));
        assertBalances("50000.00", "1000.00");
        assertTrue(w.ledger.rows.isEmpty());

        TransferResult r = transferWithOtp("500.00", "k-000003");
        assertTrue(r.otpVerified());
        assertBalances("49500.00", "1500.00");
        assertEquals("9876543210", w.deliveredTo.get(0), "code sent to the customer's phone");

        // Second transfer to the same person: no code any more.
        w.service.transfer(w.cmd("100.00", "k-000004", null));
        assertBalances("49400.00", "1600.00");
    }

    @Test
    void largeAmountNeedsACodeEvenForAKnownRecipient() {
        w.paidBefore(w.raviAcc, w.sitaAcc);
        TransferOtpRequiredException e = assertThrows(TransferOtpRequiredException.class,
                () -> w.service.transfer(w.cmd("10000.00", "k-000005", null)));
        assertEquals(1, e.getReasons().size());
        assertTrue(e.getReasons().get(0).startsWith("Transfers of"));
    }

    @Test
    void aCodeCannotBeUsedForADifferentAmountOrTwice() {
        String binding = TransferOtpService.binding(w.raviAcc.getId(), w.sitaAcc.getAccountNumber(), bd("500.00"));
        TransferOtpService.Issued issued = w.otpService.issue(w.raviUser.getId(), binding, w.ravi.getPhone());
        String code = w.deliveredCodes.get(0);

        String other = TransferOtpService.binding(w.raviAcc.getId(), w.sitaAcc.getAccountNumber(), bd("5000.00"));
        TransferException wrongTransfer = assertThrows(TransferException.class,
                () -> w.otpService.verify(w.raviUser.getId(), issued.challengeId(), code, other));
        assertEquals("OTP_DIFFERENT_TRANSFER", wrongTransfer.getCode());

        w.otpService.verify(w.raviUser.getId(), issued.challengeId(), code, binding);
        TransferException swapped = assertThrows(TransferException.class,
                () -> w.service.transfer(w.cmd("5000.00", "k-000006", issued.challengeId())));
        assertEquals("OTP_NOT_VERIFIED", swapped.getCode(), "verified code cannot authorise another amount");
        assertBalances("50000.00", "1000.00");

        w.service.transfer(w.cmd("500.00", "k-000007", issued.challengeId()));
        assertBalances("49500.00", "1500.00");
        // A retry of the same transfer with the same key is answered from the first result...
        w.otpService.verify(w.raviUser.getId(), issued.challengeId(), code, binding);
        assertTrue(w.service.transfer(w.cmd("500.00", "k-000007", issued.challengeId())).replayed());
        assertEquals("OTP_USED", assertThrows(TransferException.class,
                () -> w.otpService.verify(w.raviUser.getId(), issued.challengeId(), "999999".equals(code) ? "111111" : "999999",
                        binding)).getCode());
    }

    @Test
    void aUsedCodeCannotAuthoriseASecondLargeTransfer() {
        w.paidBefore(w.raviAcc, w.sitaAcc);
        TransferResult first = transferWithOtp("15000.00", "big-000001");
        assertTrue(first.otpVerified());
        String challenge = w.otps.all().get(0).getChallengeId();
        TransferException reused = assertThrows(TransferException.class,
                () -> w.service.transfer(w.cmd("15000.00", "big-000002", challenge)));
        assertEquals("OTP_NOT_VERIFIED", reused.getCode());
        assertBalances("35000.00", "16000.00");
    }

    @Test
    void wrongCodesAreCountedAndTheFifthDestroysTheCode() {
        String binding = TransferOtpService.binding(w.raviAcc.getId(), w.sitaAcc.getAccountNumber(), bd("500.00"));
        TransferOtpService.Issued issued = w.otpService.issue(w.raviUser.getId(), binding, w.ravi.getPhone());
        String right = w.deliveredCodes.get(0);
        String wrong = right.equals("000000") ? "111111" : "000000";
        for (int i = 4; i >= 1; i--) {
            TransferException e = assertThrows(TransferException.class,
                    () -> w.otpService.verify(w.raviUser.getId(), issued.challengeId(), wrong, binding));
            assertEquals("Incorrect code. " + i + (i == 1 ? " attempt" : " attempts") + " left.", e.getMessage());
        }
        TransferException last = assertThrows(TransferException.class,
                () -> w.otpService.verify(w.raviUser.getId(), issued.challengeId(), wrong, binding));
        assertEquals("OTP_TOO_MANY_ATTEMPTS", last.getCode());
        TransferException gone = assertThrows(TransferException.class,
                () -> w.otpService.verify(w.raviUser.getId(), issued.challengeId(), right, binding));
        assertEquals("OTP_NOT_FOUND", gone.getCode(), "even the right code no longer works");
    }

    @Test
    void expiredCodeIsRefusedAndAnotherUsersCodeIsInvisible() {
        String binding = TransferOtpService.binding(w.raviAcc.getId(), w.sitaAcc.getAccountNumber(), bd("500.00"));
        TransferOtpService.Issued issued = w.otpService.issue(w.raviUser.getId(), binding, w.ravi.getPhone());
        String code = w.deliveredCodes.get(0);
        assertEquals("OTP_NOT_FOUND", assertThrows(TransferException.class,
                () -> w.otpService.verify(w.sitaUser.getId(), issued.challengeId(), code, binding)).getCode());
        TransferOtpChallenge c = w.otps.all().get(0);
        c.setExpiresAt(LocalDateTime.now().minusSeconds(1));
        assertEquals("OTP_EXPIRED", assertThrows(TransferException.class,
                () -> w.otpService.verify(w.raviUser.getId(), issued.challengeId(), code, binding)).getCode());
    }

    @Test
    void requestingANewCodeCancelsTheOldOne() {
        String binding = TransferOtpService.binding(w.raviAcc.getId(), w.sitaAcc.getAccountNumber(), bd("500.00"));
        TransferOtpService.Issued first = w.otpService.issue(w.raviUser.getId(), binding, w.ravi.getPhone());
        w.otpService.issue(w.raviUser.getId(), binding, w.ravi.getPhone());
        assertEquals("OTP_NOT_FOUND", assertThrows(TransferException.class,
                () -> w.otpService.verify(w.raviUser.getId(), first.challengeId(), w.deliveredCodes.get(0), binding)).getCode());
    }

    @Test
    void perTransferAndDailyLimitsAreEnforced() {
        w.paidBefore(w.raviAcc, w.sitaAcc);
        w.raviAcc.setBalance(bd("500000.00"));
        w.settings.update(Map.of("perTransferLimit", "9000", "dailyLimit", "20000", "otpThreshold", "50000"));

        TransferException tooBig = assertThrows(TransferException.class,
                () -> w.service.transfer(w.cmd("9000.01", "k-000010", null)));
        assertEquals("PER_TRANSFER_LIMIT", tooBig.getCode());
        assertEquals("The maximum for a single transfer is ₹9,000.00.", tooBig.getMessage());

        w.service.transfer(w.cmd("9000.00", "k-000011", null));
        w.service.transfer(w.cmd("9000.00", "k-000012", null));
        TransferException daily = assertThrows(TransferException.class,
                () -> w.service.transfer(w.cmd("2000.01", "k-000013", null)));
        assertEquals("DAILY_LIMIT", daily.getCode());
        assertTrue(daily.getMessage().endsWith("You can still send ₹2,000.00 today."), daily.getMessage());
        w.service.transfer(w.cmd("2000.00", "k-000014", null));
        assertEquals(0, w.service.transferredToday(w.raviAcc.getId(), w.ravi.getCustomerId()).compareTo(bd("20000.00")));
    }

    @Test
    void yesterdaysTransfersDoNotCountTowardsToday() {
        w.paidBefore(w.raviAcc, w.sitaAcc);
        w.settings.update(Map.of("perTransferLimit", "5000", "dailyLimit", "5000"));
        w.service.transfer(w.cmd("5000.00", "k-000020", null));
        w.ledger.all().forEach(t -> TransferWorld.set(t, "transactionDate", LocalDateTime.now().minusDays(1)));
        w.service.transfer(w.cmd("5000.00", "k-000021", null));
        assertBalances("40000.00", "11000.00");
    }

    @Test
    void doubleClickOrRetryWithTheSameKeyMovesMoneyOnce() {
        w.paidBefore(w.raviAcc, w.sitaAcc);
        TransferResult first = w.service.transfer(w.cmd("700.00", "click-0001", null));
        TransferResult second = w.service.transfer(w.cmd("700.00", "click-0001", null));
        assertTrue(second.replayed());
        assertEquals(first.referenceNumber(), second.referenceNumber());
        assertBalances("49300.00", "1700.00");

        TransferException misuse = assertThrows(TransferException.class,
                () -> w.service.transfer(w.cmd("701.00", "click-0001", null)));
        assertEquals("IDEMPOTENCY_KEY_REUSED", misuse.getCode());
        assertBalances("49300.00", "1700.00");
    }

    @Test
    void insufficientFundsFrozenInactiveAndForeignAccountsAreRefused() {
        w.paidBefore(w.raviAcc, w.sitaAcc);
        assertEquals("INSUFFICIENT_FUNDS", assertThrows(TransferException.class,
                () -> w.service.transfer(w.cmd("50000.01", "k-000030", null))).getCode());

        w.raviAcc.setTransfersFrozen(true);
        w.raviAcc.setFrozenReason("you reported activity you did not recognise");
        TransferException frozen = assertThrows(TransferException.class,
                () -> w.service.transfer(w.cmd("1.00", "k-000031", null)));
        assertEquals("TRANSFERS_FROZEN", frozen.getCode());
        assertTrue(frozen.getMessage().contains("you reported activity"));
        w.raviAcc.setTransfersFrozen(false);

        w.sitaAcc.setActive(false);
        assertThrows(AccountException.class, () -> w.service.transfer(w.cmd("1.00", "k-000032", null)));
        w.sitaAcc.setActive(true);

        var stolen = new com.epdcl.webdisplay.service.impl.AccountService.TransferCommand(
                w.raviAcc.getId(), w.sita.getCustomerId(), w.sitaUser.getId(), w.sitaAcc.getId(),
                w.sitaAcc.getAccountNumber(), bd("1.00"), "k-000033", null);
        assertEquals("Sender account not found",
                assertThrows(AccountException.class, () -> w.service.transfer(stolen)).getMessage(),
                "Sita cannot send money from Ravi's account");
        assertBalances("50000.00", "1000.00");
    }

    @Test
    void theServiceItselfRefusesATransferWithoutARequestId() {
        w.paidBefore(w.raviAcc, w.sitaAcc);
        assertEquals("MISSING_IDEMPOTENCY_KEY", assertThrows(TransferException.class,
                () -> w.service.transfer(w.cmd("10.00", null, null))).getCode());
        assertEquals("MISSING_IDEMPOTENCY_KEY", assertThrows(TransferException.class,
                () -> w.service.transfer(w.cmd("10.00", "  ", null))).getCode());
        assertBalances("50000.00", "1000.00");
    }

    @Test
    void largeTransferIsCompletedButFlaggedForStaffWithReasons() {
        w.raviAcc.setBalance(bd("200000.00"));
        TransferResult r = transferWithOtp("60000.00", "k-000040");
        assertNotNull(r);
        assertEquals(1, w.reviews.rows.size());
        TransferReview review = w.reviews.all().get(0);
        assertEquals("OPEN", review.getStatus());
        assertTrue(review.isOtpVerified());
        assertTrue(review.getReasons().contains("LARGE_AMOUNT"), review.getReasons());
        assertTrue(review.getReasons().contains("NEW_RECIPIENT_HIGH_VALUE"), review.getReasons());
        assertEquals(r.referenceNumber(), review.getReferenceNumber());
    }

    @Test
    void thirdTransferWithinTenMinutesIsFlaggedEvenWhenSmall() {
        w.paidBefore(w.raviAcc, w.sitaAcc);
        w.service.transfer(w.cmd("100.00", "rapid-0001", null));
        w.service.transfer(w.cmd("100.00", "rapid-0002", null));
        assertTrue(w.reviews.rows.isEmpty(), "two transfers are normal");
        TransferResult third = w.service.transfer(w.cmd("100.00", "rapid-0003", null));
        assertEquals(1, w.reviews.rows.size());
        TransferReview review = w.reviews.all().get(0);
        assertEquals(third.referenceNumber(), review.getReferenceNumber());
        assertTrue(review.getReasons().startsWith("RAPID_TRANSFERS (+50): Transfer number 3"), review.getReasons());
    }

    @Test
    void ordinaryTransfersAreNotFlagged() {
        w.paidBefore(w.raviAcc, w.sitaAcc);
        w.service.transfer(w.cmd("2500.00", "k-000050", null));
        assertTrue(w.reviews.rows.isEmpty());
    }

    @Test
    void transferRightAfterAPhoneChangeIsFlagged() {
        w.paidBefore(w.raviAcc, w.sitaAcc);
        w.auditService.recordActivity(w.raviUser, "CUSTOMER_PHONE_UPDATED", "Phone changed", null);
        w.raviAcc.setBalance(bd("12000.00"));
        TransferResult r = transferWithOtp("11000.00", "k-000060");
        assertNotNull(r);
        TransferReview review = w.reviews.all().get(0);
        assertTrue(review.getReasons().contains("AFTER_SECURITY_CHANGE"), review.getReasons());
        assertTrue(review.getReasons().contains("EMPTIES_ACCOUNT"), review.getReasons());
    }

    @Test
    void depositsAndWithdrawalsUseExactMoney() {
        w.service.deposit(w.sitaAcc.getId(), bd("0.10"));
        w.service.deposit(w.sitaAcc.getId(), bd("0.20"));
        assertEquals("1000.30", w.sitaAcc.getBalance().toPlainString());
        w.service.withdraw(w.sitaAcc.getId(), bd("1000.30"));
        assertEquals(0, w.sitaAcc.getBalance().signum());
        assertThrows(AccountException.class, () -> w.service.withdraw(w.sitaAcc.getId(), bd("0.01")));
    }
}
