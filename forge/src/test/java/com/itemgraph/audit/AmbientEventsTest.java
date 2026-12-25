package com.itemgraph.audit;

import com.itemgraph.ingest.InternalObservationService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class AmbientEventsTest {
    private final InternalObservationService service = InternalObservationService.getInstance();

    @AfterEach
    void stop() {
        service.configureAmbientEvents(false);
        service.stop();
    }

    /** Mob comings and goings are off unless requested; dropped items are always evidence. */
    @Test
    void mobSpawnsAreRecordedOnlyOnRequest() {
        service.start();
        long before = service.getTotalEnqueued();
        submit("ENTITY_SPAWN", "minecraft:zombie", null);
        submit("ENTITY_DESPAWN", "minecraft:zombie", null);
        assertEquals(before, service.getTotalEnqueued());

        submit("ITEM_ENTITY_SPAWN", "minecraft:bread", 3);
        assertEquals(before + 1, service.getTotalEnqueued());

        service.configureAmbientEvents(true);
        submit("ENTITY_SPAWN", "minecraft:zombie", null);
        assertEquals(before + 2, service.getTotalEnqueued());
    }

    private static void submit(String type, String subject, Integer quantity) {
        EntityLifecycleCapture.submit(type, "minecraft:overworld", 0, 64, 0, subject,
                "00000000-0000-0000-0000-000000000001", quantity, "test", Map.of());
    }
}
