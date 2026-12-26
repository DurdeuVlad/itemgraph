package com.itemgraph.ingest;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Tells whether ItemGraph already recorded an event that GriefLogger logged as well.
 *
 * <p>Beside GriefLogger both mods see every chest move, drop and block change. Counting both would
 * double each amount, and drops could no longer be linked to pickups. Two rules decide:
 * <ol>
 *   <li>An item movement falls into a capture session: a server run in which ItemGraph recorded.</li>
 *   <li>For movements before sessions were stored (schema 26), and always for blocks, chat, commands
 *       and logins, ItemGraph's own record of the same action, player and subject at the same time
 *       has to exist. ItemGraph does not record all of those, and before 1.0.5 it missed the
 *       blocks that survival players placed on Fabric.</li>
 * </ol>
 * GriefLogger rows from any other time are the only evidence there is and are kept.
 *
 * <p>Confined to the ingestion worker; {@link IngestionService} serializes direct callers.
 */
final class NativeCaptureCoverage {
    /** Both mods read the clock separately, and GriefLogger may finish a logout a moment later. */
    static final long SESSION_EDGE_MS = 5_000L;
    static final long TWIN_WINDOW_MS = 1_000L;
    /** ItemGraph dates a chest visit by its first move, GriefLogger by closing the chest. */
    private static final long LONGEST_VISIT_MS = 86_400_000L;
    /** Newest rows searched for the end of a session; restored or merged records can be out of order. */
    private static final int SESSION_END_ROWS = 1_000;
    private static final int MAX_IDS_PER_QUERY = 500;
    private static final String NATIVE = "('ITEMGRAPH_INTERNAL', 'INTERNAL')";

    /** @param text the typed chat message or command, null for every other table */
    record Event(String table, long timestampMs, String action, String playerUuid, String itemId, int amount,
                 String playerName, String world, String text) {
        Event(String table, long timestampMs, String action, String playerUuid, String itemId, int amount) {
            this(table, timestampMs, action, playerUuid, itemId, amount, null, null, null);
        }

        /** Whether the owner's settings leave this event out, so that GriefLogger does not bring it back. */
        boolean leftOutBy(com.itemgraph.recording.RecordingRules rules) {
            return switch (table) {
                case "items", "containers" -> !rules.keepsItem(playerName, playerUuid, world, namespaced(itemId))
                        || "CRAFT_ITEM".equals(action) && !rules.keepsCrafting();
                case "blocks", "sessions", "chats", "commands" ->
                        !rules.keepsEvent(action, playerName, playerUuid, world, namespaced(itemId), text);
                default -> false;
            };
        }
    }

    private record Session(long startedMs, long endedMs) {}

    private final List<Session> finishedSessions = new ArrayList<>();
    private final Map<String, List<Long>> playerNodes = new HashMap<>();
    private Map<String, List<Long>> fingerprintsByItem;
    private boolean opened;
    private long currentSessionMs;
    private long firstNativeRecordMs = Long.MAX_VALUE;

    /**
     * Opens the session of this server run. Cheap to call again.
     *
     * @param captureStartedMs start of the running capture, or 0 while ItemGraph does not record
     * @return true when this call opened it
     */
    boolean open(Connection connection, long captureStartedMs) throws SQLException {
        synchronized (connection) {
            if (opened && captureStartedMs == currentSessionMs) {
                return false;
            }
            if (captureStartedMs != 0) {
                closePreviousSession(connection, captureStartedMs);
                insertSession(connection, captureStartedMs);
            }
            loadFinishedSessions(connection, captureStartedMs);
            playerNodes.clear();
            fingerprintsByItem = null;
            firstNativeRecordMs = firstNativeRecord(connection);
            if (captureStartedMs != 0) {
                firstNativeRecordMs = Math.min(firstNativeRecordMs, captureStartedMs - SESSION_EDGE_MS);
            }
            currentSessionMs = captureStartedMs;
            opened = true;
            return true;
        }
    }

    /** Forgets everything about the closed database. */
    void reset() {
        finishedSessions.clear();
        playerNodes.clear();
        fingerprintsByItem = null;
        opened = false;
        currentSessionMs = 0;
        firstNativeRecordMs = Long.MAX_VALUE;
    }

    boolean alreadyRecorded(Connection connection, Event event) throws SQLException {
        boolean movement = event.table().equals("items") || event.table().equals("containers");
        return movement && duringSession(event.timestampMs()) || hasNativeTwin(connection, event);
    }

