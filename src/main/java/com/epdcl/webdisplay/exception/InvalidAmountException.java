package com.epdcl.webdisplay.exception;

/**
 * An amount typed by a user or sent by a client is not acceptable (missing, not a
 * number, zero or negative, more than 2 decimal places, too large).
 *
 * <p>It extends {@link AccountException} so every existing {@code catch (AccountException)}
 * keeps working, but {@code GlobalExceptionHandler} answers it with HTTP 400
 * {@code INVALID_AMOUNT} instead of the 404 {@code ACCOUNT_NOT_FOUND} used for
 * other account errors.
 */
public class InvalidAmountException extends AccountException {
    public InvalidAmountException(String message) {
        super(message);
    }
}
