package com.itemgraph.command;

import com.itemgraph.query.UnifiedEvidenceDetail;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ChatSummaryTest {
    private static final long NOW = 1_800_000_000_000L;

    @Test
    void lookupRowIsOneShortSentence() {
        assertEquals("3m ago: Alice, remove item 32x bread at 3 120 -1",
                ChatSummary.of(row("Alice", 32, "minecraft:bread", "OBSERVED"), NOW));
    }

    /** Only directly observed rows may go without a tag. */
    @Test
    void anythingNotObservedSaysSo() {
        assertTrue(ChatSummary.of(row("Alice", 1, "a:b", "UNRESOLVED"), NOW).endsWith("[partly unknown]"));
        assertTrue(ChatSummary.of(row("Alice", 1, "a:b", "AMBIGUOUS"), NOW).endsWith("[ambiguous]"));
        assertTrue(ChatSummary.of(row("Alice", 1, "a:b", "IMPORTED"), NOW).endsWith("[imported]"));
    }

    @Test
    void playerMadeTextCannotFormatOrFloodChat() {
        String summary = ChatSummary.of(row(null, null, "\u00a74red\n" + "x".repeat(500), "OBSERVED"), NOW);
        assertFalse(summary.contains("\u00a7") || summary.contains("\n"));
        assertTrue(summary.length() < 120, summary);
    }

    @Test
    void agesReadNaturally() {
        assertEquals("0s ago", ChatSummary.ago(NOW + 5_000, NOW));
        assertEquals("59s ago", ChatSummary.ago(NOW - 59_000, NOW));
        assertEquals("2h 5m ago", ChatSummary.ago(NOW - 7_500_000, NOW));
        assertEquals("3d 1h ago", ChatSummary.ago(NOW - 262_800_000, NOW));
    }

    @Test
    void onlyObservationsOpenAsEvents() {
        assertEquals("/ig event 12", ChatSummary.commandFor("observation#12"));
        assertNull(ChatSummary.commandFor("audit#12"));
        assertNull(ChatSummary.commandFor("observation#12 op me"));
    }

    @Test
    void anUnknownHolderIsNotShownAsAPlayer() {
        String line = ChatSummary.of(row("unknown holder (minecraft:overworld)", 32, "minecraft:bread", "UNRESOLVED"), NOW);
        assertEquals("3m ago: remove item 32x bread at 3 120 -1 [partly unknown]", line);
    }

    private static UnifiedEvidenceDetail row(String player, Integer quantity, String subject, String evidence) {
        return new UnifiedEvidenceDetail("OBSERVATION", "observation#12", NOW - 180_000, "minecraft:overworld",
                3.0, 120.0, -0.5, player, "REMOVE_ITEM", quantity, subject, "detail", evidence,
                null, null, null, null);
    }
}
