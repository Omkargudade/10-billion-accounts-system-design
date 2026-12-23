package com.omkar.accounts.config;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.DefaultResourceLoader;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
}
