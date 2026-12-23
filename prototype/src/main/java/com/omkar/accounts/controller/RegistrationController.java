package com.omkar.accounts.controller;

import com.omkar.accounts.dto.RegisterRequest;
import com.omkar.accounts.dto.RegisterResponse;
import com.omkar.accounts.service.RegistrationService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
public class RegistrationController {

    private final RegistrationService registrationService;

    public RegistrationController(RegistrationService registrationService) {
        this.registrationService = registrationService;
    }

    @PostMapping("/register")
    public ResponseEntity<RegisterResponse> register(
            @RequestHeader("Authorization") String authorizationHeader,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @Valid @RequestBody RegisterRequest request
    ) {
        RegisterResponse response = registrationService.register(
                request.username(),
                request.email(),
                idempotencyKey,
                authorizationHeader
        );
        // 201 Created for a new committed account; 200 OK for an idempotent replay.
        HttpStatus status = response.replayed() ? HttpStatus.OK : HttpStatus.CREATED;
        return ResponseEntity.status(status).body(response);
    }
}
