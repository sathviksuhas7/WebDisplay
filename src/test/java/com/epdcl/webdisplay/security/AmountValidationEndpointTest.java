package com.epdcl.webdisplay.security;

import com.epdcl.webdisplay.controller.AccountController;
import com.epdcl.webdisplay.exception.GlobalExceptionHandler;
import com.epdcl.webdisplay.repo.CustomerRepository;
import com.epdcl.webdisplay.repo.EmployeeRepository;
import com.epdcl.webdisplay.testsupport.Fakes;

import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/**
 * Issue 2 at endpoint level: the real AccountController endpoints, called through
 * Spring MVC with the real GlobalExceptionHandler, answer every invalid amount with
 * 400 INVALID_AMOUNT (never 404 or 500), a missing account still with 404
 * ACCOUNT_NOT_FOUND, and valid amounts still work.
 */
class AmountValidationEndpointTest {

    private final TransferWorld w = new TransferWorld();
    private final MockMvc mvc = MockMvcBuilders
            .standaloneSetup(new AccountController(
                    w.service,
                    Fakes.repository(EmployeeRepository.class, new Fakes.Table<>()),
                    Fakes.repository(CustomerRepository.class, w.customers),
                    w.otpService,
                    w.auditService))
            .setControllerAdvice(new GlobalExceptionHandler(null))
            .build();

    /** JSON value for "amount": text, number, or the field left out (null). */
    private static final String[] BAD_AMOUNTS = {
            "\"10.555\"", "10.555", "0", "\"0\"", "\"0.00\"", "-5", "\"-5\"", "\"abc\"", "\"\"", "null", "\"1e400\"", null
    };

    private MockHttpSession ravi() {
        MockHttpSession s = new MockHttpSession();
        s.setAttribute("loggedInUser", w.raviUser);
        s.setAttribute("role", "CUSTOMER");
        return s;
    }

    private static String body(String amountJson, String recipient) {
        List<String> parts = new ArrayList<>();
        if (recipient != null) parts.add("\"recipientAccountNumber\":\"" + recipient + "\"");
        if (amountJson != null) parts.add("\"amount\":" + amountJson);
        return "{" + String.join(",", parts) + "}";
    }

    private MvcResult call(String path, String json) throws Exception {
        return mvc.perform(put(path).session(ravi()).contentType(MediaType.APPLICATION_JSON).content(json)
                        .header("Idempotency-Key", UUID.randomUUID().toString()))
                .andReturn();
    }

    private static void assertError(MvcResult r, int status, String code, String what) throws Exception {
        String json = r.getResponse().getContentAsString();
        assertEquals(status, r.getResponse().getStatus(), what + " -> " + json);
        assertTrue(json.contains("\"errorCode\":\"" + code + "\""), what + " -> " + json);
    }

    private BigDecimal raviBalance() {
        return w.accounts.rows.get(w.raviAcc.getId()).getBalance();
    }

    @Test
    void depositRefusesEveryInvalidAmountWith400() throws Exception {
        BigDecimal before = raviBalance();
        for (String a : BAD_AMOUNTS) {
            assertError(call("/api/accounts/" + w.raviAcc.getId() + "/deposit", body(a, null)),
                    400, "INVALID_AMOUNT", "deposit " + a);
        }
        assertEquals(0, before.compareTo(raviBalance()), "no money moved");
    }

    @Test
    void withdrawalRefusesEveryInvalidAmountWith400() throws Exception {
        BigDecimal before = raviBalance();
        for (String a : BAD_AMOUNTS) {
            assertError(call("/api/accounts/" + w.raviAcc.getId() + "/withdraw", body(a, null)),
                    400, "INVALID_AMOUNT", "withdraw " + a);
        }
        assertEquals(0, before.compareTo(raviBalance()), "no money moved");
    }

    @Test
    void transferRefusesEveryInvalidAmountWith400() throws Exception {
        BigDecimal before = raviBalance();
        int ledgerRows = w.bankTx.all().size();
        for (String a : BAD_AMOUNTS) {
            assertError(call("/api/accounts/" + w.raviAcc.getId() + "/transfer", body(a, w.sitaAcc.getAccountNumber())),
                    400, "INVALID_AMOUNT", "transfer " + a);
        }
        assertEquals(0, before.compareTo(raviBalance()), "no money moved");
        assertEquals(ledgerRows, w.bankTx.all().size(), "no transfer recorded");
    }

    @Test
    void transferWithoutRecipientIs400() throws Exception {
        for (String json : new String[]{body("50", null), body("50", ""), body("50", "   "), "{}"}) {
            MvcResult r = call("/api/accounts/" + w.raviAcc.getId() + "/transfer", json);
            assertError(r, 400, "RECIPIENT_REQUIRED", "transfer " + json);
            assertTrue(r.getResponse().getContentAsString().contains("Recipient account number is required"));
        }
    }

    @Test
    void missingAccountIsStill404() throws Exception {
        assertError(call("/api/accounts/999999/deposit", body("10", null)), 404, "ACCOUNT_NOT_FOUND", "deposit to missing account");
        assertError(call("/api/accounts/999999/withdraw", body("10", null)), 404, "ACCOUNT_NOT_FOUND", "withdraw from missing account");
        assertError(call("/api/accounts/" + w.raviAcc.getId() + "/transfer", body("10", "DC9999999999")),
                404, "ACCOUNT_NOT_FOUND", "transfer to missing recipient");
    }

    @Test
    void validAmountsStillWork() throws Exception {
        BigDecimal before = raviBalance();
        MvcResult d = call("/api/accounts/" + w.raviAcc.getId() + "/deposit", body("\"100.50\"", null));
        assertEquals(200, d.getResponse().getStatus(), d.getResponse().getContentAsString());
        MvcResult wd = call("/api/accounts/" + w.raviAcc.getId() + "/withdraw", body("0.50", null));
        assertEquals(200, wd.getResponse().getStatus(), wd.getResponse().getContentAsString());
        assertEquals(0, before.add(new BigDecimal("100.00")).compareTo(raviBalance()), "exactly +100.50 -0.50");

        w.paidBefore(w.raviAcc, w.sitaAcc); // known recipient: small transfer needs no code
        MvcResult t = call("/api/accounts/" + w.raviAcc.getId() + "/transfer", body("\"10.25\"", w.sitaAcc.getAccountNumber()));
        assertEquals(200, t.getResponse().getStatus(), t.getResponse().getContentAsString());
        assertTrue(t.getResponse().getContentAsString().contains("Money transferred successfully"));
        assertEquals(0, before.add(new BigDecimal("89.75")).compareTo(raviBalance()), "then exactly -10.25");
    }
}
