package com.epdcl.webdisplay.exception;

import com.epdcl.webdisplay.testsupport.Fakes;
import com.epdcl.webdisplay.util.Money;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.context.request.ServletWebRequest;
import org.springframework.web.method.annotation.ExceptionHandlerMethodResolver;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Issues 2 and 3: invalid amounts answer 400, the OTP resend wait answers 429. */
class ErrorResponsesTest {

    private final GlobalExceptionHandler handler = new GlobalExceptionHandler(null);
    private final ServletWebRequest web = new ServletWebRequest(
            Fakes.request("PUT", "/api/accounts/1/deposit", "127.0.0.1", null, Map.of(), Map.of()));
    private final ExceptionHandlerMethodResolver resolver =
            new ExceptionHandlerMethodResolver(GlobalExceptionHandler.class);

    @Test
    void everyKindOfBadAmountIsAnInvalidAmount() {
        for (Object bad : new Object[]{null, "", "  ", "abc", "0", "0.00", "-5", "10.555", "1e400"}) {
            assertThrows(InvalidAmountException.class, () -> Money.parsePositive(bad, "Deposit amount"),
                    "should be refused: " + bad);
        }
        assertEquals("Deposit amount can have at most 2 decimal places",
                assertThrows(InvalidAmountException.class, () -> Money.parsePositive("10.555", "Deposit amount")).getMessage());
        assertEquals("Deposit amount must be greater than zero",
                assertThrows(InvalidAmountException.class, () -> Money.parsePositive("-5", "Deposit amount")).getMessage());
        assertEquals("100.50", Money.parsePositive("100.5", "Deposit amount").toPlainString(), "valid amounts unchanged");
    }

    @Test
    void invalidAmountIs400NotAccountNotFound() {
        assertEquals("handleInvalidAmount",
                resolver.resolveMethod(new InvalidAmountException("x")).getName(),
                "Spring must pick the specific handler, not the AccountException one");
        ResponseEntity<ErrorDetails> r = handler.handleInvalidAmount(
                new InvalidAmountException("Transfer amount can have at most 2 decimal places"), web);
        assertEquals(HttpStatus.BAD_REQUEST, r.getStatusCode());
        assertEquals("INVALID_AMOUNT", r.getBody().errorCode());
        assertEquals("Transfer amount can have at most 2 decimal places", r.getBody().message());
    }

    @Test
    void accountNotFoundIsUnchanged() {
        assertEquals("handleAccountException",
                resolver.resolveMethod(new AccountException("Account not found with id: 99")).getName());
        ResponseEntity<ErrorDetails> r = handler.handleAccountException(new AccountException("Account not found with id: 99"), web);
        assertEquals(HttpStatus.NOT_FOUND, r.getStatusCode());
        assertEquals("ACCOUNT_NOT_FOUND", r.getBody().errorCode());
    }

    @Test
    void otpCooldownIs429WithRetryAfter() {
        assertEquals("handleOtpCooldown", resolver.resolveMethod(new OtpCooldownException(42)).getName());
        ResponseEntity<ErrorDetails> r = handler.handleOtpCooldown(new OtpCooldownException(42), web);
        assertEquals(HttpStatus.TOO_MANY_REQUESTS, r.getStatusCode());
        assertEquals("42", r.getHeaders().getFirst("Retry-After"));
        assertEquals("OTP_RESEND_COOLDOWN", r.getBody().errorCode());
        assertTrue(r.getBody().message().startsWith("Please wait before requesting another OTP."));
        assertTrue(r.getBody().message().contains("42 seconds"));
    }
}
