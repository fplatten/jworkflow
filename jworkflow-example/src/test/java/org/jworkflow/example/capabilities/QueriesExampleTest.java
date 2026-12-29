package org.jworkflow.example.capabilities;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class QueriesExampleTest {
    @TempDir
    Path directory;

    @Test
    void detailShowsWhatAnInstanceWaitsFor() {
        QueriesExample.Outcome outcome = QueriesExample.run(directory);
        assertEquals("awaitReview", outcome.waiting().snapshot().state());
        assertEquals("review.completed", outcome.waiting().pendingWait().orElseThrow().eventName());
        assertEquals(1, outcome.waiting().pendingTimers().size());
    }

    @Test
    void operationalListsFindFailedAndStuckInstances() {
        QueriesExample.Outcome outcome = QueriesExample.run(directory);
        assertEquals(List.of("doc-2"), outcome.failed());
        assertEquals(List.of("doc-1"), outcome.stuck());
        assertEquals(1, outcome.pendingWaits().size());
        assertEquals("awaitReview", outcome.pendingTimers().get(0).stepName());
        assertFalse(outcome.pendingOutbox().isEmpty(), "no outbox worker runs, so every event is pending");
    }

    @Test
    void theTimelineAndAProjectionReplayTheHistory() {
        QueriesExample.Outcome outcome = QueriesExample.run(directory);
        assertEquals("workflow.started", outcome.timeline().get(0));
        assertEquals("workflow.completed", outcome.timeline().get(outcome.timeline().size() - 1));
        assertEquals(outcome.timeline().size(), outcome.projected().size());
        assertTrue(outcome.projected().get(0).endsWith(" workflow.started"));
    }

    @Test
    void mainLogsTheQueries() throws Exception {
        List<String> messages = LogCapture.messagesOf(QueriesExample.class,
                () -> QueriesExample.main(new String[0]));
        assertTrue(messages.contains("Failed: [doc-2]"), LogCapture.describe(messages));
    }
}
