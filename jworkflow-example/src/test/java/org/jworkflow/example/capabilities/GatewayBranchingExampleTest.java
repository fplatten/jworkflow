package org.jworkflow.example.capabilities;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class GatewayBranchingExampleTest {
    @Test
    void theFirstMatchingRouteWins() {
        assertEquals(Map.of(
                "claim-1", "fraudInvestigation",
                "claim-6", "legalReview",
                "claim-2", "fastTrack",
                "claim-3", "seniorAdjuster",
                "claim-4", "internationalDesk",
                "claim-5", "standardHandling"), GatewayBranchingExample.run());
    }

    @Test
    void mainLogsEachRoute() throws Exception {
        List<String> messages = LogCapture.messagesOf(GatewayBranchingExample.class,
                () -> GatewayBranchingExample.main(new String[0]));
        assertTrue(messages.contains("claim-2 -> fastTrack"), LogCapture.describe(messages));
    }
}
