package com.itemgraph.query;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Finds the few records that can belong to a place through indexes, so a lookup at a quiet spot does not read
 * the whole history. The lookup still checks the exact place itself: these ids are only a superset.
 *
 * <p>A busy spot has more than {@value #MAX} of them. Then there is no filter, because reading the
 * history newest first fills a page there quickly.
 */
final class PlaceCandidates {
    static final int MAX = 5_000;
    /** With more records than this at the place, going through them for drops is slower than reading the newest links. */
    private static final int MAX_READ_FOR_LINKS = 50_000;

    /**
     * What makes links: only these actions are the start of one ({@code CorrelationEngine}).
     * UPPER keeps the database from reading all drops of the server through the action index.
     */
    private static final String DROPS = " AND UPPER(action_type) IN ('DROP_ITEM', 'THROW_ITEM', 'SHOOT_ITEM', 'DEATH_DROP')";

    private final Set<Long> observations;
    private final Set<Long> links;

    private PlaceCandidates(Set<Long> observations, Set<Long> links) {
        this.observations = observations;
        this.links = links;
    }

    /** Records with an end, or their own recorded place, inside the cube. */
    static PlaceCandidates near(Connection connection, String levelId, double x, double y, double z, double radius)
            throws SQLException {
        String nodes = "SELECT id FROM ig_nodes WHERE level_id = ? AND x BETWEEN ? AND ? AND y BETWEEN ? AND ? AND z BETWEEN ? AND ?";
        List<Object> box = List.of(levelId, x - radius, x + radius, y - radius, y + radius, z - radius, z + radius);
        List<Object> arguments = twice(box);
        Set<Long> links = links(connection, nodes, arguments);
        arguments.addAll(box.subList(0, 3));
        return new PlaceCandidates(ids(connection, withEnd(nodes, "")
                + " UNION ALL SELECT id FROM ig_observations WHERE event_level_id = ? AND event_x BETWEEN ? AND ?", arguments),
                links);
    }

    /** Records with an end at exactly one of the positions. */
    static PlaceCandidates at(Connection connection, String levelId, List<AuditEventQueryService.ExactPosition> positions)
            throws SQLException {
        String nodes = "SELECT id FROM ig_nodes WHERE level_id = ? AND ("
                + positions.stream().map(position -> "(x = ? AND y = ? AND z = ?)").collect(Collectors.joining(" OR ")) + ")";
        List<Object> place = new ArrayList<>(List.of(levelId));
        for (AuditEventQueryService.ExactPosition position : positions) {
            place.addAll(List.of(position.x(), position.y(), position.z()));
        }
        List<Object> arguments = twice(place);
        return new PlaceCandidates(ids(connection, withEnd(nodes, ""), arguments),
                links(connection, nodes, arguments));
    }

    void filterObservations(StringBuilder sql, String idColumn) {
        filter(sql, idColumn, observations);
    }

    /** A link's place is that of its drop, or of who dropped it. */
    void filterLinks(StringBuilder sql, String idColumn) {
        filter(sql, idColumn, links);
    }

    private static void filter(StringBuilder sql, String idColumn, Set<Long> ids) {
        if (ids != null) sql.append(" AND ").append(idColumn).append(" IN ").append(ids.isEmpty() ? "(-1)" : in(ids));
    }

    private static Set<Long> links(Connection connection, String nodes, List<Object> arguments) throws SQLException {
        String count = "SELECT COUNT(*) FROM (" + withEnd(nodes, "") + " LIMIT " + (MAX_READ_FOR_LINKS + 1) + ") records";
        try (PreparedStatement statement = connection.prepareStatement(count)) {
            for (int i = 0; i < arguments.size(); i++) statement.setObject(i + 1, arguments.get(i));
            try (ResultSet row = statement.executeQuery()) {
                if (row.next() && row.getInt(1) > MAX_READ_FOR_LINKS) return null;
            }
        }
        Set<Long> drops = ids(connection, withEnd(nodes, DROPS), arguments);
        if (drops == null || drops.isEmpty()) return drops;
        return ids(connection, "SELECT edge_id FROM ig_edge_evidence WHERE observation_id IN " + in(drops), List.of());
    }

    private static String withEnd(String nodes, String condition) {
        return "SELECT id FROM ig_observations WHERE node_id IN (" + nodes + ")" + condition
                + " UNION ALL SELECT id FROM ig_observations WHERE target_node_id IN (" + nodes + ")" + condition;
    }

    private static List<Object> twice(List<Object> arguments) {
        List<Object> both = new ArrayList<>(arguments);
        both.addAll(arguments);
        return both;
    }

    /** Null when there are more than {@value #MAX}. */
    private static Set<Long> ids(Connection connection, String sql, List<Object> arguments) throws SQLException {
        Set<Long> ids = new LinkedHashSet<>();
        try (PreparedStatement statement = connection.prepareStatement(sql + " LIMIT " + (2 * MAX + 1))) {
            for (int i = 0; i < arguments.size(); i++) statement.setObject(i + 1, arguments.get(i));
            try (ResultSet rows = statement.executeQuery()) {
                int found = 0;
                for (; rows.next(); found++) ids.add(rows.getLong(1));
                return found > 2 * MAX || ids.size() > MAX ? null : ids;
            }
        }
    }

    private static String in(Collection<Long> ids) {
        return ids.stream().map(String::valueOf).collect(Collectors.joining(",", "(", ")"));
    }
}
