package com.myproject.S2dcms.Exception;

/**
 * Thrown when a rate limit or daily quota is exceeded.
 * Carries a friendly, user-facing message and the Retry-After hint.
 */
public class QuotaExceededException extends RuntimeException {

    private final int retryAfterSeconds;

    public QuotaExceededException(String message, int retryAfterSeconds) {
        super(message);
        this.retryAfterSeconds = retryAfterSeconds;
    }

    public int getRetryAfterSeconds() {
        return retryAfterSeconds;
    }
}

