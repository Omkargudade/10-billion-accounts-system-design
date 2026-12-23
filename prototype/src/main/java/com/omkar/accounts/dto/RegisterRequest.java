package com.omkar.accounts.dto;

import jakarta.validation.constraints.NotBlank;

public record RegisterRequest(
        @NotBlank(message = "Username is required.")
        String username,
        @NotBlank(message = "Email is required.")
        String email
) {
}
