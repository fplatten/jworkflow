package org.jworkflow.example.capabilities;

import org.jworkflow.inbox.InboxMessageStatus;
import org.jworkflow.outbox.OutboxMessageStatus;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class InboxOutboxExampleTest {
    @TempDir
    Path directory;

    @Test
    void theInboxDeduplicatesAndCanReprocessDeadLetters() {
        InboxOutboxExample.Outcome outcome = InboxOutboxExample.run(directory);
        assertFalse(outcome.duplicateInserted());
        assertEquals(InboxMessageStatus.DEAD_LETTER, outcome.earlyPayment());
        assertEquals(InboxMessageStatus.PROCESSED, outcome.reprocessedPayment());
        assertEquals("dispatched", outcome.order1().state());
        assertEquals("dispatched", outcome.order2().state());
    }

    @Test
    void theOutboxRetriesDeadLettersAndRepublishes() {
        InboxOutboxExample.Outcome outcome = InboxOutboxExample.run(directory);
        assertEquals(List.of("workflow.completed", "workflow.completed"), outcome.warehouseDeliveries());
        assertEquals(1, outcome.warehouseFailures());
        assertEquals(OutboxMessageStatus.DEAD_LETTER, outcome.crmDeadLetter());
        assertEquals(OutboxMessageStatus.PUBLISHED, outcome.crmRepublished());
        assertTrue(outcome.auditCount() > 0);
    }

    @Test
    void mainLogsTheMessaging() throws Exception {
        List<String> messages = LogCapture.messagesOf(InboxOutboxExample.class,
                () -> InboxOutboxExample.main(new String[0]));
        assertTrue(messages.contains("CRM: DEAD_LETTER, after republishing: PUBLISHED"), LogCapture.describe(messages));
    }
}
