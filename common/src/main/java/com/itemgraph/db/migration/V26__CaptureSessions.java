package com.itemgraph.db.migration;

import com.itemgraph.db.DatabaseDialect;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;

/** Records when ItemGraph itself was recording, so a second mod's copy of the same events can be left out. */
public final class V26__CaptureSessions implements SchemaMigration {
    @Override
    public int getVersion() {
        return 26;
    }

    @Override
    public String getDescription() {
        return "Record the times during which ItemGraph captured events itself";
    }

    @Override
    public void apply(Connection connection) throws SQLException {
        apply(connection, DatabaseDialect.fromConnection(connection));
    }

    @Override
    public void apply(Connection connection, DatabaseDialect dialect) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            // ended_at_ms stays NULL until the next start finds the last event of the session.
            statement.execute("""
                    CREATE TABLE IF NOT EXISTS ig_capture_sessions (
                        started_at_ms BIGINT NOT NULL PRIMARY KEY,
                        ended_at_ms BIGINT
                    )
                    """);
        }
    }
}
