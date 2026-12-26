package com.itemgraph.db.migration;

import com.itemgraph.db.DatabaseDialect;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;

/** Remembers from when to when which events were left out, so that a gap is never read as "nothing happened". */
public final class V27__RecordingChanges implements SchemaMigration {
    @Override
    public int getVersion() {
        return 27;
    }

    @Override
    public String getDescription() {
        return "Record which events the settings left out, and since when";
    }

    @Override
    public void apply(Connection connection) throws SQLException {
        apply(connection, DatabaseDialect.fromConnection(connection));
    }

    @Override
    public void apply(Connection connection, DatabaseDialect dialect) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            // rules is empty from the moment everything is recorded again.
            statement.execute("""
                    CREATE TABLE IF NOT EXISTS ig_recording_changes (
                        changed_at_ms BIGINT NOT NULL PRIMARY KEY,
                        changed_by VARCHAR(191) NOT NULL,
                        rules TEXT NOT NULL
                    )
                    """);
        }
    }
}
