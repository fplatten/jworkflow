package org.jworkflow.example.capabilities;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class BoundedLoopExampleTest {
    @Test
    void theLoopExitsWhenItsConditionStopsHolding() {
        var paid = BoundedLoopExample.run().paid();
        assertEquals("settled", paid.state());
        assertEquals(1, ((Number) paid.variables().get("remindersSent")).intValue());
    }

    @Test
    void theLoopExitsAtMaxIterations() {
        var unpaid = BoundedLoopExample.run().unpaid();
        assertEquals("sentToCollections", unpaid.state());
        assertEquals(3, ((Number) unpaid.variables().get("remindersSent")).intValue());
    }

    @Test
    void mainLogsBothInvoices() throws Exception {
        List<String> messages = LogCapture.messagesOf(BoundedLoopExample.class,
                () -> BoundedLoopExample.main(new String[0]));
        assertTrue(messages.contains("invoice-2: sentToCollections after 3 reminder(s)"),
                LogCapture.describe(messages));
    }
}
