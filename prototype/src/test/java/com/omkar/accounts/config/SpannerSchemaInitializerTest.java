package com.omkar.accounts.config;

import com.google.cloud.spanner.Database;
import com.google.cloud.spanner.DatabaseAdminClient;
import com.google.cloud.spanner.Instance;
import com.google.cloud.spanner.InstanceAdminClient;
import com.google.cloud.spanner.Spanner;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.DefaultResourceLoader;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class SpannerSchemaInitializerTest {

    @Test
    void loadsExactlyThreeCreateTableStatementsFromSchemaSql() {
        List<String> statements = SpannerSchemaInitializer.loadDdlStatements(
                new DefaultResourceLoader(), "classpath:schema.sql");

        assertEquals(3, statements.size(), "Expected Accounts, IdentifierRegistry, and RegistrationRequests DDL.");
        assertTrue(statements.get(0).startsWith("CREATE TABLE Accounts"));
        assertTrue(statements.get(1).startsWith("CREATE TABLE IdentifierRegistry"));
        assertTrue(statements.get(1).contains("FARM_FINGERPRINT(canonical_key)"));
        assertTrue(statements.get(2).startsWith("CREATE TABLE RegistrationRequests"));
    }

    @Test
    void restrictsAutoProvisioningToLoopbackEmulatorHosts() {
        assertTrue(SpannerSchemaInitializer.isLocalEmulatorHost("localhost:9010"));
        assertTrue(SpannerSchemaInitializer.isLocalEmulatorHost("http://localhost:9010"));
        assertTrue(SpannerSchemaInitializer.isLocalEmulatorHost("127.0.0.1:9010"));
        assertTrue(SpannerSchemaInitializer.isLocalEmulatorHost("[::1]:9010"));
        assertTrue(SpannerSchemaInitializer.isLocalEmulatorHost("http://localhost:9010/"));
        assertFalse(SpannerSchemaInitializer.isLocalEmulatorHost(null));
        assertFalse(SpannerSchemaInitializer.isLocalEmulatorHost("   "));
        assertFalse(SpannerSchemaInitializer.isLocalEmulatorHost("spanner.googleapis.com:443"));
        assertFalse(SpannerSchemaInitializer.isLocalEmulatorHost("prod-spanner.example.com:9010"));
        assertFalse(SpannerSchemaInitializer.isLocalEmulatorHost("localhost:9010@evil.com"));
        assertFalse(SpannerSchemaInitializer.isLocalEmulatorHost("http://localhost@evil.com:9010"));
        assertFalse(SpannerSchemaInitializer.isLocalEmulatorHost("localhost:9010?x=1"));
        assertFalse(SpannerSchemaInitializer.isLocalEmulatorHost("localhost:9010#frag"));
        assertFalse(SpannerSchemaInitializer.isLocalEmulatorHost("localhost:9010/path"));
        assertFalse(SpannerSchemaInitializer.isLocalEmulatorHost("127.0.0.1:notaport"));
        assertFalse(SpannerSchemaInitializer.isLocalEmulatorHost("localhost:99999"));
        assertFalse(SpannerSchemaInitializer.isLocalEmulatorHost("localhost:0"));
        assertFalse(SpannerSchemaInitializer.isLocalEmulatorHost("ftp://localhost:9010"));
        assertFalse(SpannerSchemaInitializer.isLocalEmulatorHost("[::1:9010"));
        assertFalse(new AppProperties().getAuth().isDevTokenEnabled(),
                "Test-only dev token auth must be disabled by default.");
    }

    @Test
    void skipsProvisioningWhenAutoInitDisabledOrNonLocalHost() {
        Spanner spanner = mock(Spanner.class);
        DefaultResourceLoader loader = new DefaultResourceLoader();

        AppProperties.Spanner disabledCfg = new AppProperties.Spanner();
        disabledCfg.setAutoInit(false);
        disabledCfg.setEmulatorHost("localhost:9010");
        SpannerSchemaInitializer.initializeIfLocalEmulator(spanner, disabledCfg, loader);

        AppProperties.Spanner remoteCfg = new AppProperties.Spanner();
        remoteCfg.setAutoInit(true);
        remoteCfg.setEmulatorHost("spanner.googleapis.com:443");
        SpannerSchemaInitializer.initializeIfLocalEmulator(spanner, remoteCfg, loader);

        AppProperties.Spanner blankHostCfg = new AppProperties.Spanner();
        blankHostCfg.setAutoInit(true);
        blankHostCfg.setEmulatorHost("");
        SpannerSchemaInitializer.initializeIfLocalEmulator(spanner, blankHostCfg, loader);

        verifyNoInteractions(spanner);
        assertThrows(IllegalStateException.class,
                () -> SpannerSchemaInitializer.ensureInstanceAndDatabase(spanner, remoteCfg, loader));
    }

    @Test
    void initializeIfLocalEmulatorIsIdempotentWhenResourcesAlreadyExist() {
        Spanner spanner = mock(Spanner.class);
        InstanceAdminClient instanceAdmin = mock(InstanceAdminClient.class);
        DatabaseAdminClient dbAdmin = mock(DatabaseAdminClient.class);
        when(spanner.getInstanceAdminClient()).thenReturn(instanceAdmin);
        when(spanner.getDatabaseAdminClient()).thenReturn(dbAdmin);
        when(instanceAdmin.getInstance("test-instance")).thenReturn(mock(Instance.class));
        when(dbAdmin.getDatabase("test-instance", "accounts-db")).thenReturn(mock(Database.class));

        AppProperties.Spanner cfg = new AppProperties.Spanner();
        cfg.setAutoInit(true);
        cfg.setEmulatorHost("localhost:9010");
        cfg.setInstanceId("test-instance");
        cfg.setDatabaseId("accounts-db");
        DefaultResourceLoader loader = new DefaultResourceLoader();

        SpannerSchemaInitializer.initializeIfLocalEmulator(spanner, cfg, loader);
        SpannerSchemaInitializer.initializeIfLocalEmulator(spanner, cfg, loader);

        verify(instanceAdmin, never()).createInstance(org.mockito.ArgumentMatchers.any());
        verify(dbAdmin, never()).createDatabase(
                org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyList());
    }
}
