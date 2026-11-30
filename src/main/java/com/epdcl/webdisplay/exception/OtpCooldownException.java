package com.epdcl.webdisplay.exception;

/**
 * A new one-time code was requested before the resend wait ended. No code was
 * created or sent. Answered with HTTP 429 and a Retry-After header.
 */
public class OtpCooldownException extends RuntimeException {

    private final long retryAfterSeconds;

    public OtpCooldownException(long retryAfterSeconds) {
        super("Please wait before requesting another OTP. You can request a new one in "
                + Math.max(1, retryAfterSeconds) + (Math.max(1, retryAfterSeconds) == 1 ? " second." : " seconds."));
        this.retryAfterSeconds = Math.max(1, retryAfterSeconds);
    }

    public long getRetryAfterSeconds() {
        return retryAfterSeconds;
    }
}
