package com.g13.ftdms.security;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.junit.jupiter.api.Assertions.*;

class TokenBlacklistTest {
    @Test
    void persistsAcrossDatabaseReopenAndExpires(@TempDir Path dir) {
        String url = "jdbc:h2:file:" + dir.resolve("sessions") + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE";
        var source = new DriverManagerDataSource(url, "sa", "");
        var schema = new ResourceDatabasePopulator(new ClassPathResource("db/schema-h2.sql"));
        schema.execute(source);
        Clock now = Clock.fixed(Instant.EPOCH, ZoneOffset.UTC);
        var first = new TokenBlacklist(new JdbcTemplate(source), now);
        String token = "test.payload.signature";
        first.revoke(token, 5000);
        first.revoke(token, 5000);
        first.revoke("test.old.signature", 0);

        // DriverManagerDataSource closes each connection. Reopen the file with a new datasource.
        var reopened = new DriverManagerDataSource(url, "sa", "");
        schema.execute(reopened);
        var jdbc = new JdbcTemplate(reopened);
        assertTrue(jdbc.queryForObject("SELECT token_hash FROM revoked_token", String.class)
                .matches("[0-9a-f]{64}"));
        var second = new TokenBlacklist(jdbc, now);
        assertTrue(second.isRevoked(token));
        assertFalse(second.isRevoked("test.other.signature"));
        var later = new TokenBlacklist(jdbc, Clock.fixed(Instant.ofEpochMilli(5000), ZoneOffset.UTC));
        assertFalse(later.isRevoked(token));
        later.purgeExpired();
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM revoked_token", Integer.class));
    }
}
