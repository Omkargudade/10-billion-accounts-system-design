package com.omkar.accounts.config;

import com.google.api.gax.retrying.RetrySettings;
import com.google.cloud.NoCredentials;
import com.google.cloud.spanner.DatabaseClient;
import com.google.cloud.spanner.DatabaseId;
import com.google.cloud.spanner.SessionPoolOptions;
import com.google.cloud.spanner.Spanner;
import com.google.cloud.spanner.SpannerOptions;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ResourceLoader;

import java.time.Duration;

/**
 * Configures the official Google Cloud Spanner Java client against the local Spanner Emulator
 * (or a real Spanner instance if emulatorHost is left blank in another environment).
 *
 * Explicit bounded session pool and RPC retry timeouts are set here rather than relying on
 * long client-library defaults, matching ../design-document.md Section 7.
 */
@Configuration
public class SpannerConfig {

    private static final Logger log = LoggerFactory.getLogger(SpannerConfig.class);

    @Bean(destroyMethod = "close")
    public Spanner spanner(AppProperties properties) {
        AppProperties.Spanner cfg = properties.getSpanner();

        SessionPoolOptions poolOptions = SessionPoolOptions.newBuilder()
                .setMinSessions(cfg.getMinSessions())
                .setMaxSessions(cfg.getMaxSessions())
                .setMaxIdleSessions(cfg.getMaxIdleSessions())
                .setFailIfPoolExhausted()
                .build();

        Duration rpcTimeout = Duration.ofMillis(cfg.getRpcTimeoutMs());
        RetrySettings boundedRetry = RetrySettings.newBuilder()
                .setInitialRpcTimeoutDuration(rpcTimeout)
                .setMaxRpcTimeoutDuration(rpcTimeout)
                .setTotalTimeoutDuration(Duration.ofMillis(cfg.getTransactionTimeoutMs()))
                .setInitialRetryDelayDuration(Duration.ofMillis(25))
                .setRetryDelayMultiplier(1.5)
                .setMaxRetryDelayDuration(Duration.ofMillis(500))
                .build();

        SpannerOptions.Builder builder = SpannerOptions.newBuilder()
                .setProjectId(cfg.getProjectId())
                .setSessionPoolOption(poolOptions);

        builder.getSpannerStubSettingsBuilder()
                .executeSqlSettings()
                .setRetrySettings(boundedRetry);
        builder.getSpannerStubSettingsBuilder()
                .commitSettings()
                .setRetrySettings(boundedRetry);

        if (cfg.getEmulatorHost() != null && !cfg.getEmulatorHost().isBlank()) {
            log.info("Configuring Spanner client for LOCAL EMULATOR at host={} project={} instance={} db={}",
                    cfg.getEmulatorHost(), cfg.getProjectId(), cfg.getInstanceId(), cfg.getDatabaseId());
            builder.setEmulatorHost(cfg.getEmulatorHost())
                    .setCredentials(NoCredentials.getInstance());
        } else {
            log.info("Configuring Spanner client for non-emulator endpoint project={} instance={} db={}",
                    cfg.getProjectId(), cfg.getInstanceId(), cfg.getDatabaseId());
        }

        return builder.build().getService();
    }

    @Bean
    public DatabaseId databaseId(AppProperties properties) {
        AppProperties.Spanner cfg = properties.getSpanner();
        return DatabaseId.of(cfg.getProjectId(), cfg.getInstanceId(), cfg.getDatabaseId());
    }

    @Bean
    public DatabaseClient databaseClient(
            Spanner spanner,
            DatabaseId databaseId,
            AppProperties properties,
            ResourceLoader resourceLoader
    ) {
        // Ensure the local emulator instance, database, and schema exist BEFORE creating DatabaseClient,
        // so google-cloud-spanner's multiplexed session initialization never caches a startup NOT_FOUND error.
        SpannerSchemaInitializer.initializeIfLocalEmulator(spanner, properties.getSpanner(), resourceLoader);
        return spanner.getDatabaseClient(databaseId);
    }
}
