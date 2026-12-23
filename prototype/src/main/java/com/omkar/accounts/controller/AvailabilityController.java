package com.omkar.accounts.controller;

import com.omkar.accounts.dto.AvailabilityResponse;
import com.omkar.accounts.dto.EmailAvailabilityRequest;
import com.omkar.accounts.dto.UsernameAvailabilityRequest;
import com.omkar.accounts.service.AvailabilityService;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/availability")
public class AvailabilityController {

    private final AvailabilityService availabilityService;

    public AvailabilityController(AvailabilityService availabilityService) {
        this.availabilityService = availabilityService;
    }

    @PostMapping("/username")
    public ResponseEntity<AvailabilityResponse> checkUsername(
            @Valid @RequestBody UsernameAvailabilityRequest request
    ) {
        return ResponseEntity.ok(availabilityService.checkUsername(request.username()));
    }

    @PostMapping("/email")
    public ResponseEntity<AvailabilityResponse> checkEmail(
            @RequestHeader("Authorization") String authorizationHeader,
            @Valid @RequestBody EmailAvailabilityRequest request
    ) {
        return ResponseEntity.ok(availabilityService.checkEmail(request.email(), authorizationHeader));
    }
}
