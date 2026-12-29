package org.jworkflow.example.capabilities;

import org.jworkflow.model.WorkflowStatus;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class DefinitionStylesExampleTest {
    @Test
    void groovyAndJavaProduceTheSameModel() {
        DefinitionStylesExample.Outcome outcome = DefinitionStylesExample.run();
        assertEquals(outcome.java().nodes(), outcome.groovy().nodes());
        assertEquals(outcome.java().startNode(), outcome.groovy().startNode());
        assertEquals(outcome.java().metadata(), outcome.groovy().metadata());
        assertEquals("workflows/expense-approval.groovy", outcome.groovy().metadata().get("source"));
        assertEquals(outcome.java().checksum(), outcome.groovy().checksum());
    }

    @Test
    void bothDefinitionsRunToTheSameEnd() {
        DefinitionStylesExample.Outcome outcome = DefinitionStylesExample.run();
        for (var snapshot : List.of(outcome.fromGroovy(), outcome.fromJava())) {
            assertEquals(WorkflowStatus.COMPLETED, snapshot.status());
            assertEquals("approved", snapshot.state());
            assertEquals(true, snapshot.variables().get("submitted"));
            assertEquals("manager-7", snapshot.variables().get("approvedBy"));
        }
    }

    @Test
    void mainLogsTheComparison() throws Exception {
        List<String> messages = LogCapture.messagesOf(DefinitionStylesExample.class,
                () -> DefinitionStylesExample.main(new String[0]));
        assertTrue(messages.contains("Same nodes: true"), LogCapture.describe(messages));
    }
}
