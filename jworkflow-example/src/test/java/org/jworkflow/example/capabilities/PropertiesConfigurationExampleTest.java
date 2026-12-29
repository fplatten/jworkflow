package org.jworkflow.example.capabilities;

import org.jworkflow.engine.WorkflowEngine;
import org.jworkflow.model.WorkflowStatus;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class PropertiesConfigurationExampleTest {
    @TempDir
    Path directory;

    @Test
    void theEngineIsBuiltFromTheFile() {
        PropertiesConfigurationExample.Outcome outcome = PropertiesConfigurationExample.run(directory);
        assertTrue(Files.exists(directory.resolve("configured.sqlite")));
        assertTrue(outcome.configuration().contains("jworkflow.engine.type=sqlite"));
        // The pass-through setting changed the default outbox destination.
        assertEquals(List.of("audit-log"), outcome.destinations());
    }

    @Test
    void theProcessWideInstanceIsTheBuiltEngineAndIsClearedAfterwards() {
        PropertiesConfigurationExample.Outcome outcome = PropertiesConfigurationExample.run(directory);
        assertTrue(outcome.sameInstance());
        assertEquals(WorkflowStatus.COMPLETED, outcome.expense().status());
        assertThrows(RuntimeException.class, WorkflowEngine::instance);
    }

    @Test
    void mainLogsTheConfiguration() throws Exception {
        List<String> messages = LogCapture.messagesOf(PropertiesConfigurationExample.class,
                () -> PropertiesConfigurationExample.main(new String[0]));
        assertTrue(messages.contains("Outbox destinations: [audit-log]"), LogCapture.describe(messages));
    }
}
