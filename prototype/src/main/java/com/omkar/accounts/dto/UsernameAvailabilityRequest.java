package com.omkar.accounts.dto;

import jakarta.validation.constraints.NotBlank;

public record UsernameAvailabilityRequest(
        @NotBlank(message = "Username is required.")
        String username
) {
}
