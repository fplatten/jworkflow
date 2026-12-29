package org.jworkflow.example.capabilities;

import org.jworkflow.engine.StartWorkflowCommand;
import org.jworkflow.engine.WorkflowCommandMetadata;
import org.jworkflow.engine.WorkflowEngine;
import org.jworkflow.events.CausationId;
import org.jworkflow.events.CorrelationId;
import org.jworkflow.events.EventMessage;
import org.jworkflow.events.EventMetadata;
import org.jworkflow.events.EventName;
import org.jworkflow.events.IntegrationEvent;
import org.jworkflow.events.TraceId;
import org.jworkflow.events.WorkflowEvent;
import org.jworkflow.model.WorkflowInstanceId;
import org.jworkflow.model.WorkflowSnapshot;
import org.jworkflow.routing.AmbiguousWorkflowRouteException;
import org.jworkflow.routing.WorkflowEventRoute;
import org.jworkflow.routing.WorkflowRoutingOutcome;
import org.jworkflow.routing.WorkflowRoutingResult;

import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Logger;

/**
 * Routing external events to the instances waiting for them with {@link WorkflowEventRoute}: by exact instance id,
 * by business key, or by correlation id, where one match is required unless the route fans out. The events are
 * built as {@link IntegrationEvent}s with typed correlation, causation and trace identities.
 * Workflow: {@code workflows/shipment-tracking.groovy}. Explicit routing needs a durable engine, so this example
 * uses SQLite.
 */
public final class EventCorrelationExample {
    private static final Logger LOGGER = Logger.getLogger(EventCorrelationExample.class.getName());
    private static final String WORKFLOW = "shipment-tracking";
    private static final String CONSIGNMENT = "consignment-9";

    /**
     * What the example observed.
     * @param outcomes routing outcome of each step of the walkthrough, in order
     * @param ambiguousRejected whether a single-target route that matched two parcels was refused
     * @param first final state of the first parcel
     * @param second final state of the second parcel
     */
    record Outcome(Map<String, WorkflowRoutingOutcome> outcomes, boolean ambiguousRejected,
                   WorkflowSnapshot first, WorkflowSnapshot second) {
    }

    private EventCorrelationExample() {
    }

    /**
     * Runs the example in a temporary directory and logs what it shows.
     * @param args ignored
     */
    public static void main(String[] args) {
        Outcome outcome = run(ExampleSupport.temporaryDirectory("jworkflow-correlation-"));
        outcome.outcomes().forEach((step, result) -> LOGGER.info(() -> step + ": " + result));
        LOGGER.info(() -> "Single route matching two parcels refused: " + outcome.ambiguousRejected());
        LOGGER.info(() -> "TN-1: " + outcome.first().state() + ", TN-2: " + outcome.second().state());
    }

    /**
     * Starts two parcels of one consignment and routes events to them in several ways.
     * @param directory directory for the SQLite database
     * @return what the example observed
     */
    static Outcome run(Path directory) {
        try (WorkflowEngine engine = ExampleSupport.sqlite(directory, "correlation.sqlite")
                .definitions(ExampleSupport.workflows(WORKFLOW))
                .build()) {
            // Both parcels share the consignment as their correlation id; each has its own business key.
            WorkflowInstanceId first = startParcel(engine, "TN-1");
            WorkflowInstanceId second = startParcel(engine, "TN-2");
            Map<String, WorkflowRoutingOutcome> outcomes = new LinkedHashMap<>();

            // An event the instance is not waiting for is not accepted, and nothing changes.
            outcomes.put("delivered before collection", engine.route(event("parcel.delivered"),
                    WorkflowEventRoute.exact(first, new EventName("parcel.delivered"))).outcome());

            // Exact routing by instance id, and routing by business key.
            outcomes.put("collected TN-1 by instance id", engine.route(event("parcel.collected"),
                    WorkflowEventRoute.exact(first, new EventName("parcel.collected"))).outcome());
            outcomes.put("collected TN-2 by business key", engine.route(event("parcel.collected"),
                    WorkflowEventRoute.businessKey(WORKFLOW, "TN-2", new EventName("parcel.collected"))).outcome());

            // A correlated route must match exactly one instance unless it fans out.
            WorkflowEventRoute byConsignment =
                    WorkflowEventRoute.correlated(WORKFLOW, CONSIGNMENT, new EventName("parcel.delivered"));
            boolean ambiguousRejected;
            try {
                engine.route(event("parcel.delivered"), byConsignment);
                ambiguousRejected = false;
            } catch (AmbiguousWorkflowRouteException expected) {
                ambiguousRejected = true;
            }
            WorkflowRoutingResult fanOut = engine.route(event("parcel.delivered"), byConsignment.fanOut());
            outcomes.put("delivered consignment, fan-out", fanOut.outcome());

            // Once both parcels are delivered, nothing is left to match.
            outcomes.put("delivered again", engine.route(event("parcel.delivered"), byConsignment).outcome());

            return new Outcome(outcomes, ambiguousRejected, engine.snapshot(first), engine.snapshot(second));
        }
    }

    private static WorkflowInstanceId startParcel(WorkflowEngine engine, String trackingNumber) {
        WorkflowCommandMetadata metadata = new WorkflowCommandMetadata(
                null, null, WORKFLOW, null, null, trackingNumber, CONSIGNMENT, null, null, null,
                "warehouse", null, null, Map.of());
        return engine.start(new StartWorkflowCommand(WORKFLOW, null, trackingNumber,
                Map.of("trackingNumber", trackingNumber), metadata)).workflowInstanceId();
    }

    /** An event from the carrier, with typed identities: what correlates, what caused it, which trace. */
    private static WorkflowEvent event(String name) {
        Instant now = Instant.now();
        EventMetadata metadata = EventMetadata.withIdentities(
                UUID.randomUUID(), new EventName(name), "carrier-api",
                CorrelationId.of(CONSIGNMENT), CausationId.of("scan-" + UUID.randomUUID()), TraceId.of("trace-42"),
                null, null, null, "1", now, now, Map.of());
        IntegrationEvent integrationEvent =
                new IntegrationEvent(metadata, EventMessage.json(Map.of("scannedAt", now.toString())));
        return integrationEvent.toWorkflowEvent();
    }
}
