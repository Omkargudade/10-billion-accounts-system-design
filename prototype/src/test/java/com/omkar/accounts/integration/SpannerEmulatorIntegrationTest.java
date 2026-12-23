package com.omkar.accounts.integration;

import com.google.cloud.spanner.DatabaseClient;
import com.google.cloud.spanner.ResultSet;
import com.google.cloud.spanner.Statement;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Full end-to-end integration tests against the REAL Google Spanner Emulator running on Docker.
 *
 * Automatically skipped if no Spanner Emulator is reachable at SPANNER_EMULATOR_HOST (default localhost:9010)
 * so unit builds never falsely report emulator results.
 *
 * Run with:
 *   docker compose up -d
 *   mvn test -Dtest=SpannerEmulatorIntegrationTest
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class SpannerEmulatorIntegrationTest {

    private static final String EMULATOR_HOST =
            System.getenv().getOrDefault("SPANNER_EMULATOR_HOST", "localhost:9010");
    private static final String TEST_DB_ID = "accounts_it_" + UUID.randomUUID().toString().replace("-", "").substring(0, 8);

    private static boolean emulatorReachable;

    @BeforeAll
    static void checkEmulatorAvailability() {
        emulatorReachable = isTcpPortOpen(EMULATOR_HOST, 500);
        Assumptions.assumeTrue(
                emulatorReachable,
                "SKIPPED: Google Spanner Emulator is not reachable at " + EMULATOR_HOST
                        + ". Start it with 'docker compose up -d' in prototype/ to run real emulator tests."
        );
    }

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        if (isTcpPortOpen(EMULATOR_HOST, 500)) {
            registry.add("app.spanner.emulator-host", () -> EMULATOR_HOST);
            registry.add("app.spanner.database-id", () -> TEST_DB_ID);
            registry.add("app.spanner.auto-init", () -> "true");
            registry.add("app.auth.dev-token-enabled", () -> "true");
            registry.add("app.rate-limit.enabled", () -> "false");
        } else {
            registry.add("app.spanner.auto-init", () -> "false");
        }
    }

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private DatabaseClient databaseClient;

    private String issueToken(String email) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        ResponseEntity<Map> resp = restTemplate.exchange(
                "/api/v1/dev/signup-session",
                HttpMethod.POST,
                new HttpEntity<>(Map.of("email", email), headers),
                Map.class
        );
        assertEquals(HttpStatus.OK, resp.getStatusCode());
        assertNotNull(resp.getBody());
        return (String) resp.getBody().get("authorizationHeader");
    }

    private ResponseEntity<Map> checkUsername(String username) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        return restTemplate.exchange(
                "/api/v1/availability/username",
                HttpMethod.POST,
                new HttpEntity<>(Map.of("username", username), headers),
                Map.class
        );
    }

    private ResponseEntity<Map> register(String username, String email, String idemKey, String authHeader) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("Authorization", authHeader);
        headers.set("Idempotency-Key", idemKey);
        return restTemplate.exchange(
                "/api/v1/register",
                HttpMethod.POST,
                new HttpEntity<>(Map.of("username", username, "email", email), headers),
                Map.class
        );
    }

    private long countRows(String sql, String paramName, String value) {
        Statement.Builder builder = Statement.newBuilder(sql);
        if (paramName != null) {
            builder.bind(paramName).to(value);
        }
        try (ResultSet rs = databaseClient.singleUse().executeQuery(builder.build())) {
            assertTrue(rs.next());
            return rs.getLong(0);
        }
    }

    @Test
    @Order(1)
    void fullFunctionalAndAtomicScenariosOnSpannerEmulator() {
        // 1. Available username
        assertEquals("AVAILABLE", checkUsername("alpha_user").getBody().get("status"));

        // 3. Successful registration
        String auth1 = issueToken("alpha@example.com");
        String idem1 = UUID.randomUUID().toString();
        ResponseEntity<Map> created = register("alpha_user", "alpha@example.com", idem1, auth1);
        assertEquals(HttpStatus.CREATED, created.getStatusCode());
        String accountId = (String) created.getBody().get("accountId");

        // 2. Existing username
        assertEquals("TAKEN", checkUsername("alpha_user").getBody().get("status"));

        // 6. Case-insensitive username uniqueness
        assertEquals("TAKEN", checkUsername("ALPHA_USER").getBody().get("status"));

        // 4. Duplicate username -> 409
        String auth2 = issueToken("other@example.com");
        assertEquals(HttpStatus.CONFLICT,
                register("Alpha_User", "other@example.com", UUID.randomUUID().toString(), auth2).getStatusCode());

        // 5 & 8. Duplicate email -> 409 and atomic rollback leaves new username AVAILABLE
        assertEquals(HttpStatus.CONFLICT,
                register("rolled_back_user", "alpha@EXAMPLE.COM", UUID.randomUUID().toString(), auth1).getStatusCode());
        assertEquals("AVAILABLE", checkUsername("rolled_back_user").getBody().get("status"));

        // 7. Invalid input -> 400
        assertEquals(HttpStatus.BAD_REQUEST, checkUsername("a!").getStatusCode());

        // 9. Repeated identical idempotency key -> 200 replay with same account ID
        ResponseEntity<Map> replay = register("ALPHA_USER", "alpha@example.com", idem1, auth1);
        assertEquals(HttpStatus.OK, replay.getStatusCode());
        assertEquals(accountId, replay.getBody().get("accountId"));

        // 10. Same idempotency key with different payload -> 409
        assertEquals(HttpStatus.CONFLICT,
                register("alpha_other", "alpha@example.com", idem1, auth1).getStatusCode());

        // Independently verify committed Spanner rows
        assertEquals(1L, countRows("SELECT COUNT(*) FROM Accounts", null, null));
        assertEquals(2L, countRows("SELECT COUNT(*) FROM IdentifierRegistry", null, null));
        assertEquals(1L, countRows("SELECT COUNT(*) FROM RegistrationRequests", null, null));
        assertEquals(0L, countRows(
                "SELECT COUNT(*) FROM IdentifierRegistry WHERE bucket = MOD(MOD(FARM_FINGERPRINT(@k), 1024) + 1024, 1024) AND canonical_key = @k",
                "k", "u:rolled_back_user"));
    }

    @Test
    @Order(2)
    void scenario11_hundredConcurrentRequestsSameUsernameAgainstSpannerEmulator() throws Exception {
        int totalRequests = 100;
        String targetUsername = "race_target_100";
        CountDownLatch ready = new CountDownLatch(totalRequests);
        CountDownLatch go = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(totalRequests);

        AtomicInteger status201 = new AtomicInteger();
        AtomicInteger status409 = new AtomicInteger();
        AtomicInteger status503 = new AtomicInteger();
        AtomicInteger otherFailures = new AtomicInteger();

        try {
            List<Future<?>> futures = new ArrayList<>();
            for (int i = 0; i < totalRequests; i++) {
                final int idx = i;
                final String email = "racer-" + idx + "@example.com";
                final String auth = issueToken(email);
                final String idemKey = UUID.randomUUID().toString();
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    try {
                        go.await();
                        ResponseEntity<Map> resp = register(targetUsername, email, idemKey, auth);
                        if (resp.getStatusCode() == HttpStatus.CREATED) {
                            status201.incrementAndGet();
                        } else if (resp.getStatusCode() == HttpStatus.CONFLICT) {
                            status409.incrementAndGet();
                        } else if (resp.getStatusCode() == HttpStatus.SERVICE_UNAVAILABLE) {
                            status503.incrementAndGet();
                        } else {
                            otherFailures.incrementAndGet();
                        }
                    } catch (Exception ex) {
                        otherFailures.incrementAndGet();
                    }
                }));
            }
            ready.await();
            go.countDown();
            for (Future<?> f : futures) {
                f.get();
            }
        } finally {
            pool.shutdownNow();
        }

        // Independently query Spanner for ground-truth committed rows.
        long committedUsernameRows = countRows(
                "SELECT COUNT(*) FROM IdentifierRegistry WHERE canonical_key = @k",
                "k", "u:" + targetUsername);
        long totalAccountsAfterRace = countRows("SELECT COUNT(*) FROM Accounts", null, null);
        long totalIdentifiersAfterRace = countRows("SELECT COUNT(*) FROM IdentifierRegistry", null, null);

        System.out.printf("[Spanner Emulator] 100-request race: 201=%d 409=%d 503=%d other=%d | Spanner committed_username_rows=%d total_accounts=%d total_identifiers=%d%n",
                status201.get(), status409.get(), status503.get(), otherFailures.get(),
                committedUsernameRows, totalAccountsAfterRace, totalIdentifiersAfterRace);

        assertTrue(status201.get() <= 1, "At most one request may commit 201 Created.");
        assertEquals(1L, committedUsernameRows, "Exactly one row should exist for u:" + targetUsername);
        assertEquals(0, otherFailures.get(), "No unexpected HTTP/client failures allowed.");
        assertEquals(2L, totalAccountsAfterRace, "1 from Order(1) + 1 from race.");
        assertEquals(4L, totalIdentifiersAfterRace, "2 from Order(1) + 2 from race.");
    }

    private static boolean isTcpPortOpen(String hostPort, int timeoutMs) {
        String[] parts = hostPort.split(":");
        if (parts.length != 2) {
            return false;
        }
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(parts[0], Integer.parseInt(parts[1])), timeoutMs);
            return true;
        } catch (IOException | NumberFormatException ex) {
            return false;
        }
    }
}
