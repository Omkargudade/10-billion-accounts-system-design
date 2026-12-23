package com.omkar.accounts.dto;

public record AvailabilityResponse(
        String status,
        boolean reservation
) {
    public static AvailabilityResponse available() {
        return new AvailabilityResponse("AVAILABLE", false);
    }

    public static AvailabilityResponse taken() {
        return new AvailabilityResponse("TAKEN", false);
    }
}
