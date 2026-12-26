package com.itemgraph.query;

import com.itemgraph.audit.EventTaxonomy;

import java.util.Comparator;
import java.util.List;

/**
 * One hop in a reconstructed item timeline.
 *
 * <p>A hop is a directly observed movement or transformation, or an inferred edge. The
 * evidence/inference boundary is carried by {@link #kind()} on every hop; {@link #source()}
 * distinguishes observation rows, transformation rows, and inferred-edge rows whose IDs may
 * otherwise collide across tables.
 *
 * <p>After the Phase 4/5 direction fixes most hops are OBSERVED: a container withdrawal,
 * a deposit and a drop are each a single fully evidenced row. INFERRED hops are
 * specifically the ground bridges, where nothing in the raw evidence states that the
 * stack one player dropped is the stack another player picked up.
 *
 * @param kind         OBSERVED or INFERRED, never null
 * @param refId        row ID in the table identified by {@code source}
 * @param origin       where the item came from, may be null for a corrupt observation row
 * @param destination  where the item went, may be null when the source recorded no endpoint
 * @param amount       stack size moved
 * @param timestampMs  when the hop happened (OBSERVED) or started (INFERRED)
 * @param endMs        event interval end for a session net delta, {@code timestampMs} for point OBSERVED evidence, or {@code time_end} for INFERRED
 * @param confidence   null for OBSERVED or synthetic INFERRED hops; persisted inferred rows require a score
 * @param detail       action type for OBSERVED, short inference description for INFERRED
 * @param item         related fingerprint, or null when unavailable
 * @param containedIn  the shulker box, bundle or other holder that moved with the item inside, else null
 * @param source       OBSERVATION, TRANSFORMATION, or INFERRED_EDGE row source
 */
