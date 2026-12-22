package io.meridian.settlement.persistence;

import jakarta.annotation.PostConstruct;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Connection;
import java.util.HexFormat;
import java.util.List;

@Component
public class SchemaMigrator {
    private static final List<String> MIGRATIONS = List.of(
            "V001__operational_ledger.sql",
            "V002__fees_reserves_and_batches.sql",
            "V003__payouts_disputes_and_reconciliation.sql",
            "V004__outbox_and_kafka.sql");
    private final DataSource dataSource;

    public SchemaMigrator(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    @PostConstruct
    public void migrate() throws Exception {
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try {
                try (var statement = connection.createStatement()) {
                    statement.execute("SELECT pg_advisory_xact_lock(721064384)");
                    statement.execute("""
                            CREATE TABLE IF NOT EXISTS schema_migration (
                                version VARCHAR(100) PRIMARY KEY,
                                checksum CHAR(64) NOT NULL,
                                applied_at TIMESTAMPTZ NOT NULL DEFAULT now()
                            )
                            """);
                }
                verifyHistory(connection);
                for (String name : MIGRATIONS) apply(connection, name);
                connection.commit();
            } catch (Exception failure) {
                connection.rollback();
                throw failure;
            }
        }
    }

    private void verifyHistory(Connection connection) throws Exception {
        try (var statement = connection.createStatement();
             var rows = statement.executeQuery("SELECT version FROM schema_migration ORDER BY version")) {
            int index = 0;
            while (rows.next()) {
                if (index >= MIGRATIONS.size() || !MIGRATIONS.get(index).equals(rows.getString(1))) {
                    throw new IllegalStateException("Unexpected migration history at " + rows.getString(1));
                }
                index++;
            }
        }
    }

    private void apply(Connection connection, String name) throws Exception {
        byte[] source;
        try (var input = new ClassPathResource("db/migration/" + name).getInputStream()) {
            source = input.readAllBytes();
        }
        String checksum = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(source));
        try (var find = connection.prepareStatement("SELECT checksum FROM schema_migration WHERE version=?")) {
            find.setString(1, name);
            try (var rows = find.executeQuery()) {
                if (rows.next()) {
                    if (!checksum.equals(rows.getString(1))) {
                        throw new IllegalStateException("Applied migration changed: " + name);
                    }
                    return;
                }
            }
        }
        try (var statement = connection.createStatement()) {
            statement.execute(new String(source, StandardCharsets.UTF_8));
        }
        try (var insert = connection.prepareStatement("INSERT INTO schema_migration(version,checksum) VALUES (?,?)")) {
            insert.setString(1, name);
            insert.setString(2, checksum);
            insert.executeUpdate();
        }
    }
}
