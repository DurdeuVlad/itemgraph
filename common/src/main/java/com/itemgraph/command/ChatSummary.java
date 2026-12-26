package com.itemgraph.command;

import com.itemgraph.audit.EventTaxonomy.EvidenceClass;
import com.itemgraph.i18n.ItemGraphLanguage;
import com.itemgraph.query.AuditEventDetail;
import com.itemgraph.query.FingerprintRef;
import com.itemgraph.query.NodeRef;
import com.itemgraph.query.QueryFormatter;
import com.itemgraph.query.TraceHop;
import com.itemgraph.query.TraceResult;
import com.itemgraph.query.UnifiedEvidenceDetail;

import java.util.Locale;

/**
 * One short, readable chat line per result for players. The full record stays in the hover
 * text, one click away, and in the console. Anything that was not directly observed says so
 * in the line itself.
 */
final class ChatSummary {
    private ChatSummary() {}

    private static final String NO_ITEM = com.itemgraph.audit.TransformationEvidence.NON_ITEM_ENDPOINT.itemId();
    private static final java.util.regex.Pattern CHANGE = java.util.regex.Pattern.compile(
            "^\\[TRANSFORMATION (\\S+) (<-|->) ");

    /** Written last into the details by the lookup, see UnifiedEvidenceQueryService. */
    private static final java.util.regex.Pattern HOLDING = java.util.regex.Pattern.compile(" holding=\\[(.*)]$",
            java.util.regex.Pattern.DOTALL);

    static String of(TraceHop hop, boolean showItem, long nowMs) {
        var change = CHANGE.matcher(hop.detail() == null ? "" : hop.detail());
        if (hop.source() == TraceHop.Source.TRANSFORMATION && change.find()) {
            // The hop carries the item on the other side of the change. Loot and the like have none.
            if (hop.item() != null && NO_ITEM.equals(hop.item().itemId())) {
                return text("chat.changed", "{0}: {1}, {2} {3}x{4}", ago(hop.timestampMs(), nowMs),
                        place(hop.origin()), action(change.group(1)), String.valueOf(hop.amount()),
                        tag(hop.evidenceClass(), null));
            }
            return change.group(2).equals("<-")
                    ? text("chat.changed_from", "{0}: {1}, {2} from {3}x {4}{5}", ago(hop.timestampMs(), nowMs),
                            place(hop.origin()), action(change.group(1)), String.valueOf(hop.amount()),
                            item(hop.item()), tag(hop.evidenceClass(), null))
                    : text("chat.changed_into", "{0}: {1}, {2} into {3}x {4}{5}", ago(hop.timestampMs(), nowMs),
                            place(hop.origin()), action(change.group(1)), String.valueOf(hop.amount()),
                            item(hop.item()), tag(hop.evidenceClass(), null));
        }
        String item = hop.containedIn() != null
                ? " " + (showItem ? item(hop.item()) + " " : "")
                        + text("chat.inside", "inside {0}", item(hop.containedIn()))
                : showItem ? " " + item(hop.item()) + holding(hop.item() == null ? null : hop.item().contents()) : "";
        return text("chat.trace_row", "{0}: {1} -> {2}, {3}x{4}{5}", ago(hop.timestampMs(), nowMs),
                place(hop.origin()), place(hop.destination()), String.valueOf(hop.amount()), item,
                hop.kind() == TraceHop.Kind.OBSERVED && hop.detail() != null
                        && hop.detail().contains("[source group ambiguous #") ? tag("AMBIGUOUS")
                        : tag(hop.evidenceClass(), hop.kind() == TraceHop.Kind.INFERRED ? hop.confidence() : null));
    }

    static String of(UnifiedEvidenceDetail row, long nowMs) {
        String quantity = row.quantity() == null || row.quantity() == 0 ? "" : " " + row.quantity() + "x";
        var inside = HOLDING.matcher(row.detail() == null ? "" : row.detail());
        return row(row.timestampMs(), nowMs, row.playerName(), row.actionType(), quantity, row.subjectId(),
                inside.find() ? holding(inside.group(1)) : "",
                row.x(), row.y(), row.z(), tag(row.evidenceClass()));
    }

    static String of(AuditEventDetail event, String evidenceClass, long nowMs) {
        return row(event.timestampMs(), nowMs, event.playerName(), event.eventType(), "", event.subjectId(), "",
                event.x(), event.y(), event.z(), tag(evidenceClass));
    }

    static String traceHeader(TraceResult result) {
        return text("chat.trace_header", "[ItemGraph] Trail of {0}, oldest first:", clean(result.fingerprint() == null
                ? result.targetDescription()
                : item(result.fingerprint()) + holding(result.fingerprint().contents())));
    }

    /** @param radius searched blocks around the player, or null when the search was not local */
    static String lookupHeader(Double radius, boolean withoutChatAndCommands) {
        if (radius != null) {
            String blocks = new java.math.BigDecimal(radius.toString()).stripTrailingZeros().toPlainString();
            return withoutChatAndCommands
                    ? text("chat.lookup_header_around",
                            "[ItemGraph] Within {0} blocks, no chat or commands:", blocks)
                    : text("chat.lookup_header_near", "[ItemGraph] Within {0} blocks, newest first:", blocks);
        }
        return text("chat.lookup_header", "[ItemGraph] Results (hover here for the full query):");
    }

