package org.jworkflow.example.capabilities;

import org.jworkflow.model.WorkflowStatus;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ListenersAndEventStartExampleTest {
    @Test
    void anEventStartsTheWorkflowAndListenersDriveIt() {
        ListenersAndEventStartExample.Outcome outcome = ListenersAndEventStartExample.run();
        assertEquals(List.of("identityListener.verify(account.requested)", "accountListener.open(kyc.verified)"),
                outcome.listenerCalls());
        assertEquals("opened", outcome.account().state());
        // Event payloads become workflow variables.
        assertEquals("Sam Example", outcome.account().variables().get("name"));
        assertEquals("standard", outcome.account().variables().get("kycLevel"));
        assertEquals("NL00-0001", outcome.account().variables().get("accountNumber"));
    }

    @Test
    void startWorkflowOnStartsASecondWorkflow() {
        var welcomePack = ListenersAndEventStartExample.run().welcomePack();
        assertEquals(WorkflowStatus.COMPLETED, welcomePack.status());
        assertEquals(true, welcomePack.variables().get("packSent"));
    }

    @Test
    void mainLogsTheOutcome() throws Exception {
        List<String> messages = LogCapture.messagesOf(ListenersAndEventStartExample.class,
                () -> ListenersAndEventStartExample.main(new String[0]));
        assertTrue(messages.contains("welcome-pack: sent"), LogCapture.describe(messages));
    }
}
