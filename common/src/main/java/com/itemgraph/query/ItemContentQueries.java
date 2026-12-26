package com.itemgraph.query;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/** Reads what shulker boxes, bundles and other holders carry inside ({@code ig_fingerprint_contents}). */
final class ItemContentQueries {
    private static final int SHOWN_KINDS = 3;

    /** The fingerprints of every item that holds the item bound to the one parameter. */
    static final String HOLDERS_OF_ITEM =
            "(SELECT held.fingerprint_id FROM ig_fingerprint_contents held WHERE held.content_fingerprint_id = ?)";

    private ItemContentQueries() { }

    /** A short text such as {@code 64x diamond, 1x 'Old Reliable', +2 more} for every id that holds items. */
    static Map<Long, String> describe(Connection conn, Collection<Long> fingerprintIds) throws SQLException {
        List<Long> ids = new ArrayList<>(new LinkedHashSet<>(fingerprintIds));
        if (ids.isEmpty()) return Map.of();
        Map<Long, List<String>> shown = new LinkedHashMap<>();
        Map<Long, Integer> kinds = new HashMap<>();
        // Named items first: they are what an admin looks for.
        try (PreparedStatement statement = conn.prepareStatement("""
                SELECT held.fingerprint_id, held.amount, inside.item_id, inside.custom_name
                FROM ig_fingerprint_contents held
                JOIN ig_item_fingerprints inside ON inside.id = held.content_fingerprint_id
                WHERE held.fingerprint_id IN (%s)
                ORDER BY CASE WHEN inside.custom_name IS NULL THEN 1 ELSE 0 END, held.amount DESC, inside.id
                """.formatted(String.join(",", java.util.Collections.nCopies(ids.size(), "?"))))) {
            for (int i = 0; i < ids.size(); i++) statement.setLong(i + 1, ids.get(i));
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    long id = rows.getLong(1);
                    kinds.merge(id, 1, Integer::sum);
                    List<String> texts = shown.computeIfAbsent(id, ignored -> new ArrayList<>());
                    if (texts.size() < SHOWN_KINDS) {
                        texts.add(rows.getInt(2) + "x " + QueryFormatter.shortName(
                                new FingerprintRef(0, rows.getString(3), rows.getString(4), null)));
                    }
                }
            }
        }
        Map<Long, String> described = new HashMap<>();
        shown.forEach((id, texts) -> described.put(id, String.join(", ", texts)
                + (kinds.get(id) > texts.size() ? ", +" + (kinds.get(id) - texts.size()) + " more" : "")));
        return described;
    }

    static FingerprintRef withContents(Connection conn, FingerprintRef item) throws SQLException {
        return item == null ? null : item.withContents(describe(conn, List.of(item.id())).get(item.id()));
    }

    static List<FingerprintRef> withContents(Connection conn, List<FingerprintRef> items) throws SQLException {
        Map<Long, String> contents = describe(conn, items.stream().map(FingerprintRef::id).toList());
        return items.stream().map(item -> item.withContents(contents.get(item.id()))).toList();
    }

    static List<ObservationDetail> observationsWithContents(Connection conn, List<ObservationDetail> observations)
            throws SQLException {
        Map<Long, String> contents = describe(conn, observations.stream().map(ObservationDetail::fingerprint)
                .filter(java.util.Objects::nonNull).map(FingerprintRef::id).toList());
        if (contents.isEmpty()) return observations;
        return observations.stream().map(observation -> observation.fingerprint() == null ? observation
                : observation.withFingerprint(observation.fingerprint()
                        .withContents(contents.get(observation.fingerprint().id())))).toList();
    }

    static List<TraceHop> hopsWithContents(Connection conn, List<TraceHop> hops) throws SQLException {
        Map<Long, String> contents = describe(conn, hops.stream().map(TraceHop::item)
                .filter(java.util.Objects::nonNull).map(FingerprintRef::id).toList());
        if (contents.isEmpty()) return hops;
        return hops.stream().map(hop -> hop.item() == null ? hop
                : hop.withItem(hop.item().withContents(contents.get(hop.item().id())))).toList();
    }

    /** Rewrites movements of holders as movements of the item inside them. */
    static List<TraceHop> asContentHops(Connection conn, FingerprintRef content, List<TraceHop> holderHops)
            throws SQLException {
        if (holderHops.isEmpty()) return holderHops;
        List<Long> holders = holderHops.stream().map(hop -> hop.item().id()).distinct().toList();
        Map<Long, Integer> amounts = new HashMap<>();
        try (PreparedStatement statement = conn.prepareStatement("""
                SELECT fingerprint_id, amount FROM ig_fingerprint_contents
                WHERE content_fingerprint_id = ? AND fingerprint_id IN (%s)
                """.formatted(String.join(",", java.util.Collections.nCopies(holders.size(), "?"))))) {
            statement.setLong(1, content.id());
            for (int i = 0; i < holders.size(); i++) statement.setLong(i + 2, holders.get(i));
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) amounts.put(rows.getLong(1), rows.getInt(2));
            }
        }
        return holderHops.stream().map(hop -> hop.insideOf(content, amounts.get(hop.item().id()))).toList();
    }
}
