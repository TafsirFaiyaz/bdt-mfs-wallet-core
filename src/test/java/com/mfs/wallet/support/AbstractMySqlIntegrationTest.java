package com.mfs.wallet.support;

import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Shared singleton MySQL 8.0 Testcontainers base class for all real-database
 * integration and concurrency stress suites (never H2).
 */
@Testcontainers(disabledWithoutDocker = true)
public abstract class AbstractMySqlIntegrationTest {

    @SuppressWarnings("resource")
    protected static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.0")
            .withDatabaseName("mfs_wallet_test")
            .withUsername("mfs_test")
            .withPassword("mfs_test_secret")
            .withCommand(
                    "--transaction-isolation=READ-COMMITTED",
                    "--innodb-lock-wait-timeout=15",
                    "--max-connections=200",
                    "--log-bin-trust-function-creators=ON"
            );

    static {
        // Container lifecycle starts on demand inside @Testcontainers when Docker is available.
    }

    @DynamicPropertySource
    static void registerDataSourceProperties(DynamicPropertyRegistry registry) {
        if (!MYSQL.isRunning()) {
            MYSQL.start();
        }
        registry.add("spring.datasource.url", () ->
                MYSQL.getJdbcUrl() + "?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC&rewriteBatchedStatements=true");
        registry.add("spring.datasource.username", MYSQL::getUsername);
        registry.add("spring.datasource.password", MYSQL::getPassword);
        registry.add("spring.datasource.hikari.maximum-pool-size", () -> "120");
        registry.add("spring.datasource.hikari.minimum-idle", () -> "10");
        registry.add("ledger.idempotency.reaper.enabled", () -> "false");
        registry.add("ledger.reconciliation.enabled", () -> "false");
    }
}
