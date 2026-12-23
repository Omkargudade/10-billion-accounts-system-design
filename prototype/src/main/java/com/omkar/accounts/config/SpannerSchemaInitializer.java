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
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.io.Resource;
import org.springframework.core.io.ResourceLoader;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ExecutionException;

/**
 * Idempotently creates the Spanner instance, database, and schema tables on startup
 * when running against the local Spanner Emulator (app.spanner.auto-init=true).
 */
@Component
public class SpannerSchemaInitializer implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(SpannerSchemaInitializer.class);

    private final Spanner spanner;
    private final AppProperties properties;
    private final ResourceLoader resourceLoader;

    public SpannerSchemaInitializer(Spanner spanner, AppProperties properties, ResourceLoader resourceLoader) {
        this.spanner = spanner;
        this.properties = properties;
        this.resourceLoader = resourceLoader;
    }

    @Override
    public void run(ApplicationArguments args) {
        AppProperties.Spanner cfg = properties.getSpanner();
        if (!cfg.isAutoInit()) {
            log.info("Spanner auto-init disabled; skipping schema creation.");
            return;
        }
        ensureInstanceAndDatabase(spanner, cfg, resourceLoader);
    }

    public static void ensureInstanceAndDatabase(Spanner spanner, AppProperties.Spanner cfg, ResourceLoader resourceLoader) {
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
