package org.jworkflow.example.capabilities;

import org.jworkflow.model.WorkflowStatus;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class RetryAndRecoveryExampleTest {
    @TempDir
    Path directory;

    @Test
    void automaticRetriesRecoverFromTransientFailures() {
        RetryAndRecoveryExample.Outcome outcome = RetryAndRecoveryExample.run(directory);
        assertEquals(3, outcome.recoveredAttempts());
        assertEquals("completed", outcome.recovered().state());
        assertEquals(true, outcome.recovered().variables().get("receiptSent"));
    }

    @Test
    void exhaustedRetriesLeaveTheWorkflowFailedUntilAnOperatorRetries() {
        RetryAndRecoveryExample.Outcome outcome = RetryAndRecoveryExample.run(directory);
        assertEquals(WorkflowStatus.FAILED, outcome.exhausted().status());
        assertEquals("capturePayment", outcome.exhausted().state());
        assertEquals(4, outcome.repairedAttempts());
        assertEquals(WorkflowStatus.COMPLETED, outcome.repaired().status());
        assertEquals("completedWithoutReceipt", outcome.repaired().state());
    }

    @Test
    void mainLogsBothPayments() throws Exception {
        List<String> messages = LogCapture.messagesOf(RetryAndRecoveryExample.class,
                () -> RetryAndRecoveryExample.main(new String[0]));
        assertTrue(LogCapture.anyContains(messages, "pay-2 after automatic retries: capturePayment FAILED"),
                LogCapture.describe(messages));
    }
}
