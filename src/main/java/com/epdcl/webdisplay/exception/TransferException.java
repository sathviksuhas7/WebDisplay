package com.epdcl.webdisplay.exception;

import org.springframework.http.HttpStatus;

/**
 * A transfer that was refused for a business or security reason (limit
 * reached, account frozen, wrong code, ...). Answered with the given HTTP
 * status, a readable message and a stable code the page can react to.
 */
public class TransferException extends RuntimeException {

    private final String code;
    private final HttpStatus status;

    public TransferException(HttpStatus status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    public String getCode() {
        return code;
    }

    public HttpStatus getStatus() {
        return status;
    }
}
