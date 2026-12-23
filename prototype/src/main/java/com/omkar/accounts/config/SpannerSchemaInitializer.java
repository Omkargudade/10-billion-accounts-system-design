package com.omkar.accounts.config;

import com.google.cloud.spanner.DatabaseAdminClient;
import com.google.cloud.spanner.DatabaseNotFoundException;
import com.google.cloud.spanner.InstanceAdminClient;
import com.google.cloud.spanner.InstanceConfigId;
import com.google.cloud.spanner.InstanceId;
import com.google.cloud.spanner.InstanceInfo;
import com.google.cloud.spanner.InstanceNotFoundException;
import com.google.cloud.spanner.Spanner;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.Resource;
import org.springframework.core.io.ResourceLoader;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ExecutionException;

/**
 * Idempotently creates the Spanner instance, database, and schema tables
 * BEFORE {@link com.google.cloud.spanner.DatabaseClient} is created when running
 * against the local Spanner Emulator ({@code app.spanner.auto-init=true} and a
 * loopback {@code app.spanner.emulator-host}).
 */
public final class SpannerSchemaInitializer {

    private static final Logger log = LoggerFactory.getLogger(SpannerSchemaInitializer.class);

    private SpannerSchemaInitializer() {
    }

    /**
     * Provisions the local emulator instance, database, and schema if auto-init is enabled
     * and the configured endpoint points to a local loopback Spanner Emulator host.
     */
    public static void initializeIfLocalEmulator(
            Spanner spanner,
            AppProperties.Spanner cfg,
            ResourceLoader resourceLoader
    ) {
        if (!cfg.isAutoInit()) {
            log.info("Spanner auto-init disabled; skipping schema creation.");
            return;
        }
        if (!isLocalEmulatorHost(cfg.getEmulatorHost())) {
            log.warn("Spanner auto-init skipped: automatic provisioning is restricted to the local Spanner Emulator (emulatorHost='{}').",
                    cfg.getEmulatorHost());
            return;
        }
        ensureInstanceAndDatabase(spanner, cfg, resourceLoader);
    }

    public static boolean isLocalEmulatorHost(String emulatorHost) {
        if (emulatorHost == null || emulatorHost.isBlank()) {
            return false;
        }
        String candidate = emulatorHost.trim();
        // Reject userinfo, query strings, fragments, backslashes, or embedded whitespace.
        if (candidate.contains("@") || candidate.contains("?") || candidate.contains("#")
                || candidate.contains("\\") || candidate.chars().anyMatch(Character::isWhitespace)) {
            return false;
        }
        int schemeIdx = candidate.indexOf("://");
        if (schemeIdx >= 0) {
            String scheme = candidate.substring(0, schemeIdx).toLowerCase();
            if (!"http".equals(scheme) && !"https".equals(scheme)) {
                return false;
            }
            candidate = candidate.substring(schemeIdx + 3);
        }
        int slashIdx = candidate.indexOf('/');
        if (slashIdx >= 0) {
            // Allow only an empty trailing slash after host:port, reject arbitrary path segments.
            if (slashIdx < candidate.length() - 1) {
                return false;
            }
            candidate = candidate.substring(0, slashIdx);
        }
        String hostOnly;
        String portPart = null;
        if (candidate.startsWith("[")) {
            int closeBracket = candidate.indexOf(']');
            if (closeBracket < 0) {
                return false;
            }
            hostOnly = candidate.substring(1, closeBracket);
            String remainder = candidate.substring(closeBracket + 1);
            if (!remainder.isEmpty()) {
                if (!remainder.startsWith(":")) {
                    return false;
                }
                portPart = remainder.substring(1);
            }
        } else {
            int colonIdx = candidate.indexOf(':');
            if (colonIdx >= 0) {
                // Reject unbracketed IPv6 or extra colons.
                if (candidate.indexOf(':', colonIdx + 1) >= 0) {
                    return false;
                }
                hostOnly = candidate.substring(0, colonIdx);
                portPart = candidate.substring(colonIdx + 1);
            } else {
                hostOnly = candidate;
            }
        }
        if (portPart != null) {
            if (portPart.isEmpty() || !portPart.chars().allMatch(Character::isDigit)) {
                return false;
            }
            try {
                int port = Integer.parseInt(portPart);
                if (port < 1 || port > 65535) {
                    return false;
                }
            } catch (NumberFormatException ex) {
                return false;
            }
        }
        return "localhost".equalsIgnoreCase(hostOnly)
                || "127.0.0.1".equals(hostOnly)
                || "::1".equals(hostOnly);
    }

    public static void ensureInstanceAndDatabase(Spanner spanner, AppProperties.Spanner cfg, ResourceLoader resourceLoader) {
        if (!isLocalEmulatorHost(cfg.getEmulatorHost())) {
            throw new IllegalStateException(
                    "Refusing to auto-provision Spanner resources on non-local host: " + cfg.getEmulatorHost());
        }
        InstanceAdminClient instanceAdmin = spanner.getInstanceAdminClient();
        DatabaseAdminClient dbAdmin = spanner.getDatabaseAdminClient();

        InstanceId instanceId = InstanceId.of(cfg.getProjectId(), cfg.getInstanceId());
        try {
            instanceAdmin.getInstance(cfg.getInstanceId());
            log.info("Spanner instance '{}' already exists.", cfg.getInstanceId());
        } catch (InstanceNotFoundException ex) {
            log.info("Creating Spanner instance '{}' on emulator...", cfg.getInstanceId());
            InstanceInfo info = InstanceInfo.newBuilder(instanceId)
                    .setInstanceConfigId(InstanceConfigId.of(cfg.getProjectId(), "emulator-config"))
                    .setDisplayName("Local Accounts Prototype")
                    .setNodeCount(1)
                    .build();
            await(instanceAdmin.createInstance(info));
            log.info("Created Spanner instance '{}'.", cfg.getInstanceId());
        }

        try {
            dbAdmin.getDatabase(cfg.getInstanceId(), cfg.getDatabaseId());
            log.info("Spanner database '{}' already exists.", cfg.getDatabaseId());
        } catch (DatabaseNotFoundException ex) {
            List<String> ddl = loadDdlStatements(resourceLoader, cfg.getSchemaResource());
            log.info("Creating Spanner database '{}' with {} DDL statements...", cfg.getDatabaseId(), ddl.size());
            await(dbAdmin.createDatabase(cfg.getInstanceId(), cfg.getDatabaseId(), ddl));
            log.info("Created Spanner database '{}' and initialized schema.", cfg.getDatabaseId());
        }
    }

    public static List<String> loadDdlStatements(ResourceLoader resourceLoader, String location) {
        Resource resource = resourceLoader.getResource(location);
        try {
            String raw = resource.getContentAsString(StandardCharsets.UTF_8);
            // Strip single-line SQL comments before splitting on semicolons.
            String withoutComments = Arrays.stream(raw.split("\\R"))
                    .filter(line -> !line.trim().startsWith("--"))
                    .reduce("", (a, b) -> a + "\n" + b);
            return Arrays.stream(withoutComments.split(";"))
                    .map(String::trim)
                    .filter(stmt -> !stmt.isEmpty())
                    .toList();
        } catch (IOException e) {
            throw new IllegalStateException("Failed to load Spanner schema DDL from " + location, e);
        }
    }

    private static <T> void await(com.google.api.gax.longrunning.OperationFuture<T, ?> future) {
        try {
            future.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while initializing Spanner schema.", e);
        } catch (ExecutionException e) {
            throw new IllegalStateException("Failed while initializing Spanner schema.", e.getCause());
        }
    }
}
