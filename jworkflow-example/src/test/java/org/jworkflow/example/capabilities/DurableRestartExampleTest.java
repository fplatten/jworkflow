package org.jworkflow.example.capabilities;

import org.jworkflow.model.WorkflowStatus;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class DurableRestartExampleTest {
    @TempDir
    Path directory;

    @Test
    void stateSurvivesEngineRestarts() {
        DurableRestartExample.Outcome outcome = DurableRestartExample.run(directory);
        assertEquals("awaitConversion", outcome.afterStart().state());
        assertEquals("converted", outcome.converted().state());
        assertEquals("annual", outcome.converted().variables().get("plan"));
    }

    @Test
    void aDurableTimerFiresInALaterProcess() {
        DurableRestartExample.Outcome outcome = DurableRestartExample.run(directory);
        assertEquals("expired", outcome.expired().state());
        assertEquals(WorkflowStatus.COMPLETED, outcome.expired().status());
        assertEquals(new BigDecimal("9.99"), outcome.expired().variables().get("monthlyPrice"));
    }

    @Test
    void mainLogsEachProcess() throws Exception {
        List<String> messages = LogCapture.messagesOf(DurableRestartExample.class,
                () -> DurableRestartExample.main(new String[0]));
        assertTrue(messages.contains("acct-2 after 15 days: expired, price 9.99"), LogCapture.describe(messages));
    }
}
