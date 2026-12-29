package org.jworkflow.example.capabilities;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class DefinitionLifecycleExampleTest {
    @Test
    void versionsRunSideBySide() {
        DefinitionLifecycleExample.Outcome outcome = DefinitionLifecycleExample.run();
        assertEquals("2.0.0", outcome.latest().workflowVersion());
        assertEquals(new BigDecimal("12.5"), outcome.latest().variables().get("discount"));
        assertEquals("1.0.0", outcome.pinned().workflowVersion());
        assertEquals(new BigDecimal("5"), outcome.pinned().variables().get("discount"));
    }

    @Test
    void aRejectedReplacementKeepsTheLastGoodDefinition() {
        DefinitionLifecycleExample.Outcome outcome = DefinitionLifecycleExample.run();
        assertEquals(1, outcome.rejectedReplacement().size());
        assertTrue(outcome.rejectedReplacement().get(0).contains("Transition target does not exist: nowhere"));
        assertEquals("2.0.0", outcome.afterRejection().workflowVersion());
        assertEquals(outcome.latest().workflowRevision(), outcome.afterRejection().workflowRevision());
        assertEquals("priced", outcome.afterRejection().state());
    }

    @Test
    void forbiddenConstructsAreReportedWithTheirPosition() {
        List<String> diagnostics = DefinitionLifecycleExample.run().diagnostics();
        assertEquals(1, diagnostics.size());
        assertTrue(diagnostics.get(0).startsWith("dsl.grammar at 4:5"), diagnostics::toString);
    }

    @Test
    void mainLogsTheVersions() throws Exception {
        List<String> messages = LogCapture.messagesOf(DefinitionLifecycleExample.class,
                () -> DefinitionLifecycleExample.main(new String[0]));
        assertTrue(messages.contains("Pinned to 1.0.0: 1.0.0, discount 5"), LogCapture.describe(messages));
    }
}
