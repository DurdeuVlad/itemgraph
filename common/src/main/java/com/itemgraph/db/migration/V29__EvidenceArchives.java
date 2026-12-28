package com.itemgraph.db.migration;

import com.itemgraph.db.DatabaseDialect;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;

/** Lists the archive files of old evidence and how far each move got, so a crash can be continued. */
public final class V29__EvidenceArchives implements SchemaMigration {
    @Override
    public int getVersion() {
        return 29;
    }

    @Override
    public String getDescription() {
        return "List archive files of old evidence and requested compactions";
    }

    @Override
    public void apply(Connection connection) throws SQLException {
        apply(connection, DatabaseDialect.fromConnection(connection));
    }

    @Override
    public void apply(Connection connection, DatabaseDialect dialect) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute("""
                    CREATE TABLE IF NOT EXISTS ig_evidence_archives (
                        archive_name VARCHAR(100) NOT NULL PRIMARY KEY,
                        state VARCHAR(16) NOT NULL,
                        from_ms BIGINT NOT NULL,
                        cutoff_ms BIGINT NOT NULL,
                        created_at_ms BIGINT NOT NULL,
                        requested_by VARCHAR(191) NOT NULL,
                        record_count BIGINT NOT NULL,
                        file_bytes BIGINT NOT NULL,
                        sha256 CHAR(64),
                        restored_at_ms BIGINT
                    )
                    """);
            // One row per run of the SQLite file compaction; completed_at_ms stays NULL until a start did it.
            statement.execute("""
                    CREATE TABLE IF NOT EXISTS ig_compactions (
                        requested_at_ms BIGINT NOT NULL PRIMARY KEY,
                        requested_by VARCHAR(191) NOT NULL,
                        completed_at_ms BIGINT,
                        bytes_before BIGINT,
                        bytes_after BIGINT
                    )
                    """);
        }
    }
}
