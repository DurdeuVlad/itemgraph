package com.itemgraph.listener;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class MenuTransferTrackerTest {
    @Test
    void onlyOppositeChangesOfThePlayerConfirmATransfer() {
        assertEquals(5, MenuTransferTracker.confirmed(5, -5));
        assertEquals(-5, MenuTransferTracker.confirmed(-5, 5));
        assertEquals(3, MenuTransferTracker.confirmed(5, -3), "a pipe added the other 2");
        assertEquals(0, MenuTransferTracker.confirmed(1, 0), "a filter ghost costs the player nothing");
        assertEquals(0, MenuTransferTracker.confirmed(-4, 0), "a machine used its input");
        assertEquals(0, MenuTransferTracker.confirmed(4, 4));
    }
}
