package org.jworkflow.example.capabilities;

import org.jworkflow.observability.WorkflowLifecycleEventType;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ObservabilityExampleTest {
    @Test
    void aFailingObserverDoesNotChangeWorkflowState() {
        ObservabilityExample.Outcome outcome = ObservabilityExample.run();
        assertEquals("approved", outcome.approved().state());
        assertEquals("rejected", outcome.rejected().state());
    }

    @Test
    void observersSeeLifecycleEventsAndFeedMetrics() {
        ObservabilityExample.Outcome outcome = ObservabilityExample.run();
        assertEquals(WorkflowLifecycleEventType.WORKFLOW_STARTED, outcome.observed().get(0));
        assertTrue(outcome.observed().contains(WorkflowLifecycleEventType.STEP_FAILED));
        assertTrue(outcome.observed().contains(WorkflowLifecycleEventType.WORKFLOW_COMPLETED));
        assertEquals(2, outcome.metrics().get("jworkflow.workflow.started"));
        assertEquals(2, outcome.metrics().get("jworkflow.workflow.completed"));
        assertEquals(1, outcome.metrics().get("jworkflow.step.failed"));
    }

    @Test
    void mainLogsTheMetrics() throws Exception {
        List<String> messages = LogCapture.messagesOf(ObservabilityExample.class,
                () -> ObservabilityExample.main(new String[0]));
        assertTrue(messages.contains("Invoices: approved, rejected"), LogCapture.describe(messages));
    }
}
