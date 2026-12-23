package com.omkar.accounts.exception;

import org.springframework.http.HttpStatus;

public class ServiceUnavailableException extends ApiException {

    public ServiceUnavailableException(String message, Throwable cause) {
        super(HttpStatus.SERVICE_UNAVAILABLE, "UNKNOWN_OR_UNAVAILABLE", message, true, cause);
    }

    public ServiceUnavailableException(String message) {
        super(HttpStatus.SERVICE_UNAVAILABLE, "UNKNOWN_OR_UNAVAILABLE", message, true);
    }
}
