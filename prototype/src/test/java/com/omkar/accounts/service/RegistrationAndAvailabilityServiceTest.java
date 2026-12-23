package com.omkar.accounts.service;

import com.omkar.accounts.config.AppProperties;
import com.omkar.accounts.dto.AvailabilityResponse;
import com.omkar.accounts.dto.RegisterResponse;
import com.omkar.accounts.exception.IdempotencyKeyMismatchException;
import com.omkar.accounts.exception.IdentifierConflictException;
import com.omkar.accounts.exception.InvalidInputException;
import com.omkar.accounts.exception.UnauthorizedSessionException;
import com.omkar.accounts.support.InMemoryAccountStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Unit/service tests covering all 11 required scenarios against {@link InMemoryAccountStore}.
 * For real Google Spanner Emulator verification, see {@code SpannerEmulatorIntegrationTest}.
 */
class RegistrationAndAvailabilityServiceTest {

    private InMemoryAccountStore store;
    private SignupSessionService sessionService;
    private AvailabilityService availabilityService;
    private RegistrationService registrationService;

    @BeforeEach
    void setUp() {
        AppProperties properties = new AppProperties();
        properties.getAuth().setDevTokenEnabled(true);
        store = new InMemoryAccountStore();
        sessionService = new SignupSessionService(properties);
        availabilityService = new AvailabilityService(store, sessionService);
        registrationService = new RegistrationService(store, sessionService, properties);
    }

    private String bearerFor(String email) {
        return "Bearer " + sessionService.issueDevSessionToken(email);
    }

    @Test
    void scenario01_availableUsername() {
        AvailabilityResponse resp = availabilityService.checkUsername("alice_01");
        assertEquals("AVAILABLE", resp.status());
        assertFalse(resp.reservation());
    }

    @Test
    void scenario02_existingUsername() {
        String email = "alice@example.com";
        registrationService.register("alice_01", email, UUID.randomUUID().toString(), bearerFor(email));

        AvailabilityResponse resp = availabilityService.checkUsername("alice_01");
        assertEquals("TAKEN", resp.status());
        assertFalse(resp.reservation());
    }

    @Test
    void scenario03_successfulRegistrationAndEmailAvailabilityRequiresVerifiedSession() {
        String email = "alice@example.com";
        String auth = bearerFor(email);

        assertEquals("AVAILABLE", availabilityService.checkEmail(email, auth).status());
        // Session bound to a different email must be rejected.
        assertThrows(UnauthorizedSessionException.class,
                () -> availabilityService.checkEmail("other@example.com", auth));

        RegisterResponse created = registrationService.register("alice", email, UUID.randomUUID().toString(), auth);
        assertEquals("REGISTERED", created.status());
        assertFalse(created.replayed());
        assertEquals("TAKEN", availabilityService.checkEmail(email, auth).status());
        assertEquals(1, store.countAccounts());
        assertEquals(2, store.countIdentifiers());
        assertEquals(1, store.countReceipts());
    }

    @Test
    void scenario04_duplicateUsernameRejected() {
        registrationService.register("alice", "alice@example.com", UUID.randomUUID().toString(), bearerFor("alice@example.com"));

        assertThrows(IdentifierConflictException.class, () ->
                registrationService.register("alice", "bob@example.com", UUID.randomUUID().toString(), bearerFor("bob@example.com")));
        assertEquals(1, store.countAccounts());
        assertEquals(2, store.countIdentifiers());
        assertEquals(1, store.countReceipts());
    }

    @Test
    void scenario05_duplicateEmailRejected() {
        registrationService.register("alice", "shared@example.com", UUID.randomUUID().toString(), bearerFor("shared@example.com"));

        assertThrows(IdentifierConflictException.class, () ->
                registrationService.register("bob", "shared@EXAMPLE.COM", UUID.randomUUID().toString(), bearerFor("shared@example.com")));
        assertEquals(1, store.countAccounts());
        assertEquals(2, store.countIdentifiers());
        assertEquals(1, store.countReceipts());
    }

    @Test
    void scenario06_caseInsensitiveUsernameUniqueness() {
        registrationService.register("Alice_One", "alice@example.com", UUID.randomUUID().toString(), bearerFor("alice@example.com"));

        assertEquals("TAKEN", availabilityService.checkUsername("alice_one").status());
        assertEquals("TAKEN", availabilityService.checkUsername("ALICE_ONE").status());
        assertThrows(IdentifierConflictException.class, () ->
                registrationService.register("aLiCe_oNe", "second@example.com", UUID.randomUUID().toString(), bearerFor("second@example.com")));
    }

