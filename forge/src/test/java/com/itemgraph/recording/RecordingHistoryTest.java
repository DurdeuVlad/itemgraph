package com.itemgraph.recording;

import com.itemgraph.db.DatabaseManager;
import com.itemgraph.query.QueryFormatter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RecordingHistoryTest {
    @Test
    void onlyChangesAreStoredAndEmptyResultsPointToThem(@TempDir Path directory) throws Exception {
        DatabaseManager database = DatabaseManager.getInstance();
        database.initialize(directory.resolve("itemgraph.db"));
        try {
            var connection = database.getConnection();
            RecordingHistory.store(connection, 1_000, RecordingHistory.CONFIG_FILE, "");
            assertFalse(RecordingHistory.hasGaps());
            assertTrue(RecordingHistory.latest(connection, 10).isEmpty());
            assertEquals(2, QueryFormatter.formatAuditEvents(List.of(), "x").size());

            RecordingHistory.store(connection, 2_000, "Admin", "off: chat");
            RecordingHistory.store(connection, 3_000, RecordingHistory.CONFIG_FILE, "off: chat");
            RecordingHistory.store(connection, 2_000, "Admin", "");

            assertEquals(List.of(new RecordingHistory.Change(2_001, "Admin", ""),
                    new RecordingHistory.Change(2_000, "Admin", "off: chat")), RecordingHistory.latest(connection, 10));
            assertTrue(RecordingHistory.hasGaps(), "the gap of the past stays");
            assertTrue(String.join(" ", QueryFormatter.formatAuditEvents(List.of(), "x")).contains("/ig status"));
            assertTrue(QueryFormatter.traceNoSuchTarget("Alice").contains("/ig status"));
        } finally {
            database.getConnection().createStatement().execute("DELETE FROM ig_recording_changes");
            RecordingHistory.store(database.getConnection(), 1, "test", "");
            database.close();
        }
    }
}
