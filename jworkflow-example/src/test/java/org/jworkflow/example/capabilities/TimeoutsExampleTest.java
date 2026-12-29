package org.jworkflow.example.capabilities;

import org.jworkflow.model.WorkflowStatus;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class TimeoutsExampleTest {
    @TempDir
    Path directory;

    @Test
    void anEmitOnlyTimeoutLeavesTheWorkflowInPlace() {
        TimeoutsExample.Outcome outcome = TimeoutsExample.run(directory);
        assertEquals("triage", outcome.afterSlaBreach().state());
        assertEquals(WorkflowStatus.RUNNING, outcome.afterSlaBreach().status());
        assertEquals("ticket.sla_breached", outcome.emittedEvents().get(0));
    }

    @Test
    void waitAndStepTimeoutsMoveTheWorkflowOn() {
        TimeoutsExample.Outcome outcome = TimeoutsExample.run(directory);
        assertEquals("autoClosed", outcome.autoClosed().state());
        assertEquals("escalated", outcome.escalated().state());
        assertEquals("Still broken", outcome.escalated().variables().get("reply"));
        assertTrue(outcome.emittedEvents().contains("ticket.escalated"), outcome.emittedEvents()::toString);
        assertEquals(3, outcome.emittedEvents().stream().filter("timer.fired"::equals).count());
    }

    @Test
    void mainLogsTheTimeouts() throws Exception {
        List<String> messages = LogCapture.messagesOf(TimeoutsExample.class,
                () -> TimeoutsExample.main(new String[0]));
        assertTrue(messages.contains("ticket-2 unresolved: escalated"), LogCapture.describe(messages));
    }
}
