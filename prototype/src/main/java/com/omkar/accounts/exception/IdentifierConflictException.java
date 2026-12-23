package com.omkar.accounts.exception;

import org.springframework.http.HttpStatus;

public class IdentifierConflictException extends ApiException {

    public IdentifierConflictException(String message) {
        super(HttpStatus.CONFLICT, "IDENTIFIER_CONFLICT", message, false);
    }
}
