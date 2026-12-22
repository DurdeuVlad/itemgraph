package com.itemgraph.db.migration;

import com.itemgraph.db.DatabaseDialect;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;

/**
 * Stores where an event happened when no container or ground position says so. A player's node keeps
 * the place where that player was first seen, so it can never stand in for the place of an event.
 */
public final class V25__EventPlaces implements SchemaMigration {
    @Override
    public int getVersion() {
        return 25;
    }

    @Override
    public String getDescription() {
        return "Record the place of events that only involve a player";
    }

    @Override
    public void apply(Connection connection) throws SQLException {
        apply(connection, DatabaseDialect.fromConnection(connection));
    }

    @Override
    public void apply(Connection connection, DatabaseDialect dialect) throws SQLException {
        for (String table : List.of("ig_observations", "ig_item_transformations")) {
            addColumn(connection, dialect, table, "event_level_id", "VARCHAR(191)");
            addColumn(connection, dialect, table, "event_x", "DOUBLE");
            addColumn(connection, dialect, table, "event_y", "DOUBLE");
            addColumn(connection, dialect, table, "event_z", "DOUBLE");
        }
    }

    private static void addColumn(Connection connection, DatabaseDialect dialect, String table,
                                  String column, String type) throws SQLException {
        if (MigrationSchema.hasColumn(connection, dialect, table, column)) {
            return;
        }
        try (Statement statement = connection.createStatement()) {
            statement.execute("ALTER TABLE " + table + " ADD COLUMN " + column + " " + type);
        }
    }
}
