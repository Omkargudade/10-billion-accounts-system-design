package com.omkar.accounts.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app")
public class AppProperties {

    private Spanner spanner = new Spanner();
    private Auth auth = new Auth();
    private RateLimit rateLimit = new RateLimit();

    public Spanner getSpanner() {
        return spanner;
    }

    public void setSpanner(Spanner spanner) {
        this.spanner = spanner;
    }

    public Auth getAuth() {
        return auth;
    }

    public void setAuth(Auth auth) {
        this.auth = auth;
    }

    public RateLimit getRateLimit() {
        return rateLimit;
    }

    public void setRateLimit(RateLimit rateLimit) {
        this.rateLimit = rateLimit;
    }

    public static class Spanner {
        private String emulatorHost = "localhost:9010";
        private String projectId = "local-test-project";
        private String instanceId = "test-instance";
        private String databaseId = "accounts-db";
        private boolean autoInit = true;
        private int minSessions = 10;
        private int maxSessions = 100;
        private int maxIdleSessions = 10;
        private long acquireSessionTimeoutMs = 5000;
        private long rpcTimeoutMs = 10000;
        private long transactionTimeoutMs = 20000;
        private String schemaResource = "classpath:schema.sql";
        private long idempotencyTtlHours = 24;

        public String getEmulatorHost() {
            return emulatorHost;
        }

        public void setEmulatorHost(String emulatorHost) {
            this.emulatorHost = emulatorHost;
        }

        public String getProjectId() {
            return projectId;
        }

        public void setProjectId(String projectId) {
            this.projectId = projectId;
        }

        public String getInstanceId() {
            return instanceId;
        }

        public void setInstanceId(String instanceId) {
            this.instanceId = instanceId;
        }

        public String getDatabaseId() {
            return databaseId;
        }

        public void setDatabaseId(String databaseId) {
            this.databaseId = databaseId;
        }

        public boolean isAutoInit() {
            return autoInit;
        }

        public void setAutoInit(boolean autoInit) {
            this.autoInit = autoInit;
        }

        public int getMinSessions() {
            return minSessions;
        }

        public void setMinSessions(int minSessions) {
            this.minSessions = minSessions;
        }

        public int getMaxSessions() {
            return maxSessions;
        }

        public void setMaxSessions(int maxSessions) {
            this.maxSessions = maxSessions;
        }

        public int getMaxIdleSessions() {
            return maxIdleSessions;
        }

        public void setMaxIdleSessions(int maxIdleSessions) {
            this.maxIdleSessions = maxIdleSessions;
        }

        public long getAcquireSessionTimeoutMs() {
            return acquireSessionTimeoutMs;
        }

        public void setAcquireSessionTimeoutMs(long acquireSessionTimeoutMs) {
            this.acquireSessionTimeoutMs = acquireSessionTimeoutMs;
        }

        public long getRpcTimeoutMs() {
            return rpcTimeoutMs;
        }

        public void setRpcTimeoutMs(long rpcTimeoutMs) {
            this.rpcTimeoutMs = rpcTimeoutMs;
        }

        public long getTransactionTimeoutMs() {
            return transactionTimeoutMs;
        }

        public void setTransactionTimeoutMs(long transactionTimeoutMs) {
            this.transactionTimeoutMs = transactionTimeoutMs;
        }

        public String getSchemaResource() {
            return schemaResource;
        }

        public void setSchemaResource(String schemaResource) {
            this.schemaResource = schemaResource;
        }

        public long getIdempotencyTtlHours() {
            return idempotencyTtlHours;
        }

        public void setIdempotencyTtlHours(long idempotencyTtlHours) {
            this.idempotencyTtlHours = idempotencyTtlHours;
        }
    }

    public static class Auth {
        private boolean devTokenEnabled = false;
        private String devHmacSecret = "";
        private long sessionTtlHours = 24;

        public boolean isDevTokenEnabled() {
            return devTokenEnabled;
        }

        public void setDevTokenEnabled(boolean devTokenEnabled) {
            this.devTokenEnabled = devTokenEnabled;
        }

        public String getDevHmacSecret() {
            return devHmacSecret;
        }

        public void setDevHmacSecret(String devHmacSecret) {
            this.devHmacSecret = devHmacSecret;
        }

        public long getSessionTtlHours() {
            return sessionTtlHours;
        }

        public void setSessionTtlHours(long sessionTtlHours) {
            this.sessionTtlHours = sessionTtlHours;
        }
    }

    public static class RateLimit {
        private boolean enabled = true;
        private double requestsPerSecond = 200;
        private double burstCapacity = 250;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public double getRequestsPerSecond() {
            return requestsPerSecond;
        }

        public void setRequestsPerSecond(double requestsPerSecond) {
            this.requestsPerSecond = requestsPerSecond;
        }

        public double getBurstCapacity() {
            return burstCapacity;
        }

        public void setBurstCapacity(double burstCapacity) {
            this.burstCapacity = burstCapacity;
        }
    }
}
