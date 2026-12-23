package com.omkar.accounts.dto;

import jakarta.validation.constraints.NotBlank;

public record EmailAvailabilityRequest(
        @NotBlank(message = "Email is required.")
        String email
) {
}