    static String legend() {
        return text("chat.legend", "Lines without a tag were directly observed. Hover for details, click for evidence.");
    }

    /** The command that opens the evidence behind a unified row, or null when there is none. */
    static String commandFor(String evidenceId) {
        return evidenceId != null && evidenceId.matches("observation#[0-9]{1,19}")
                ? "/ig event " + evidenceId.substring("observation#".length()) : null;
    }

    static String commandFor(TraceHop hop) {
        return switch (hop.source()) {
            case OBSERVATION -> "/ig event " + hop.refId();
            case INFERRED_EDGE -> "/ig explain " + hop.refId();
            case TRANSFORMATION -> null;
        };
    }

    private static String row(long timestampMs, long nowMs, String actor, String action, String quantity,
                              String subject, String holding, Double x, Double y, Double z, String tag) {
        String where = x == null || y == null || z == null ? ""
                : " " + text("chat.at", "at {0} {1} {2}", block(x), block(y), block(z));
        return text("chat.lookup_row", "{0}: {1}{2}{3}{4}{5}", ago(timestampMs, nowMs),
                (actor == null || actor.isBlank() || actor.equals("unknown") || actor.startsWith("unknown holder (") // The tag already says so.
                        ? "" : clean(actor) + ", ") + action(action), quantity,
                subject == null || subject.isBlank() ? "" : " " + clean(change(subject)) + holding, where, tag);
    }

    /** {@code REMOVE_ITEM} reads as {@code remove item}; IDs stay recognisable for filters. */
    static String action(String action) {
        return action == null ? "?" : action.toLowerCase(Locale.ROOT).replace('_', ' ');
    }

    static String ago(long timestampMs, long nowMs) {
        long seconds = Math.max(0, (nowMs - timestampMs) / 1000);
        if (seconds < 60) return text("chat.seconds_ago", "{0}s ago", String.valueOf(seconds));
        if (seconds < 3_600) return text("chat.minutes_ago", "{0}m ago", String.valueOf(seconds / 60));
        if (seconds < 86_400) {
            return text("chat.hours_ago", "{0}h {1}m ago", String.valueOf(seconds / 3_600),
                    String.valueOf(seconds % 3_600 / 60));
        }
        return text("chat.days_ago", "{0}d {1}h ago", String.valueOf(seconds / 86_400),
                String.valueOf(seconds % 86_400 / 3_600));
    }

    static String place(NodeRef node) {
        if (node == null || node.nodeType() == null || "UNKNOWN".equals(node.nodeType())) {
            return text("chat.unknown_place", "unknown");
        }
        if ("PLAYER".equals(node.nodeType())) return clean(node.describeShort());
        String kind = switch (node.nodeType()) {
            case "GROUND" -> text("chat.ground", "ground");
            case "CONTAINER" -> text("chat.container", "container");
            default -> action(node.nodeType());
        };
        return node.x() == null || node.y() == null || node.z() == null ? kind
                : kind + " " + block(node.x()) + " " + block(node.y()) + " " + block(node.z());
    }

    static String item(FingerprintRef item) {
        if (item == null || item.itemId() == null) return text("chat.unknown_place", "unknown");
        return clean(item.customName() == null || item.customName().isBlank()
                ? shortId(item.itemId()) : "'" + item.customName() + "'");
    }

    /** What a shulker box, bundle or other holder carries, or nothing. */
    private static String holding(String contents) {
        return contents == null || contents.isBlank() ? ""
                : " " + text("chat.holding", "with {0}", clean(contents));
    }

    private static String tag(EvidenceClass evidence, Double confidence) {
        return confidence == null ? tag(evidence.name())
                : " " + text("chat.inferred", "[inferred, confidence {0}]", QueryFormatter.formatConfidence(confidence));
    }

    private static String tag(String evidenceClass) {
        if (evidenceClass == null) return "";
        return switch (evidenceClass) {
            case "OBSERVED" -> "";
            case "AMBIGUOUS" -> " " + text("chat.ambiguous", "[ambiguous]");
            case "UNRESOLVED" -> " " + text("chat.unresolved", "[partly unknown]");
            default -> " [" + action(evidenceClass) + "]";
        };
    }

    /** {@code minecraft:oak_log -> minecraft:oak_planks} without prefixes and without an empty side. */
    private static String change(String subject) {
        return java.util.Arrays.stream(subject.split(" -> ")).filter(side -> !side.equals(NO_ITEM))
                .map(ChatSummary::shortId).collect(java.util.stream.Collectors.joining(" -> "));
    }

    private static String shortId(String id) {
        return id.startsWith("minecraft:") ? id.substring("minecraft:".length()) : id;
    }

    private static String block(double coordinate) {
        return String.valueOf((long) Math.floor(coordinate));
    }

    /** Player-made text can hold control characters and be very long. */
    private static String clean(String value) {
        String safe = value.replaceAll("[\\p{Cntrl}\\u00a7]", " ").trim();
        return safe.length() <= 60 ? safe : safe.substring(0, 57) + "...";
    }

    private static String text(String key, String english, Object... args) {
        return ItemGraphLanguage.text(key, english, args);
    }
}
