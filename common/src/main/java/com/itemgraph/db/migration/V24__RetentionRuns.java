package com.itemgraph.db.migration;

import com.itemgraph.db.DatabaseDialect;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;

/** Records every cleanup, so an empty result is never mistaken for "nothing happened". */
public final class V24__RetentionRuns implements SchemaMigration {
    @Override
    public int getVersion() {
        return 24;
    }

    @Override
    public String getDescription() {
        return "Record requested cleanups of old evidence";
    }

    @Override
    public void apply(Connection connection) throws SQLException {
        apply(connection, DatabaseDialect.fromConnection(connection));
    }

    @Override
    public void apply(Connection connection, DatabaseDialect dialect) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            // The start time is the key: cleanups run one at a time on a single worker.
            statement.execute("""
                    CREATE TABLE IF NOT EXISTS ig_retention_runs (
                        started_at_ms BIGINT NOT NULL PRIMARY KEY,
                        cutoff_ms BIGINT NOT NULL,
                        requested_by VARCHAR(191) NOT NULL,
                        deleted_records BIGINT NOT NULL,
                        completed_at_ms BIGINT
                    )
                    """);
        }
    }
}