public record TraceHop(
        Kind kind,
        long refId,
        NodeRef origin,
        NodeRef destination,
        int amount,
        long timestampMs,
        long endMs,
        Double confidence,
        String detail,
        FingerprintRef item,
        Source source,
        EventTaxonomy.EvidenceClass evidenceClass,
        String reasonCode,
        List<String> candidateEvidenceIds,
        boolean candidateEvidenceTruncated,
        int quantityImpact,
        FingerprintRef containedIn
) {

    public enum Kind {
        /** Directly evidenced by a single raw observation row. */
        OBSERVED,
        /** Reconstructed by the correlation engine from several observations. */
        INFERRED
    }

    public enum Source {
        OBSERVATION,
        TRANSFORMATION,
        INFERRED_EDGE
    }

    public TraceHop {
        candidateEvidenceIds = candidateEvidenceIds == null ? List.of() : List.copyOf(candidateEvidenceIds);
        if (evidenceClass == null) {
            throw new IllegalArgumentException("evidence class is required");
        }
        if ((evidenceClass == EventTaxonomy.EvidenceClass.AMBIGUOUS
                || evidenceClass == EventTaxonomy.EvidenceClass.UNRESOLVED) && quantityImpact != 0) {
            throw new IllegalArgumentException("ambiguous and unresolved hops cannot allocate quantity");
        }
        if ((evidenceClass == EventTaxonomy.EvidenceClass.AMBIGUOUS
                || evidenceClass == EventTaxonomy.EvidenceClass.UNRESOLVED)
                && (reasonCode == null || reasonCode.isBlank())) {
            throw new IllegalArgumentException("ambiguous and unresolved hops require a reason code");
        }
    }

    public TraceHop(Kind kind, long refId, NodeRef origin, NodeRef destination, int amount, long timestampMs,
                    long endMs, Double confidence, String detail, FingerprintRef item, Source source,
                    EventTaxonomy.EvidenceClass evidenceClass, String reasonCode, List<String> candidateEvidenceIds,
                    boolean candidateEvidenceTruncated, int quantityImpact) {
        this(kind, refId, origin, destination, amount, timestampMs, endMs, confidence, detail, item, source,
                evidenceClass, reasonCode, candidateEvidenceIds, candidateEvidenceTruncated, quantityImpact, null);
    }

    TraceHop withItem(FingerprintRef newItem) {
        return new TraceHop(kind, refId, origin, destination, amount, timestampMs, endMs, confidence, detail, newItem,
                source, evidenceClass, reasonCode, candidateEvidenceIds, candidateEvidenceTruncated, quantityImpact,
                containedIn);
    }

    /** This movement of a holder, told as the movement of {@code amountInside} of {@code content} in each of them. */
    TraceHop insideOf(FingerprintRef content, int amountInside) {
        return new TraceHop(kind, refId, origin, destination, times(amount, amountInside), timestampMs, endMs,
                confidence, detail + insideText(item), content, source,
                evidenceClass, reasonCode, candidateEvidenceIds, candidateEvidenceTruncated,
                times(quantityImpact, amountInside), item.withContents(null));
    }

    private static String insideText(FingerprintRef holder) {
        return " [inside fingerprint#" + holder.id() + " " + holder.itemId() + "]";
    }

    /** The detail text for places that name the holder on a line of its own. */
    public String detailWithoutHolder() {
        return containedIn != null && detail != null && detail.endsWith(insideText(containedIn))
                ? detail.substring(0, detail.length() - insideText(containedIn).length()) : detail;
    }

    private static int times(int holders, int inside) {
        return (int) Math.min(Integer.MAX_VALUE, (long) holders * inside);
    }

    /** Source-compatible constructor for observed and inferred rows created by existing callers. */
    public TraceHop(Kind kind, long refId, NodeRef origin, NodeRef destination,
                    int amount, long timestampMs, long endMs, Double confidence,
                    String detail, FingerprintRef item, Source source) {
        this(kind, refId, origin, destination, amount, timestampMs, endMs, confidence, detail, item, source,
                kind == Kind.INFERRED ? EventTaxonomy.EvidenceClass.INFERRED
                        : EventTaxonomy.EvidenceClass.OBSERVED,
                null, List.of(), false, amount);
    }

    public TraceHop(
            Kind kind,
            long refId,
            NodeRef origin,
            NodeRef destination,
            int amount,
            long timestampMs,
            long endMs,
            Double confidence,
            String detail,
            FingerprintRef item
    ) {
        this(kind, refId, origin, destination, amount, timestampMs, endMs, confidence, detail, item,
                kind == Kind.INFERRED ? Source.INFERRED_EDGE : Source.OBSERVATION);
    }

    public TraceHop(
            Kind kind,
            long refId,
            NodeRef origin,
            NodeRef destination,
            int amount,
            long timestampMs,
            long endMs,
            Double confidence,
            String detail
    ) {
        this(kind, refId, origin, destination, amount, timestampMs, endMs, confidence, detail, null);
    }

    /**
     * Chronological ordering for the merged timeline.
     *
     * <p>Ties break OBSERVED-before-INFERRED, then by row id and source table, purely so
     * the same database always produces byte-identical output: a forensic tool whose row order drifts
     * between invocations is not one an admin can quote in an incident write-up.
     */
    public static final Comparator<TraceHop> CHRONOLOGICAL =
            Comparator.comparingLong(TraceHop::timestampMs)
                    .thenComparing(hop -> hop.kind().ordinal())
                    .thenComparingLong(TraceHop::refId)
                    .thenComparing(hop -> hop.source().ordinal());

    public static TraceHop observed(ObservationDetail obs) {
        String detail = obs.actionType();
        if (obs.sourceGroup() != null) {
            ObservationDetail.SourceGroup group = obs.sourceGroup();
            detail += " [source group #" + group.id() + " " + group.state() + "]";
            if (group.canonicalObservationId() != null) {
                detail += " corroborates observation#" + group.canonicalObservationId();
            }
        }
        if ("container_session_net_delta".equals(obs.captureType())) {
            detail += " [session net delta]";
        } else if ("queue_overflow_recovery".equals(obs.captureType())) {
            detail += " [queue overflow recovery]";
        } else if ("merged_transfers".equals(obs.captureType())) {
            detail += " [merged transfers]";
        } else if ("container_placed_with_contents".equals(obs.captureType())) {
            detail += " [came with the placed container]";
        } else if ("player_container_break_contents".equals(obs.captureType()) && obs.itemEntityUuid() != null) {
            detail += " [still inside the broken container's item]";
        }
        if (obs.evidenceEventUuid() != null) {
            detail += " [evidence_event_id=" + obs.evidenceEventUuid()
                    + " parent_event_id=" + obs.parentEventUuid()
                    + " break_event_id=" + obs.breakEventUuid() + "]";
        }
        if (obs.mutationEventUuid() != null) {
            detail += " [mutation_event_id=" + obs.mutationEventUuid();
            if (obs.commandAttemptEventUuid() != null) detail += " command_attempt_event_id=" + obs.commandAttemptEventUuid();
            detail += "]";
        }
        EventTaxonomy.EvidenceClass evidenceClass = obs.evidenceClass();
        return new TraceHop(
                Kind.OBSERVED,
                obs.id(),
                obs.origin(),
                obs.destination(),
                obs.amount(),
                obs.timestampMs(),
                obs.timestampEndMs() == null ? obs.timestampMs() : obs.timestampEndMs(),
                null,
                detail,
                obs.fingerprint(),
                Source.OBSERVATION,
                evidenceClass,
                obs.reasonCode(),
                obs.sourceGroup() == null ? List.of() : obs.sourceGroup().candidateEvidenceIds(),
                obs.sourceGroup() != null && obs.sourceGroup().candidatesTruncated(),
                obs.quantityImpact()
        );
    }

    public static TraceHop inferred(EdgeExplanation edge) {
        return new TraceHop(
                Kind.INFERRED,
                edge.id(),
                edge.from(),
                edge.to(),
                edge.amount(),
                edge.timeStart(),
                edge.timeEnd(),
                edge.confidence(),
                "inferred transfer spanning " + QueryFormatter.formatDuration(edge.spanMs()),
                edge.fingerprint(),
                Source.INFERRED_EDGE,
                EventTaxonomy.EvidenceClass.INFERRED,
                edge.competingCandidatesReasonCode(),
                edge.competingCandidateEvidenceIds(),
                edge.competingCandidatesTruncated(),
                edge.amount()
        );
    }
}
