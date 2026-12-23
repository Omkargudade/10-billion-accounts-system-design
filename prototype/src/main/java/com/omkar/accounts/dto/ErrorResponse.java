package com.omkar.accounts.dto;

public record ErrorResponse(
        String status,
        String code,
        String message,
        boolean retryable
) {
}
