package com.omkar.accounts.controller;

import com.omkar.accounts.config.AppProperties;
import com.omkar.accounts.config.RateLimiterFilter;
import com.omkar.accounts.dto.AvailabilityResponse;
import com.omkar.accounts.dto.RegisterResponse;
import com.omkar.accounts.exception.GlobalExceptionHandler;
import com.omkar.accounts.exception.IdempotencyKeyMismatchException;
import com.omkar.accounts.exception.IdentifierConflictException;
import com.omkar.accounts.exception.ServiceUnavailableException;
import com.omkar.accounts.service.AvailabilityService;
import com.omkar.accounts.service.RegistrationService;
import com.omkar.accounts.service.SignupSessionService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = {AvailabilityController.class, RegistrationController.class, DevSessionController.class})
@Import({GlobalExceptionHandler.class, RateLimiterFilter.class, ApiContractMockMvcTest.PropsConfig.class})
@TestPropertySource(properties = {
        "app.auth.dev-token-enabled=true",
        "app.rate-limit.enabled=true",
        "app.rate-limit.requests-per-second=100",
        "app.rate-limit.burst-capacity=100"
})
class ApiContractMockMvcTest {

    @TestConfiguration
    @EnableConfigurationProperties(AppProperties.class)
    static class PropsConfig {
    }

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private AvailabilityService availabilityService;

    @MockitoBean
    private RegistrationService registrationService;

    @MockitoBean
    private SignupSessionService signupSessionService;

    @Test
    void returns200ForAvailableAndTakenUsername() throws Exception {
        when(availabilityService.checkUsername("alice")).thenReturn(AvailabilityResponse.available());

        mockMvc.perform(post("/api/v1/availability/username")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"alice\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("AVAILABLE"))
                .andExpect(jsonPath("$.reservation").value(false));
    }

    @Test
    void returns201ForNewRegistrationAnd200ForReplay() throws Exception {
        when(registrationService.register(anyString(), anyString(), anyString(), anyString()))
                .thenReturn(new RegisterResponse("REGISTERED", "11111111-1111-4111-8111-111111111111", false))
                .thenReturn(new RegisterResponse("REGISTERED", "11111111-1111-4111-8111-111111111111", true));

        mockMvc.perform(post("/api/v1/register")
                        .header("Authorization", "Bearer dev-token")
                        .header("Idempotency-Key", "2e1d2fc7-d07b-4f77-bcf9-39799b1c4377")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"alice\",\"email\":\"alice@example.com\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("REGISTERED"))
                .andExpect(jsonPath("$.replayed").value(false));

        mockMvc.perform(post("/api/v1/register")
                        .header("Authorization", "Bearer dev-token")
                        .header("Idempotency-Key", "2e1d2fc7-d07b-4f77-bcf9-39799b1c4377")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"alice\",\"email\":\"alice@example.com\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.replayed").value(true));
    }

    @Test
    void returns400OnMissingIdempotencyKeyOrBlankBody() throws Exception {
        mockMvc.perform(post("/api/v1/register")
                        .header("Authorization", "Bearer dev-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"alice\",\"email\":\"alice@example.com\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MISSING_HEADER"));

        mockMvc.perform(post("/api/v1/availability/username")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_INPUT"));
    }

    @Test
    void returns401WhenEmailCheckMissingAuthorizationHeader() throws Exception {
        mockMvc.perform(post("/api/v1/availability/email")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"alice@example.com\"}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED_SIGNUP_SESSION"));
    }

    @Test
    void returns409OnConflictAndKeyMismatch() throws Exception {
        when(registrationService.register(anyString(), anyString(), anyString(), anyString()))
                .thenThrow(new IdentifierConflictException("Identifier unavailable."))
                .thenThrow(new IdempotencyKeyMismatchException("Payload mismatch."));

        mockMvc.perform(post("/api/v1/register")
                        .header("Authorization", "Bearer dev-token")
                        .header("Idempotency-Key", "2e1d2fc7-d07b-4f77-bcf9-39799b1c4377")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"alice\",\"email\":\"alice@example.com\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("IDENTIFIER_CONFLICT"));

        mockMvc.perform(post("/api/v1/register")
                        .header("Authorization", "Bearer dev-token")
                        .header("Idempotency-Key", "2e1d2fc7-d07b-4f77-bcf9-39799b1c4377")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"bob\",\"email\":\"alice@example.com\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_PAYLOAD_MISMATCH"));
    }

    @Test
    void returns503WhenSpannerUnavailable() throws Exception {
        when(availabilityService.checkUsername("alice"))
                .thenThrow(new ServiceUnavailableException("Spanner unreachable."));

        mockMvc.perform(post("/api/v1/availability/username")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"alice\"}"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.status").value("UNKNOWN"))
                .andExpect(jsonPath("$.retryable").value(true));
    }

    @Test
    void blocksNonLocalAndProxiedRequestsToDevSignupSessionEndpoint() throws Exception {
        mockMvc.perform(post("/api/v1/dev/signup-session")
                        .with(req -> {
                            req.setRemoteAddr("198.51.100.10");
                            return req;
                        })
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"alice@example.com\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN_NON_LOCAL_REQUEST"));

        mockMvc.perform(post("/api/v1/dev/signup-session")
                        .with(req -> {
                            req.setRemoteAddr("127.0.0.1");
                            return req;
                        })
                        .header("X-Forwarded-For", "203.0.113.5")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"alice@example.com\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN_NON_LOCAL_REQUEST"));

        mockMvc.perform(post("/api/v1/dev/signup-session")
                        .with(req -> {
                            req.setRemoteAddr("127.0.0.1");
                            return req;
                        })
                        .header("Forwarded", "for=203.0.113.5")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"alice@example.com\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN_NON_LOCAL_REQUEST"));

        mockMvc.perform(post("/api/v1/dev/signup-session")
                        .with(req -> {
                            req.setRemoteAddr("127.0.0.1");
                            return req;
                        })
                        .header("X-Real-IP", "203.0.113.5")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"alice@example.com\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN_NON_LOCAL_REQUEST"));
    }
}
