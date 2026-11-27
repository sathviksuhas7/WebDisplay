package com.epdcl.webdisplay.security;

import com.epdcl.webdisplay.controller.AccountController;
import com.epdcl.webdisplay.exception.AccountException;
import com.epdcl.webdisplay.exception.TransferException;
import com.epdcl.webdisplay.repo.CustomerRepository;
import com.epdcl.webdisplay.repo.EmployeeRepository;
import com.epdcl.webdisplay.testsupport.Fakes;

import jakarta.servlet.http.HttpSession;

import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The HTTP flow the customer dashboard uses: 428 + code, then confirm. */
class TransferEndpointTest {

    private final TransferWorld w = new TransferWorld();
    private final AccountController controller = new AccountController(
            w.service,
            Fakes.repository(EmployeeRepository.class, new Fakes.Table<>()),
            Fakes.repository(CustomerRepository.class, w.customers),
            w.otpService,
            w.auditService);

    private ResponseEntity<?> put(HttpSession session, Map<String, Object> body, String key) {
        var req = Fakes.request("PUT", "/api/accounts/100/transfer", "10.0.0.9", session, Map.of(), Map.of());
        return controller.transfer(w.raviAcc.getId(), body, key, session, req);
    }

    private HttpSession signedInRavi() {
        HttpSession s = Fakes.session();
        s.setAttribute("loggedInUser", w.raviUser);
        return s;
    }

    @Test
    @SuppressWarnings("unchecked")
    void firstCallAsksForACodeSecondCallWithTheCodeSendsTheMoney() {
        HttpSession session = signedInRavi();
        Map<String, Object> body = new HashMap<>(Map.of("recipientAccountNumber", "dc2511250200", "amount", 750.5));

        ResponseEntity<?> first = put(session, body, "browser-key-0001");
        assertEquals(428, first.getStatusCode().value());
        Map<String, Object> ask = (Map<String, Object>) first.getBody();
        assertEquals(true, ask.get("otpRequired"));
        assertEquals("98******10", ask.get("sentTo"));
        assertEquals(List.of("This is your first transfer to this account."), ask.get("reasons"));
        assertEquals("50000.00", w.raviAcc.getBalance().toPlainString(), "nothing moved yet");

        body.put("otpChallengeId", ask.get("challengeId"));
        body.put("otp", w.deliveredCodes.get(0));
        ResponseEntity<?> second = put(session, body, "browser-key-0001");
        assertEquals(200, second.getStatusCode().value());
        Map<String, Object> done = (Map<String, Object>) second.getBody();
        assertEquals(true, done.get("otpVerified"));
        assertTrue(((String) done.get("message")).startsWith("Money transferred successfully. Reference: BT"));
        assertEquals("49249.50", w.raviAcc.getBalance().toPlainString());

        ResponseEntity<?> retry = put(session, body, "browser-key-0001");
        assertEquals(true, ((Map<String, Object>) retry.getBody()).get("replayed"), "network retry is harmless");
        assertEquals("49249.50", w.raviAcc.getBalance().toPlainString());

        assertTrue(w.audit.all().stream().anyMatch(a -> a.getAction().equals("TRANSFER_OTP_SENT")));
        assertEquals(1, w.audit.all().stream().filter(a -> a.getAction().equals("TRANSFER_SENT")).count());
    }

    @Test
    void wrongCodeIsRefusedWithoutMovingMoney() {
        HttpSession session = signedInRavi();
        Map<String, Object> body = new HashMap<>(Map.of("recipientAccountNumber", "DC2511250200", "amount", "750"));
        @SuppressWarnings("unchecked")
        Map<String, Object> ask = (Map<String, Object>) put(session, body, "browser-key-0002").getBody();
        body.put("otpChallengeId", ask.get("challengeId"));
        body.put("otp", w.deliveredCodes.get(0).equals("123456") ? "654321" : "123456");
        TransferException e = assertThrows(TransferException.class, () -> put(session, body, "browser-key-0002"));
        assertEquals("OTP_WRONG", e.getCode());
        assertEquals("50000.00", w.raviAcc.getBalance().toPlainString());
    }

    @Test
    void badInputIsRefusedClearly() {
        HttpSession session = signedInRavi();
        assertThrows(AccountException.class, () -> put(session,
                new HashMap<>(Map.of("recipientAccountNumber", "DC2511250200", "amount", "12.345")), "key-00000001"));
        assertThrows(AccountException.class, () -> put(session,
                new HashMap<>(Map.of("recipientAccountNumber", "NOPE", "amount", "12")), "key-00000002"));
        assertEquals("MISSING_IDEMPOTENCY_KEY", assertThrows(TransferException.class, () -> put(session,
                new HashMap<>(Map.of("recipientAccountNumber", "DC2511250200", "amount", "12")), null)).getCode(),
                "a client that sends no request ID is refused, so it cannot repeat a transfer");
        assertEquals("INVALID_IDEMPOTENCY_KEY", assertThrows(TransferException.class, () -> put(session,
                new HashMap<>(Map.of("recipientAccountNumber", "DC2511250200", "amount", "12")), "x';--")).getCode());
        assertEquals(401, put(Fakes.session(), new HashMap<>(Map.of("recipientAccountNumber", "DC2511250200",
                "amount", "12")), null).getStatusCode().value());
        assertFalse(w.audit.all().stream().anyMatch(a -> a.getAction().equals("TRANSFER_SENT")));
    }

    @Test
    void refusedTransfersAndWrongCodesAreRecorded() {
        w.paidBefore(w.raviAcc, w.sitaAcc);
        w.settings.update(Map.of("perTransferLimit", "100", "dailyLimit", "200", "otpThreshold", "150"));
        HttpSession session = signedInRavi();
        TransferException e = assertThrows(TransferException.class, () -> put(session,
                new HashMap<>(Map.of("recipientAccountNumber", "DC2511250200", "amount", "150")), "refused-0001"));
        assertEquals("PER_TRANSFER_LIMIT", e.getCode());
        assertTrue(w.audit.all().stream().anyMatch(a -> a.getAction().equals("TRANSFER_REFUSED")
                && a.getDetails().startsWith("PER_TRANSFER_LIMIT:")));
        assertEquals("50000.00", w.raviAcc.getBalance().toPlainString());
    }
}
