package com.itemgraph.canon;

import com.itemgraph.db.DatabaseDialect;
import com.itemgraph.ingest.InternalObservationService;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/**
 * Remembers which items a recorded item carries inside, once per different item. Every movement of a
 * filled shulker box is therefore also found by what is in the box, without extra movement records.
 * The table is derived from the item's own components, so older items are filled in after an update.
 */
public final class FingerprintContents {
    private FingerprintContents() { }

    static void persist(Connection connection, long fingerprintId, CanonicalItem item) throws SQLException {
        var service = InternalObservationService.getInstance();
        if (item.contents().isEmpty() || !service.recordingRules().keepsItemContents()
                || hasContents(connection, fingerprintId)) {
            return;
        }
        String insert = DatabaseDialect.fromConnection(connection) == DatabaseDialect.SQLITE
                ? "INSERT OR IGNORE" : "INSERT IGNORE";
        List<long[]> rows = new ArrayList<>();
        for (ItemContent content : item.contents()) {
            if (service.recordingRules().keepsItem(null, null, null, content.item().itemId())) {
                rows.add(new long[] {service.getOrCreateFingerprint(connection, content.item()), content.count()});
            }
        }
        try (PreparedStatement statement = connection.prepareStatement(insert + " INTO ig_fingerprint_contents "
                + "(fingerprint_id, content_fingerprint_id, amount) VALUES (?, ?, ?)")) {
            for (long[] row : rows) {
                statement.setLong(1, fingerprintId);
                statement.setLong(2, row[0]);
                statement.setLong(3, row[1]);
                statement.addBatch();
            }
            statement.executeBatch();
        }
    }

    private static boolean hasContents(Connection connection, long fingerprintId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT 1 FROM ig_fingerprint_contents WHERE fingerprint_id = ? LIMIT 1")) {
            statement.setLong(1, fingerprintId);
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next();
            }
        }
    }

    /**
     * Fills in the contents of items recorded before this table existed, at most {@code limit} per call.
     *
     * @return the highest fingerprint id looked at, or -1 when nothing is left after {@code afterId}
     */
    public static long backfill(Connection connection, long afterId, int limit) throws SQLException {
        record Stored(long id, String component, String value) { }
        List<Stored> holders = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT c.fingerprint_id, c.component_id, c.canonical_value FROM ig_fingerprint_components c
                WHERE c.component_id IN (?, ?) AND c.canonical_value <> '[]' AND c.fingerprint_id > ?
                  AND NOT EXISTS (SELECT 1 FROM ig_fingerprint_contents h WHERE h.fingerprint_id = c.fingerprint_id)
                ORDER BY c.fingerprint_id LIMIT ?
                """)) {
            statement.setString(1, ItemContents.COMPONENT_IDS.get(0));
            statement.setString(2, ItemContents.COMPONENT_IDS.get(1));
            statement.setLong(3, afterId);
            statement.setInt(4, limit);
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) holders.add(new Stored(rows.getLong(1), rows.getString(2), rows.getString(3)));
            }
        }
        for (Stored holder : holders) {
            persist(connection, holder.id(), new CanonicalItem(null, null, null, null, null, null, null,
                    ItemContents.fromStored(holder.component(), holder.value())));
        }
        return holders.isEmpty() ? -1 : holders.get(holders.size() - 1).id();
    }
}
