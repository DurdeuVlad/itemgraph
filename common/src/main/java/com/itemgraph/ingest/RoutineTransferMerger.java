package com.itemgraph.ingest;

import com.itemgraph.ingest.InternalObservationService.InternalObservation;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/**
 * Merges repeated automated transfers so a running hopper line does not write a row per item.
 *
 * <p>The first transfer of a stream is stored as it happened. Later transfers with the same
 * action, container, item fingerprint, and capture source are summed, and each window ends in
 * one observation with the exact total, the transfer count, and the first and last time. Only
 * transfers in one direction share a stream, so the sum never hides or creates quantity.
 */
final class RoutineTransferMerger {
    static final int MAX_STREAMS = 20_000;

    private record Key(String action, String level, double x, double y, double z,
                       double fromX, double fromY, double fromZ,
                       String itemId, String fingerprint, String raw) { }

    private static final class Stream {
        private long windowEndMs;
        private InternalObservation first;
        private long lastMs;
        private int amount;
        private int transfers;
    }

    private final Map<Key, Stream> streams = new HashMap<>();
    private long windowMs;

    synchronized void configure(int windowSeconds) {
        windowMs = windowSeconds * 1_000L;
    }

    /** Returns true when the transfer was merged; false when the caller must store it itself. */
    synchronized boolean merge(InternalObservation transfer) {
        if (windowMs <= 0 || transfer.item() == null || transfer.targetX() == null
                || transfer.targetY() == null || transfer.targetZ() == null) {
            return false;
        }
        Key key = new Key(transfer.actionType(), transfer.targetLevelName(),
                transfer.targetX(), transfer.targetY(), transfer.targetZ(),
                transfer.x(), transfer.y(), transfer.z(),
                transfer.item().itemId(), transfer.item().fingerprintHash(),
                transfer.rawData() == null ? "" : new String(transfer.rawData(), StandardCharsets.UTF_8));
        Stream stream = streams.get(key);
        if (stream == null) {
            if (streams.size() < MAX_STREAMS) {
                stream = new Stream();
                stream.windowEndMs = transfer.timestampMs() + windowMs;
                streams.put(key, stream);
            }
            return false;
        }
        if (stream.amount > Integer.MAX_VALUE - transfer.amount()) {
            return false;
        }
        if (stream.transfers == 0) {
            stream.first = transfer;
        }
        stream.amount += transfer.amount();
        stream.transfers++;
        stream.lastMs = transfer.timestampMs();
        return true;
    }

    /** Ends due windows. A stream that was idle for a whole window is forgotten. */
    synchronized List<InternalObservation> drain(long nowMs, boolean everything) {
        List<InternalObservation> summaries = new ArrayList<>();
        Iterator<Stream> iterator = streams.values().iterator();
        while (iterator.hasNext()) {
            Stream stream = iterator.next();
            if (!everything && nowMs < stream.windowEndMs) {
                continue;
            }
            if (stream.transfers == 0 || everything) {
                iterator.remove();
            }
            if (stream.transfers > 0) {
                summaries.add(summary(stream));
                stream.first = null;
                stream.amount = 0;
                stream.transfers = 0;
                stream.windowEndMs = nowMs + windowMs;
            }
        }
        return summaries;
    }

    synchronized void clear() {
        streams.clear();
    }

    synchronized int streamCount() {
        return streams.size();
    }

    private static InternalObservation summary(Stream stream) {
        InternalObservation first = stream.first;
        if (stream.transfers == 1) {
            return first;
        }
        String source = first.rawData() == null ? "null" : new String(first.rawData(), StandardCharsets.UTF_8);
        byte[] raw = ("{\"capture\":\"merged_transfers\",\"transfers\":" + stream.transfers
                + ",\"source\":" + source + "}").getBytes(StandardCharsets.UTF_8);
        return new InternalObservation(first.timestampMs(), first.actionType(), first.playerUuid(),
                first.playerName(), first.levelName(), first.x(), first.y(), first.z(),
                first.targetLevelName(), first.targetX(), first.targetY(), first.targetZ(),
                first.targetType(), first.itemId(), raw, first.item(), stream.amount,
                null, stream.lastMs);
    }
}
