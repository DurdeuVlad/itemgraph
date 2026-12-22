package com.itemgraph.query;

/**
 * SQL for where an event happened. The place recorded with the event wins, then the first endpoint
 * that has a place of its own (container, ground, armor stand).
 *
 * <p>A PLAYER node holds the place where that player was first seen, not where the event happened.
 * It is used only to keep records from before schema 25 findable; {@link #knownSql} is 0 for them,
 * and callers must then show no place at all.
 */
final class EventPlace {
    private EventPlace() {}

    /**
     * @param column   {@code level_id}, {@code x}, {@code y} or {@code z}
     * @param recorded alias of the table with the {@code event_*} columns, or null when it has none
     * @param nodes    aliases of joined {@code ig_nodes} rows, in order of preference
     */
    static String sql(String column, String recorded, String... nodes) {
        StringBuilder sql = new StringBuilder("(CASE");
        if (recorded != null) {
            sql.append(" WHEN ").append(recorded).append(".event_x IS NOT NULL THEN ")
                    .append(recorded).append(".event_").append(column);
        }
        for (String node : nodes) {
            sql.append(" WHEN ").append(hasOwnPlace(node)).append(" THEN ").append(node).append('.').append(column);
        }
        sql.append(" ELSE COALESCE(");
        for (String node : nodes) {
            sql.append(node).append('.').append(column).append(", ");
        }
        return sql.append("NULL) END)").toString();
    }

    /** 1 when {@link #sql} is the real place of the event, otherwise 0. */
    static String knownSql(String recorded, String... nodes) {
        StringBuilder sql = new StringBuilder("(CASE");
        if (recorded != null) {
            sql.append(" WHEN ").append(recorded).append(".event_x IS NOT NULL THEN 1");
        }
        for (String node : nodes) {
            sql.append(" WHEN ").append(hasOwnPlace(node)).append(" THEN 1");
        }
        return sql.append(" ELSE 0 END)").toString();
    }

    private static String hasOwnPlace(String node) {
        return node + ".x IS NOT NULL AND " + node + ".node_type <> 'PLAYER'";
    }
}
