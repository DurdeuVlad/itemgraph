package com.itemgraph.gametest;

import com.itemgraph.ingest.InternalObservationService;
import net.minecraft.gametest.framework.GameTestAssertException;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;

/**
 * Waits in real time for records to reach the database. GameTest servers run hundreds of ticks per
 * second while records are saved in real time, so a number of ticks says nothing about storage.
 */
public final class StoredEvidenceWait {
    private StoredEvidenceWait() {}

    /** Repeats a check of stored records until it passes, for at most ten seconds. */
    public static void awaitStored(Runnable check) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (true) {
            try {
                check.run();
                return;
            } catch (GameTestAssertException notStoredYet) {
                if (System.nanoTime() >= deadline) throw notStoredYet;
            }
            // Keeps the flush cadence going while this test holds the server thread.
            InternalObservationService.getInstance().onServerTick();
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(10));
        }
    }

    /** Makes the current tick last as long as on a real server, for checks that retry on the next tick. */
    static void realTimeTick() {
        LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(50));
    }
}
