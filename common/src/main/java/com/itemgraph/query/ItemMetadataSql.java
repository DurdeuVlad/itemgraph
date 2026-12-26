package com.itemgraph.query;

import com.itemgraph.audit.TransformationEvidence;
import com.itemgraph.canon.ItemCanonicalizer;

import java.util.List;

/** SQL predicate builder for exact matches against ItemGraph's normalized fingerprint index. */
public final class ItemMetadataSql {
    private ItemMetadataSql() {}

    public static void append(StringBuilder sql, List<Object> args,
                       List<ItemMetadataPredicate> predicates,
                       String fingerprintIdExpression,
                       String itemIdExpression,
                       String fingerprintHashExpression) {
        for (ItemMetadataPredicate predicate : predicates) {
            sql.append(" AND ");
            appendPredicate(sql, args, predicate, fingerprintIdExpression,
                    itemIdExpression, fingerprintHashExpression);
        }
    }

    /**
     * Keeps rows whose item matches, and rows whose item carries a matching item inside. The conditions on the
     * item inside are only decided for items with a complete metadata index, so nothing inside is ever a "maybe".
     */
    static void appendItemOrContents(StringBuilder sql, List<Object> args, List<ItemMetadataPredicate> predicates,
                                     List<String> itemIds) {
        if (predicates.isEmpty() && itemIds.isEmpty()) {
            return;
        }
        sql.append(" AND ((1 = 1");
        appendItemIds(sql, args, itemIds, "f.item_id");
        append(sql, args, predicates, "f.id", "f.item_id", "f.fingerprint_hash");
        sql.append(") OR f.id IN (SELECT held.fingerprint_id FROM ig_fingerprint_contents held"
                + " JOIN ig_item_fingerprints inside ON inside.id = held.content_fingerprint_id WHERE 1 = 1");
        appendItemIds(sql, args, itemIds, "inside.item_id");
        append(sql, args, predicates, "inside.id", "inside.item_id", "inside.fingerprint_hash");
        if (predicates.stream().anyMatch(predicate -> predicate.kind() != ItemMetadataPredicate.Kind.ITEM_ID
                && predicate.kind() != ItemMetadataPredicate.Kind.FINGERPRINT)) {
            sql.append(" AND inside.component_index_state = 'COMPLETE'");
        }
        sql.append("))");
    }

    private static void appendItemIds(StringBuilder sql, List<Object> args, List<String> itemIds, String column) {
        if (itemIds.isEmpty()) {
            return;
        }
        sql.append(" AND LOWER(").append(column).append(") IN (")
                .append(String.join(", ", java.util.Collections.nCopies(itemIds.size(), "?"))).append(')');
        itemIds.forEach(id -> args.add(id.toLowerCase(java.util.Locale.ROOT)));
    }

    public static void appendEither(StringBuilder sql, List<Object> args,
                             List<ItemMetadataPredicate> predicates,
                             String leftFingerprintId, String leftItemId, String leftFingerprintHash,
                             String rightFingerprintId, String rightItemId, String rightFingerprintHash) {
        if (predicates.isEmpty()) {
            return;
        }
        sql.append(" AND ((1 = 1");
        append(sql, args, predicates, leftFingerprintId, leftItemId, leftFingerprintHash);
        sql.append(") OR (1 = 1");
        append(sql, args, predicates, rightFingerprintId, rightItemId, rightFingerprintHash);
        sql.append("))");
    }

    private static void appendPredicate(StringBuilder sql, List<Object> args,
                                        ItemMetadataPredicate predicate,
                                        String fingerprintIdExpression,
                                        String itemIdExpression,
                                        String fingerprintHashExpression) {
        switch (predicate.kind()) {
            case ITEM_ID -> {
                sql.append(itemIdExpression).append(" = ?");
                args.add(predicate.value());
            }
            case FINGERPRINT -> {
                sql.append(fingerprintHashExpression).append(" = ?");
                args.add(predicate.value());
            }
            default -> {
                sql.append("(EXISTS (SELECT 1 FROM ig_fingerprint_components c WHERE c.fingerprint_id = ")
                        .append(fingerprintIdExpression);
                if (predicate.kind() == ItemMetadataPredicate.Kind.LORE) {
                    sql.append(" AND c.component_id LIKE ?");
                    args.add(predicate.key() + "/%");
                } else {
                    sql.append(" AND c.component_id = ?");
                    args.add(predicate.key());
                }
                String indexedValue = predicate.indexedValue();
                if (indexedValue != null) {
                    sql.append(" AND c.value_hash = ? AND c.canonical_value = ?");
                    args.add(ItemCanonicalizer.sha256Hex(indexedValue));
                    args.add(indexedValue);
                }
                sql.append(')');
                sql.append(" OR COALESCE((SELECT fpc.component_index_state FROM ig_item_fingerprints fpc "
                        + "WHERE fpc.id = " + fingerprintIdExpression + "), 'LEGACY_UNKNOWN') <> 'COMPLETE'"
                        // Loot has no source item, and "no item" never matches a detail.
                        + " AND COALESCE(" + itemIdExpression + ", '') <> '"
                        + TransformationEvidence.NON_ITEM_ENDPOINT.itemId() + "'");
                sql.append(')');
            }
        }
    }
}
