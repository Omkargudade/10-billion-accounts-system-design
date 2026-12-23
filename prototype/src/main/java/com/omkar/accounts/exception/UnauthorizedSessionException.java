package com.omkar.accounts.exception;

import org.springframework.http.HttpStatus;

public class UnauthorizedSessionException extends ApiException {

    public UnauthorizedSessionException(String message) {
        super(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED_SIGNUP_SESSION", message, false);
    }
}
