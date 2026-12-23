package com.omkar.accounts.dto;

public record RegisterResponse(
        String status,
        String accountId,
        boolean replayed
) {
}
