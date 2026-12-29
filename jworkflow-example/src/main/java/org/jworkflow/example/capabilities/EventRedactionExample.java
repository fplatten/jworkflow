package org.jworkflow.example.capabilities;

import org.jworkflow.engine.SignalWorkflowCommand;
import org.jworkflow.engine.WorkflowCommandMetadata;
import org.jworkflow.events.EventMessage;
import org.jworkflow.inbox.InboxMessage;
import org.jworkflow.inbox.InboxMessageStatus;
import org.jworkflow.jdbc.JdbcInboxApplication;
import org.jworkflow.jdbc.JdbcWorkflowEngine;
import org.jworkflow.model.WorkflowInstanceId;
import org.jworkflow.model.WorkflowSignal;
import org.jworkflow.model.WorkflowSnapshot;
import org.jworkflow.security.CaptureAllEventPolicy;
import org.jworkflow.security.EventCapturePolicy;
import org.jworkflow.security.FilteringEventCapturePolicy;
import org.jworkflow.security.MetadataOnlyEventPolicy;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.logging.Logger;

/**
 * Event-capture policies decide which parts of incoming events are stored. The same carrier webhook, with a
 * {@code secret} attribute and a payload, is accepted into the inbox of three engines: one capturing everything
 * (the default), one filtering named attributes (and headers), and one keeping metadata only. The policy is applied
 * before the inbox stores the message, so the secret never reaches the database. Because a wait merges the event
 * payload into the workflow variables, removing the payload also keeps it out of the variables.
 * Workflow: {@code workflows/shipment-tracking.groovy}, on SQLite.
 */
public final class EventRedactionExample {
    private static final Logger LOGGER = Logger.getLogger(EventRedactionExample.class.getName());

    /**
     * What one engine stored for the webhook.
     * @param stored the inbox message as it was stored
     * @param parcel the parcel's state after the message was processed
     */
    record Captured(InboxMessage stored, WorkflowSnapshot parcel) {
    }

    /**
     * What the example observed.
     * @param captureAll with {@link CaptureAllEventPolicy}
     * @param filtered with a {@link FilteringEventCapturePolicy}
     * @param metadataOnly with {@link MetadataOnlyEventPolicy}
     */
    record Outcome(Captured captureAll, Captured filtered, Captured metadataOnly) {
    }

    private EventRedactionExample() {
    }

    /**
     * Runs the example in a temporary directory and logs what it shows.
     * @param args ignored
     */
    public static void main(String[] args) {
        Outcome outcome = run(ExampleSupport.temporaryDirectory("jworkflow-redaction-"));
        log("capture all", outcome.captureAll());
        log("filtered", outcome.filtered());
        log("metadata only", outcome.metadataOnly());
    }

    private static void log(String policy, Captured captured) {
        LOGGER.info(() -> policy + ": stored attributes " + captured.stored().message().attributes().keySet()
                + ", payload " + captured.stored().message().payload()
                + ", redacted " + captured.stored().message().redacted()
                + "; parcel " + captured.parcel().state() + ", signedBy " + captured.parcel().variables().get("signedBy"));
    }

    /**
     * Accepts and processes the same webhook in three engines with different capture policies.
     * @param directory directory for the SQLite databases
     * @return what the example observed
     */
    static Outcome run(Path directory) {
        return new Outcome(
                capture(directory, "capture-all.sqlite", CaptureAllEventPolicy.INSTANCE),
                // Remove named headers and message attributes (case-insensitive); keep the payload.
                capture(directory, "filtered.sqlite", new FilteringEventCapturePolicy(
                        Set.of("authorization"), Set.of("secret"), false)),
                // Keep routing and schema metadata only: no payload, no attributes.
                capture(directory, "metadata-only.sqlite", MetadataOnlyEventPolicy.INSTANCE));
    }

    private static Captured capture(Path directory, String fileName, EventCapturePolicy policy) {
        try (JdbcWorkflowEngine engine = (JdbcWorkflowEngine) ExampleSupport.sqlite(directory, fileName)
                .timerPolling(false)
                .eventCapturePolicy(policy)
                .definitions(ExampleSupport.workflows("shipment-tracking"))
                .build()) {
            WorkflowInstanceId parcel = engine.start("shipment-tracking", "TN-7", Map.of("trackingNumber", "TN-7"));
            // The translator sees the message as stored, after the policy has filtered it.
            try (JdbcInboxApplication inbox = engine.inbox(message -> List.of(new SignalWorkflowCommand(parcel,
                    new WorkflowSignal("parcel.collected", message.correlationId(), null, "TN-7",
                            message.receivedAt(), Map.of(), message.message()),
                    WorkflowCommandMetadata.defaults("shipment-tracking", null, parcel, "TN-7"))))) {
                InboxMessage accepted = inbox.accept(webhook()).message();
                inbox.pollOnce();
                return new Captured(inbox.find(accepted.messageId()).orElseThrow(), engine.snapshot(parcel));
            }
        }
    }

    /** A carrier webhook, forwarded with its signing secret still attached. */
    private static InboxMessage webhook() {
        EventMessage message = new EventMessage(Map.of("signedBy", "J. Doe", "depot", "north"),
                "application/json", "parcel-collected", "2", false,
                Map.of("secret", "webhook-signing-key", "channel", "webhook"));
        return new InboxMessage(null, "scan-981", "carrier-webhook", message, "TN-7", null, Instant.now(), null,
                InboxMessageStatus.RECEIVED, 0, null, null, null, null);
    }
}
