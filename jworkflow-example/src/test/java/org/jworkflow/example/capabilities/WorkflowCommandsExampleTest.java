package org.jworkflow.example.capabilities;

import org.jworkflow.engine.WorkflowCommandStatus;
import org.jworkflow.model.WorkflowStatus;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class WorkflowCommandsExampleTest {
    @Test
    void repeatedCommandsReturnTheirOriginalResult() {
        WorkflowCommandsExample.Outcome outcome = WorkflowCommandsExample.run();
        assertTrue(outcome.repeatedStartIsSameInstance());
        assertTrue(outcome.repeatedStartFlagged());
        assertTrue(outcome.repeatedSignalFlagged());
    }

    @Test
    void cancelAndResumeReportWhatTheyDid() {
        WorkflowCommandsExample.Outcome outcome = WorkflowCommandsExample.run();
        assertEquals(WorkflowCommandStatus.NO_OP, outcome.resumeRunning());
        assertEquals(WorkflowCommandStatus.ACCEPTED, outcome.cancel());
        assertEquals(WorkflowCommandStatus.NO_OP, outcome.secondCancel());
        assertEquals(WorkflowStatus.CANCELED, outcome.canceled().status());
        assertEquals("billing", outcome.canceled().variables().get("activatedBy"));
    }

    @Test
    void invalidCommandsRaiseTypedExceptions() {
        assertEquals(Map.of(
                "reuse a start key for other content", "WorkflowIdempotencyConflictException",
                "resume a canceled workflow", "WorkflowInvalidStateException",
                "retry a step of a workflow that has not failed", "WorkflowInvalidStateException",
                "signal an unknown instance", "WorkflowInstanceNotFoundException",
                "start an unknown workflow", "WorkflowDefinitionNotFoundException"),
                WorkflowCommandsExample.run().rejections());
    }

    @Test
    void mainLogsTheCommands() throws Exception {
        List<String> messages = LogCapture.messagesOf(WorkflowCommandsExample.class,
                () -> WorkflowCommandsExample.main(new String[0]));
        assertTrue(messages.contains("Cancel: ACCEPTED, cancel again: NO_OP, final status CANCELED"),
                LogCapture.describe(messages));
    }
}