    @Test
    void scenario07_invalidInputRejected() {
        assertThrows(InvalidInputException.class, () -> availabilityService.checkUsername("a!"));
        assertThrows(InvalidInputException.class, () ->
                registrationService.register("ab", "alice@example.com", UUID.randomUUID().toString(), bearerFor("alice@example.com")));
        assertThrows(InvalidInputException.class, () ->
                registrationService.register("alice", "not-an-email", UUID.randomUUID().toString(), bearerFor("alice@example.com")));
        assertThrows(InvalidInputException.class, () ->
                registrationService.register("alice", "alice@example.com", "bad", bearerFor("alice@example.com")));
    }

    @Test
    void scenario08_atomicRollbackWhenEmailAlreadyTakenLeavesNewUsernameAvailable() {
        registrationService.register("first_user", "taken@example.com", UUID.randomUUID().toString(), bearerFor("taken@example.com"));

        // Attempt to claim a brand-new username with an already-taken email.
        assertThrows(IdentifierConflictException.class, () ->
                registrationService.register("fresh_username", "taken@example.com", UUID.randomUUID().toString(), bearerFor("taken@example.com")));

        // Verify complete rollback: no partial account row, no leaked username claim, no extra receipt.
        assertEquals("AVAILABLE", availabilityService.checkUsername("fresh_username").status());
        assertEquals(1, store.countAccounts());
        assertEquals(2, store.countIdentifiers());
        assertEquals(1, store.countReceipts());
    }

    @Test
    void scenario09_repeatedIdenticalIdempotencyRequestReplaysOriginalAccountId() {
        String email = "alice@example.com";
        String auth = bearerFor(email);
        String idemKey = UUID.randomUUID().toString();

        RegisterResponse first = registrationService.register("alice", email, idemKey, auth);
        RegisterResponse second = registrationService.register("ALICE", "alice@EXAMPLE.COM", idemKey, auth);

        assertFalse(first.replayed());
        assertTrue(second.replayed());
        assertEquals(first.accountId(), second.accountId());
        assertEquals(1, store.countAccounts());
        assertEquals(2, store.countIdentifiers());
        assertEquals(1, store.countReceipts());
    }

    @Test
    void scenario10_sameIdempotencyKeyWithDifferentPayloadRejected() {
        String email = "alice@example.com";
        String auth = bearerFor(email);
        String idemKey = UUID.randomUUID().toString();

        registrationService.register("alice", email, idemKey, auth);

        assertThrows(IdempotencyKeyMismatchException.class, () ->
                registrationService.register("alice_different", email, idemKey, auth));
        assertEquals(1, store.countAccounts());
        assertEquals(2, store.countIdentifiers());
        assertEquals(1, store.countReceipts());
    }

    @Test
    void scenario11_hundredConcurrentRequestsForSameUsernameCommitExactlyOneAccount() throws Exception {
        int threads = 100;
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(threads);

        AtomicInteger successes = new AtomicInteger();
        AtomicInteger conflicts = new AtomicInteger();
        AtomicInteger failures = new AtomicInteger();
        List<String> createdAccountIds = Collections.synchronizedList(new ArrayList<>());

        try {
            List<Future<?>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                final int idx = i;
                futures.add(executor.submit(() -> {
                    String email = "synthetic-user-" + idx + "@example.com";
                    String auth = bearerFor(email);
                    String idemKey = UUID.randomUUID().toString();
                    ready.countDown();
                    try {
                        start.await();
                        RegisterResponse response = registrationService.register("hot_username", email, idemKey, auth);
                        successes.incrementAndGet();
                        createdAccountIds.add(response.accountId());
                    } catch (IdentifierConflictException ex) {
                        conflicts.incrementAndGet();
                    } catch (Exception ex) {
                        failures.incrementAndGet();
                    }
                }));
            }

            ready.await();
            start.countDown();
            for (Future<?> f : futures) {
                f.get();
            }
        } finally {
            executor.shutdownNow();
        }

        System.out.printf("[InMemory Double] 100-thread race: succeeded=%d rejected_409=%d failed=%d dbAccounts=%d dbIdentifiers=%d dbReceipts=%d%n",
                successes.get(), conflicts.get(), failures.get(),
                store.countAccounts(), store.countIdentifiers(), store.countReceipts());

        assertEquals(1, successes.get(), "Exactly one concurrent registration should commit.");
        assertEquals(99, conflicts.get(), "The other 99 contenders should receive IdentifierConflictException.");
        assertEquals(0, failures.get(), "No unexpected failures expected.");
        assertEquals(1, createdAccountIds.size());
        assertEquals(1, store.countAccounts(), "Store must contain exactly 1 account row.");
        assertEquals(2, store.countIdentifiers(), "Store must contain exactly 2 identifier rows (1 username + 1 email).");
        assertEquals(1, store.countReceipts(), "Store must contain exactly 1 idempotency receipt.");
    }
}
