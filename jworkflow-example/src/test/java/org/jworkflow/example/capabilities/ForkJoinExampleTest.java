package org.jworkflow.example.capabilities;

import org.jworkflow.model.WorkflowStatus;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ForkJoinExampleTest {
    @Test
    void theForkAnnouncesEachBranch() {
        assertEquals(List.of("pick", "invoice"), ForkJoinExample.run().branchesStarted());
    }

    @Test
    void theJoinWaitsForEveryBranchOfTheCurrentForkExecution() {
        ForkJoinExample.Outcome outcome = ForkJoinExample.run();
        assertEquals("packed", outcome.afterFirstBranch().state());
        assertEquals("shipped", outcome.finished().state());
        assertEquals(WorkflowStatus.COMPLETED, outcome.finished().status());
        assertEquals("parcel-co", outcome.finished().variables().get("carrier"));
        assertTrue(outcome.joinEmitted());
    }

    @Test
    void mainLogsTheBranches() throws Exception {
        List<String> messages = LogCapture.messagesOf(ForkJoinExample.class,
                () -> ForkJoinExample.main(new String[0]));
        assertTrue(messages.contains("Branches started: [pick, invoice]"), LogCapture.describe(messages));
    }
}
