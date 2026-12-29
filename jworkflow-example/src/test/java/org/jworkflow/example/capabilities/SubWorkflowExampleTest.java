package org.jworkflow.example.capabilities;

import org.jworkflow.model.WorkflowStatus;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SubWorkflowExampleTest {
    @Test
    void theChildMustBeRegisteredBeforeItsParent() {
        assertTrue(SubWorkflowExample.run().childMustBeLoadedFirst().startsWith("subworkflow.unknown"));
    }

    @Test
    void aCompletedChildTakesTheSuccessRoute() {
        SubWorkflowExample.Application good = SubWorkflowExample.run().goodCredit();
        assertEquals("approved", good.parent().state());
        assertEquals(WorkflowStatus.COMPLETED, good.child().status());
        // Only the mapped input reaches the child.
        assertEquals(720, ((Number) good.child().variables().get("score")).intValue());
        assertFalse(good.child().variables().containsKey("applicant"));
    }

    @Test
    void aFailedOrWaitingChildTakesTheFailureRoute() {
        SubWorkflowExample.Outcome outcome = SubWorkflowExample.run();
        assertEquals("referred", outcome.poorCredit().parent().state());
        assertEquals(WorkflowStatus.FAILED, outcome.poorCredit().child().status());
        assertEquals("referred", outcome.flagged().parent().state());
        assertEquals(WorkflowStatus.CANCELED, outcome.flagged().child().status());
        assertEquals("fraudCheck", outcome.flagged().child().state());
        assertEquals(List.of("credit.approved", "credit.rejected", "credit.rejected"), outcome.routeEvents());
    }

    @Test
    void mainLogsEachApplication() throws Exception {
        List<String> messages = LogCapture.messagesOf(SubWorkflowExample.class,
                () -> SubWorkflowExample.main(new String[0]));
        assertTrue(messages.contains("loan-3: loan referred, credit check CANCELED"), LogCapture.describe(messages));
    }
}
