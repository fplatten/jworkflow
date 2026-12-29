package org.jworkflow.example.capabilities;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class EventRedactionExampleTest {
    @TempDir
    Path directory;

    @Test
    void captureAllStoresEverything() {
        EventRedactionExample.Captured captured = EventRedactionExample.run(directory).captureAll();
        assertEquals(Set.of("secret", "channel"), captured.stored().message().attributes().keySet());
        assertEquals("J. Doe", captured.parcel().variables().get("signedBy"));
    }

    @Test
    void filteringRemovesNamedAttributesAndKeepsThePayload() {
        EventRedactionExample.Captured captured = EventRedactionExample.run(directory).filtered();
        assertEquals(Map.of("channel", "webhook"), captured.stored().message().attributes());
        assertFalse(captured.stored().message().redacted());
        assertEquals("J. Doe", captured.parcel().variables().get("signedBy"));
    }

    @Test
    void metadataOnlyKeepsThePayloadOutOfStorageAndVariables() {
        EventRedactionExample.Captured captured = EventRedactionExample.run(directory).metadataOnly();
        assertTrue(captured.stored().message().attributes().isEmpty());
        assertNull(captured.stored().message().payload());
        assertTrue(captured.stored().message().redacted());
        assertEquals("awaitDelivery", captured.parcel().state());
        assertFalse(captured.parcel().variables().containsKey("signedBy"));
    }

    @Test
    void mainLogsEachPolicy() throws Exception {
        List<String> messages = LogCapture.messagesOf(EventRedactionExample.class,
                () -> EventRedactionExample.main(new String[0]));
        assertTrue(LogCapture.anyContains(messages, "metadata only: stored attributes []"),
                LogCapture.describe(messages));
    }
}
