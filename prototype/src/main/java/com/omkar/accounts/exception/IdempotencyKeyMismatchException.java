package com.omkar.accounts.exception;

import org.springframework.http.HttpStatus;

public class IdempotencyKeyMismatchException extends ApiException {

    public IdempotencyKeyMismatchException(String message) {
        super(HttpStatus.CONFLICT, "IDEMPOTENCY_KEY_PAYLOAD_MISMATCH", message, false);
    }
}
