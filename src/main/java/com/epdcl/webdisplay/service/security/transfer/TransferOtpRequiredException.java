package com.epdcl.webdisplay.service.security.transfer;

import java.util.List;

/**
 * Thrown inside the transfer transaction (before any money moves) when the
 * transfer needs a one-time code that was not supplied. The transaction rolls
 * back; the controller then issues a code and asks the customer for it.
 */
public class TransferOtpRequiredException extends RuntimeException {

    private final List<String> reasons;

    public TransferOtpRequiredException(List<String> reasons) {
        super("A one-time code is required for this transfer.");
        this.reasons = List.copyOf(reasons);
    }

    public List<String> getReasons() {
        return reasons;
    }
}
