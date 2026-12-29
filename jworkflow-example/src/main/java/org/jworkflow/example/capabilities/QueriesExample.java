package org.jworkflow.example.capabilities;

import org.jworkflow.engine.StepResult;
import org.jworkflow.engine.WorkflowEngine;
import org.jworkflow.events.WorkflowEvent;
import org.jworkflow.model.WorkflowSnapshot;
import org.jworkflow.query.OutboxStateView;
import org.jworkflow.query.PendingTimerView;
import org.jworkflow.query.PendingWaitView;
import org.jworkflow.query.WorkflowDetail;
import org.jworkflow.query.WorkflowInstanceSummary;
import org.jworkflow.query.WorkflowProjection;
import org.jworkflow.query.WorkflowQueryService;
import org.jworkflow.query.WorkflowTimelineEntry;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.logging.Logger;

/**
 * The read side: {@link WorkflowQueryService}, from {@code engine.queries()}, answers operational questions without
 * changing state. Which instance has this business key, and what is it waiting for? Which instances failed or have
 * not moved for a day? Which timers and outbox messages are pending? What happened, in order? A
 * {@link WorkflowProjection} replays an instance's history to build a custom view.
 * Workflow: {@code workflows/document-review.groovy}. Queries need a durable engine, so this example uses SQLite.
 */
public final class QueriesExample {
    private static final Logger LOGGER = Logger.getLogger(QueriesExample.class.getName());

    /**
     * What the example observed.
     * @param waiting detail of the document waiting for review
     * @param failed business keys of failed instances
     * @param stuck business keys of active instances not updated in the last day
     * @param pendingWaits the waits the engine is holding
     * @param pendingTimers the timers that have not fired
     * @param pendingOutbox outbox messages not yet published
     * @param timeline event names in the reviewed document's history
     * @param projected the reviewed document's history as a custom projection built it
     */
    record Outcome(WorkflowDetail waiting, List<String> failed, List<String> stuck, List<PendingWaitView> pendingWaits,
                   List<PendingTimerView> pendingTimers, List<OutboxStateView> pendingOutbox,
                   List<String> timeline, List<String> projected) {
    }

    private QueriesExample() {
    }

    /**
     * Runs the example in a temporary directory and logs what it shows.
     * @param args ignored
     */
    public static void main(String[] args) {
        Outcome outcome = run(ExampleSupport.temporaryDirectory("jworkflow-queries-"));
        LOGGER.info(() -> "doc-1 is at " + outcome.waiting().snapshot().state() + ", waiting for "
                + outcome.waiting().pendingWait().map(PendingWaitView::eventName).orElse("nothing"));
        LOGGER.info(() -> "Failed: " + outcome.failed());
        LOGGER.info(() -> "Not updated for a day: " + outcome.stuck());
        LOGGER.info(() -> "Pending waits: " + outcome.pendingWaits().size()
                + ", pending timers: " + outcome.pendingTimers().size()
                + ", unpublished outbox messages: " + outcome.pendingOutbox().size());
        LOGGER.info(() -> "doc-3 timeline: " + outcome.timeline());
        LOGGER.info(() -> "doc-3 projection: " + outcome.projected());
    }

    /**
     * Puts three documents in different states and queries them.
     * @param directory directory for the SQLite database
     * @return what the example observed
     */
    static Outcome run(Path directory) {
        ExampleClock clock = new ExampleClock(Instant.parse("2026-03-02T10:00:00Z"));
        try (WorkflowEngine engine = ExampleSupport.sqlite(directory, "queries.sqlite")
                .clock(clock)
                .timerPolling(false)
                .definitions(ExampleSupport.workflows("document-review"))
                .stepHandler("document.scan", context -> "infected".equals(context.variables().get("scanResult"))
                        ? StepResult.failure("document.infected", "Malware found")
                        : StepResult.success(Map.of("pages", 12)))
                .build()) {
            WorkflowSnapshot waiting = submit(engine, "doc-1", "clean");
            submit(engine, "doc-2", "infected");
            WorkflowSnapshot reviewed = submit(engine, "doc-3", "clean");
            ExampleSupport.signal(engine, reviewed, "review.completed", Map.of("verdict", "approved"));

            // Two days pass without anything happening to doc-1.
            clock.advance(Duration.ofDays(2));
            WorkflowQueryService queries = engine.queries();

            List<String> projected = new ArrayList<>();
            queries.replay(reviewed.instanceId(), new WorkflowProjection() {
                @Override
                public void onEvent(WorkflowEvent event) {
                    projected.add(event.metadata().occurredAt() + " " + event.eventName().value());
                }
            });

            return new Outcome(
                    queries.findByBusinessKey("document-review", waiting.businessKey()).orElseThrow(),
                    businessKeys(queries.failed(100)),
                    businessKeys(queries.stuck(clock.instant().minus(Duration.ofDays(1)), 100)),
                    queries.pendingWaits(100),
                    queries.pendingTimers(100),
                    queries.pendingOutbox(100),
                    queries.timeline(reviewed.instanceId()).entries().stream()
                            .map(WorkflowTimelineEntry::eventName).toList(),
                    projected);
        }
    }

    private static WorkflowSnapshot submit(WorkflowEngine engine, String documentId, String scanResult) {
        WorkflowSnapshot document = engine.snapshot(engine.start("document-review", documentId,
                Map.of("documentId", documentId, "scanResult", scanResult)));
        ExampleSupport.signal(engine, document, "document.uploaded", Map.of());
        return engine.snapshot(document.instanceId());
    }

    private static List<String> businessKeys(List<WorkflowInstanceSummary> summaries) {
        return summaries.stream().map(WorkflowInstanceSummary::businessKey).sorted().toList();
    }
}