    private boolean duringSession(long timestampMs) {
        if (currentSessionMs != 0 && timestampMs >= currentSessionMs - SESSION_EDGE_MS) {
            return true;
        }
        for (Session session : finishedSessions) {
            if (timestampMs >= session.startedMs() - SESSION_EDGE_MS
                    && timestampMs <= session.endedMs() + SESSION_EDGE_MS) {
                return true;
            }
        }
        return false;
    }

    private boolean hasNativeTwin(Connection connection, Event event) throws SQLException {
        if (event.playerUuid() == null || event.timestampMs() < firstNativeRecordMs - TWIN_WINDOW_MS) {
            return false;
        }
        return switch (event.table()) {
            case "items", "containers" -> "CRAFT_ITEM".equals(event.action())
                    ? hasCraftTwin(connection, event) : hasMovementTwin(connection, event);
            case "blocks", "sessions", "chats", "commands" -> hasAuditTwin(connection, event,
                    event.action() + "%", event.itemId());
            default -> false;
        };
    }

    private boolean hasMovementTwin(Connection connection, Event event) throws SQLException {
        // ItemGraph stores one sum per chest visit, GriefLogger 9 one row per stack.
        boolean container = event.table().equals("containers");
        List<String> actions = event.action().equals("DROP_ITEM")
                ? List.of("DROP_ITEM", "DROP_UNRESOLVED", "DROP_CANCELLED") : List.of(event.action());
        boolean fromPlayer = switch (event.action()) {
            case "PICKUP_ITEM" -> false;
            case "ADD_ITEM", "ADD_ITEM_ENDER" -> container;
            case "REMOVE_ITEM", "REMOVE_ITEM_ENDER" -> !container;
            default -> true;
        };
        List<Long> players = playerNodes(connection, event.playerUuid());
        List<Long> fingerprints = fingerprints(connection, event.itemId());
        if (players.isEmpty() || fingerprints.isEmpty()) {
            return false;
        }
        for (int from = 0; from < fingerprints.size(); from += MAX_IDS_PER_QUERY) {
            String ids = in(fingerprints.subList(from, Math.min(fingerprints.size(), from + MAX_IDS_PER_QUERY)));
            String sql = "SELECT 1 FROM ig_observations o WHERE o." + (fromPlayer ? "node_id" : "target_node_id")
                    + " IN " + in(players) + " AND o.fingerprint_id IN " + ids
                    + " AND o.timestamp_ms BETWEEN ? AND ? AND COALESCE(o.timestamp_end_ms, o.timestamp_ms) >= ?"
                    + " AND o.amount " + (container ? ">=" : "=") + " ? AND o.source_type IN " + NATIVE + " AND o.action_type IN "
                    + actions.stream().collect(Collectors.joining("', '", "('", "')")) + " LIMIT 1";
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.setLong(1, event.timestampMs() - (container ? LONGEST_VISIT_MS : TWIN_WINDOW_MS));
                statement.setLong(2, event.timestampMs() + TWIN_WINDOW_MS);
                statement.setLong(3, event.timestampMs() - TWIN_WINDOW_MS);
                statement.setInt(4, event.amount());
                if (exists(statement)) {
                    return true;
                }
            }
        }
        return false;
    }

    private boolean hasCraftTwin(Connection connection, Event event) throws SQLException {
        List<Long> players = playerNodes(connection, event.playerUuid());
        if (!players.isEmpty()) {
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT 1 FROM ig_item_transformations t"
                            + " JOIN ig_item_fingerprints f ON f.id = t.result_fingerprint_id"
                            + " WHERE t.player_node_id IN " + in(players)
                            + " AND t.timestamp_ms BETWEEN ? AND ? AND f.item_id = ? LIMIT 1")) {
                statement.setLong(1, event.timestampMs() - TWIN_WINDOW_MS);
                statement.setLong(2, event.timestampMs() + TWIN_WINDOW_MS);
                statement.setString(3, namespaced(event.itemId()));
                if (exists(statement)) {
                    return true;
                }
            }
        }
        return hasAuditTwin(connection, event, "%OUTPUT_UNRESOLVED", event.itemId());
    }

    private static boolean hasAuditTwin(Connection connection, Event event, String typePattern,
                                        String subject) throws SQLException {
        String sql = "SELECT 1 FROM ig_audit_events WHERE player_uuid = ? AND timestamp_ms BETWEEN ? AND ?"
                + " AND event_type LIKE ? AND source_type IN " + NATIVE
                + (subject == null ? "" : " AND (subject_id IS NULL OR subject_id = ?)") + " LIMIT 1";
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, event.playerUuid());
            statement.setLong(2, event.timestampMs() - TWIN_WINDOW_MS);
            statement.setLong(3, event.timestampMs() + TWIN_WINDOW_MS);
            statement.setString(4, typePattern);
            if (subject != null) {
                statement.setString(5, namespaced(subject));
            }
            return exists(statement);
        }
    }

    private List<Long> playerNodes(Connection connection, String uuid) throws SQLException {
        List<Long> known = playerNodes.get(uuid);
        if (known == null) {
            known = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT id FROM ig_nodes WHERE node_type = 'PLAYER' AND owner_uuid = ?")) {
                statement.setString(1, uuid);
                try (ResultSet rows = statement.executeQuery()) {
                    while (rows.next()) known.add(rows.getLong(1));
                }
            }
            playerNodes.put(uuid, known);
        }
        return known;
    }

    /** One item has many fingerprints, and the two mods can disagree on the one of a renamed item. */
    private List<Long> fingerprints(Connection connection, String itemId) throws SQLException {
        if (itemId == null) {
            return List.of();
        }
        if (fingerprintsByItem == null) {
            Map<String, List<Long>> loaded = new HashMap<>();
            try (Statement statement = connection.createStatement();
                 ResultSet rows = statement.executeQuery("SELECT id, item_id FROM ig_item_fingerprints")) {
                while (rows.next()) {
                    loaded.computeIfAbsent(rows.getString(2), ignored -> new ArrayList<>()).add(rows.getLong(1));
                }
            }
            fingerprintsByItem = loaded;
        }
        return fingerprintsByItem.getOrDefault(namespaced(itemId), List.of());
    }

    /** The last session ended with the last event ItemGraph stored, also after a crash. */
    private static void closePreviousSession(Connection connection, long nextStartMs) throws SQLException {
        long previousStart = queryLong(connection,
                "SELECT MAX(started_at_ms) FROM ig_capture_sessions WHERE ended_at_ms IS NULL");
        if (previousStart == 0 || previousStart == nextStartMs) {
            return;
        }
        long end = previousStart;
        for (String table : List.of("ig_observations", "ig_audit_events")) {
            String time = table.equals("ig_observations") ? "COALESCE(timestamp_end_ms, timestamp_ms)" : "timestamp_ms";
            end = Math.max(end, queryLong(connection, "SELECT MAX(recent.t) FROM (SELECT " + time + " AS t FROM "
                    + table + " WHERE source_type IN " + NATIVE + " AND " + time + " < " + nextStartMs
                    + " ORDER BY id DESC LIMIT " + SESSION_END_ROWS + ") recent"));
        }
        try (PreparedStatement statement = connection.prepareStatement(
                "UPDATE ig_capture_sessions SET ended_at_ms = ? WHERE started_at_ms = ?")) {
            statement.setLong(1, end);
            statement.setLong(2, previousStart);
            statement.executeUpdate();
        }
    }

    private static void insertSession(Connection connection, long startedMs) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "INSERT OR IGNORE INTO ig_capture_sessions (started_at_ms) VALUES (?)")) {
            statement.setLong(1, startedMs);
            statement.executeUpdate();
        }
    }

    private void loadFinishedSessions(Connection connection, long currentStartMs) throws SQLException {
        finishedSessions.clear();
        try (Statement statement = connection.createStatement();
             ResultSet rows = statement.executeQuery("SELECT started_at_ms, COALESCE(ended_at_ms, started_at_ms)"
                     + " FROM ig_capture_sessions WHERE started_at_ms <> " + currentStartMs)) {
            while (rows.next()) {
                finishedSessions.add(new Session(rows.getLong(1), rows.getLong(2)));
            }
        }
    }

    private static long firstNativeRecord(Connection connection) throws SQLException {
        long first = Long.MAX_VALUE;
        for (String table : List.of("ig_observations", "ig_audit_events")) {
            long value = queryLong(connection, "SELECT timestamp_ms FROM " + table + " WHERE source_type IN "
                    + NATIVE + " ORDER BY id ASC LIMIT 1");
            if (value != 0) first = Math.min(first, value);
        }
        return first;
    }

    private static String namespaced(String id) {
        return id == null || id.indexOf(':') >= 0 ? id : "minecraft:" + id;
    }

    private static String in(List<Long> ids) {
        return ids.stream().map(String::valueOf).collect(Collectors.joining(",", "(", ")"));
    }

    private static boolean exists(PreparedStatement statement) throws SQLException {
        try (ResultSet rows = statement.executeQuery()) {
            return rows.next();
        }
    }

    private static long queryLong(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement(); ResultSet rows = statement.executeQuery(sql)) {
            return rows.next() ? rows.getLong(1) : 0;
        }
    }
}
