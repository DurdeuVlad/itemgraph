package com.itemgraph.recording;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/** The stored list of what the settings left out and since when, table {@code ig_recording_changes}. */
public final class RecordingHistory {
    /** Shown as the author when the rules differ at server start, because someone edited the file. */
    public static final String CONFIG_FILE = "config file";

    private static volatile boolean gaps;

    /** @param rules {@link RecordingRules#describe()}, empty when everything is recorded */
    public record Change(long changedAtMs, String changedBy, String rules) {}

    private RecordingHistory() {}

    /** Whether the settings leave something out now or did so since this database exists. */
    public static boolean hasGaps() {
        return gaps;
    }

    /** Stores the rules if they differ from the last stored ones. Worker thread only. */
    public static void store(Connection connection, long changedAtMs, String changedBy, String rules) throws SQLException {
        synchronized (connection) {
            List<Change> last = latest(connection, 1);
            String before = last.isEmpty() ? "" : last.getFirst().rules();
            if (!before.equals(rules)) {
                // Two changes in the same millisecond keep their order.
                long time = last.isEmpty() ? changedAtMs : Math.max(changedAtMs, last.getFirst().changedAtMs() + 1);
                try (PreparedStatement statement = connection.prepareStatement(
                        "INSERT INTO ig_recording_changes (changed_at_ms, changed_by, rules) VALUES (?, ?, ?)")) {
                    statement.setLong(1, time);
                    statement.setString(2, changedBy);
                    statement.setString(3, rules);
                    statement.executeUpdate();
                }
            }
            gaps = !last.isEmpty() || !rules.isEmpty();
        }
    }

    /** Newest first. */
    public static List<Change> latest(Connection connection, int limit) throws SQLException {
        List<Change> changes = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT changed_at_ms, changed_by, rules FROM ig_recording_changes ORDER BY changed_at_ms DESC LIMIT ?")) {
            statement.setInt(1, limit);
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    changes.add(new Change(rows.getLong(1), rows.getString(2), rows.getString(3)));
                }
            }
        }
        return changes;
    }
}
