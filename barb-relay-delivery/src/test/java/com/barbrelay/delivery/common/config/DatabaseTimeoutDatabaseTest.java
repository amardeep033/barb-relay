package com.barbrelay.delivery.common.config;

import com.zaxxer.hikari.HikariDataSource;
import java.io.IOException;
import java.sql.SQLException;
import java.sql.SQLTransientConnectionException;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.support.ResourcePropertySource;
import static org.junit.jupiter.api.Assertions.*;

/** Binds the actual service properties and exercises pool and PostgreSQL timeout behavior. */
@Tag("integration")
@EnabledIfEnvironmentVariable(named = "RELAY_DB_TEST", matches = "true")
class DatabaseTimeoutDatabaseTest {
    private ApplicationContextRunner database(String... overrides) throws IOException {
        var settings = new ResourcePropertySource(new ClassPathResource("application.properties"));
        return new ApplicationContextRunner().withConfiguration(AutoConfigurations.of(DataSourceAutoConfiguration.class))
                .withInitializer(context -> context.getEnvironment().getPropertySources().addLast(
                        settings))
                .withPropertyValues("spring.datasource.url=" + System.getenv("RELAY_DB_URL"),
                        "spring.datasource.username=" + System.getenv("RELAY_DB_USER"),
                        "spring.datasource.password=" + System.getenv().getOrDefault("RELAY_DB_PASSWORD", ""))
                .withPropertyValues(overrides);
    }

    @Test void defaultsReachEveryDatabaseSession() throws Exception {
        database().run(context -> {
            var pool = context.getBean(HikariDataSource.class);
            assertEquals(3000, pool.getConnectionTimeout());
            assertEquals(10, pool.getMaximumPoolSize());
            assertEquals("3", pool.getDataSourceProperties().getProperty("connectTimeout"));
            assertEquals("15", pool.getDataSourceProperties().getProperty("socketTimeout"));
            try (var connection = pool.getConnection(); var query = connection.createStatement()) {
                try (var rows = query.executeQuery("SHOW lock_timeout")) { rows.next();assertEquals("2s", rows.getString(1)); }
                try (var rows = query.executeQuery("SHOW statement_timeout")) { rows.next();assertEquals("10s", rows.getString(1)); }
                try (var rows = query.executeQuery("SHOW idle_in_transaction_session_timeout")) { rows.next();assertEquals("15s", rows.getString(1)); }
            }
        });
    }

    @Test void slowStatementIsCancelledByPostgres() throws Exception {
        database("DB_STATEMENT_TIMEOUT_MS=200").run(context -> {
            try (var connection = context.getBean(HikariDataSource.class).getConnection(); var query = connection.createStatement()) {
                var failure = assertThrows(SQLException.class, () -> query.execute("SELECT pg_sleep(2)"));
                assertEquals("57014", failure.getSQLState());
                assertTrue(failure.getMessage().contains("statement timeout"));
                assertTrue(query.execute("SELECT 1"));
            }
        });
    }

    @Test void contendedLockFailsBeforeTheStatementLimit() throws Exception {
        database("DB_LOCK_TIMEOUT_MS=100").run(context -> {
            var pool = context.getBean(HikariDataSource.class);
            long key = UUID.randomUUID().getMostSignificantBits();
            try (var owner = pool.getConnection(); var contender = pool.getConnection();
                 var held = owner.prepareStatement("SELECT pg_advisory_xact_lock(?)");
                 var waiting = contender.prepareStatement("SELECT pg_advisory_xact_lock(?)")) {
                owner.setAutoCommit(false);
                try {
                    held.setLong(1, key);held.execute();waiting.setLong(1, key);
                    var failure = assertThrows(SQLException.class, waiting::execute);
                    assertEquals("55P03", failure.getSQLState());
                } finally { owner.rollback(); }
            }
        });
    }

    @Test void exhaustedPoolHasABoundedAcquisitionWait() throws Exception {
        database("DB_POOL_MAX_SIZE=1", "DB_POOL_CONNECTION_TIMEOUT_MS=300",
                "spring.datasource.hikari.validation-timeout=250").run(context -> {
            var pool = context.getBean(HikariDataSource.class);
            try (var held = pool.getConnection()) {
                assertFalse(held.isClosed());
                assertThrows(SQLTransientConnectionException.class, pool::getConnection);
            }
        });
    }
}
