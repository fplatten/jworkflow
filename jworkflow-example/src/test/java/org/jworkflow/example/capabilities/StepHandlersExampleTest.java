package org.jworkflow.example.capabilities;

import org.jworkflow.model.WorkflowStatus;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class StepHandlersExampleTest {
    @Test
    void successfulHandlersAddVariablesAndFollowTheSuccessRoute() {
        var small = StepHandlersExample.run().small();
        assertEquals("approved", small.state());
        assertEquals(WorkflowStatus.COMPLETED, small.status());
        assertEquals(new BigDecimal("500"), small.variables().get("total"));
        assertEquals(new BigDecimal("500"), small.variables().get("approvedAmount"));
    }

    @Test
    void aFailedResultFollowsTheFailureRoute() {
        var large = StepHandlersExample.run().large();
        assertEquals("rejected", large.state());
        assertEquals(new BigDecimal("1350"), large.variables().get("total"));
        assertFalse(large.variables().containsKey("approvedAmount"));
    }

    @Test
    void aThrowingHandlerFollowsTheFailureRoute() {
        var empty = StepHandlersExample.run().empty();
        assertEquals("rejected", empty.state());
        assertFalse(empty.variables().containsKey("total"));
    }

    @Test
    void mainLogsEachInvoice() throws Exception {
        List<String> messages = LogCapture.messagesOf(StepHandlersExample.class,
                () -> StepHandlersExample.main(new String[0]));
        assertTrue(LogCapture.anyContains(messages, "invoice-2 -> rejected"), LogCapture.describe(messages));
    }
}
