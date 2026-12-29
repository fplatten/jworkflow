package org.jworkflow.example.capabilities;

import org.jworkflow.model.WorkflowStatus;
import org.jworkflow.routing.WorkflowRoutingOutcome;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class EventCorrelationExampleTest {
    @TempDir
    Path directory;

    @Test
    void routesByInstanceBusinessKeyAndCorrelation() {
        EventCorrelationExample.Outcome outcome = EventCorrelationExample.run(directory);
        assertEquals(List.of(
                WorkflowRoutingOutcome.EVENT_NOT_ACCEPTED,
                WorkflowRoutingOutcome.ROUTED,
                WorkflowRoutingOutcome.ROUTED,
                WorkflowRoutingOutcome.ROUTED,
                WorkflowRoutingOutcome.NO_MATCH), List.copyOf(outcome.outcomes().values()));
        assertTrue(outcome.ambiguousRejected());
    }

    @Test
    void bothParcelsAreDelivered() {
        EventCorrelationExample.Outcome outcome = EventCorrelationExample.run(directory);
        assertEquals("delivered", outcome.first().state());
        assertEquals(WorkflowStatus.COMPLETED, outcome.second().status());
        assertNotNull(outcome.first().variables().get("scannedAt"));
    }

    @Test
    void mainLogsTheRoutingOutcomes() throws Exception {
        List<String> messages = LogCapture.messagesOf(EventCorrelationExample.class,
                () -> EventCorrelationExample.main(new String[0]));
        assertTrue(messages.contains("delivered consignment, fan-out: ROUTED"), LogCapture.describe(messages));
    }
}
