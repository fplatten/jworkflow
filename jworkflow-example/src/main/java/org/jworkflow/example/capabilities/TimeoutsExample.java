package org.jworkflow.example.capabilities;

import org.jworkflow.engine.StepResult;
import org.jworkflow.engine.WorkflowEngine;
import org.jworkflow.events.WorkflowEvent;
import org.jworkflow.model.WorkflowSnapshot;
import org.jworkflow.model.WorkflowStatus;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Logger;

/**
 * Timeouts on steps and waits: an emit-only timeout that announces an SLA breach and leaves the workflow where it
 * is, a wait timeout that moves on, and a step timeout that moves on and emits an event.
 * Workflow: {@code workflows/support-ticket.groovy}.
 *
 * <p>Timeouts are durable timers. This example uses SQLite with an {@link ExampleClock}, so a two-day timeout
 * fires as soon as the clock passes it.
 */
public final class TimeoutsExample {
    private static final Logger LOGGER = Logger.getLogger(TimeoutsExample.class.getName());

    /**
     * What the example observed.
     * @param afterSlaBreach the first ticket just after its triage SLA passed
     * @param autoClosed the first ticket after the customer never replied
     * @param escalated the second ticket after resolution took too long
     * @param emittedEvents names of the timeout events the engine published, in order
     */
    record Outcome(WorkflowSnapshot afterSlaBreach, WorkflowSnapshot autoClosed, WorkflowSnapshot escalated,
                   List<String> emittedEvents) {
    }

    private TimeoutsExample() {
    }

    /**
     * Runs the example in a temporary directory and logs what it shows.
     * @param args ignored
     */
    public static void main(String[] args) {
        Outcome outcome = run(ExampleSupport.temporaryDirectory("jworkflow-timeouts-"));
        LOGGER.info(() -> "ticket-1 after the SLA: " + outcome.afterSlaBreach().state() + " "
                + outcome.afterSlaBreach().status());
        LOGGER.info(() -> "ticket-1 without a reply: " + outcome.autoClosed().state());
        LOGGER.info(() -> "ticket-2 unresolved: " + outcome.escalated().state());
        LOGGER.info(() -> "Timeout events: " + outcome.emittedEvents());
    }

    /**
     * Runs two support tickets and lets their timeouts fire.
     * @param directory directory for the SQLite database
     * @return what the example observed
     */
    static Outcome run(Path directory) {
        ExampleClock clock = new ExampleClock(Instant.parse("2026-01-05T09:00:00Z"));
        List<String> timeoutEvents = new CopyOnWriteArrayList<>();
        try (WorkflowEngine engine = ExampleSupport.sqlite(directory, "timeouts.sqlite")
                .clock(clock)
                .timerPollIntervalMillis(20)
                .definitions(ExampleSupport.workflows("support-ticket"))
                .stepHandler("ticket.triage", context -> StepResult.success(Map.of("priority", "normal")))
                .stepHandler("ticket.resolve", context -> StepResult.success())
                .eventPublisher(event -> recordTimeoutEvents(event, timeoutEvents))
                .build()) {

            // ticket-1: nobody triages it within four hours. The SLA event is published; the ticket stays put.
            WorkflowSnapshot first = start(engine, "ticket-1");
            clock.advance(Duration.ofHours(5));
            ExampleSupport.awaitTrue(() -> timeoutEvents.contains("ticket.sla_breached"), "the SLA breach");
            WorkflowSnapshot afterSlaBreach = engine.snapshot(first.instanceId());

            // Triage happens late; the ticket waits for the customer, who never replies.
            ExampleSupport.signal(engine, first, "ticket.assigned", Map.of());
            clock.advance(Duration.ofDays(3));
            WorkflowSnapshot autoClosed = ExampleSupport.await(() -> engine.snapshot(first.instanceId()),
                    snapshot -> snapshot.status() == WorkflowStatus.COMPLETED, "ticket-1 to close");

            // ticket-2: the customer replies, but nobody resolves it within eight hours.
            WorkflowSnapshot second = start(engine, "ticket-2");
            ExampleSupport.signal(engine, second, "ticket.assigned", Map.of());
            ExampleSupport.signal(engine, second, "customer.replied", Map.of("reply", "Still broken"));
            clock.advance(Duration.ofHours(9));
            WorkflowSnapshot escalated = ExampleSupport.await(() -> engine.snapshot(second.instanceId()),
                    snapshot -> snapshot.status() == WorkflowStatus.COMPLETED, "ticket-2 to escalate");

            return new Outcome(afterSlaBreach, autoClosed, escalated, List.copyOf(timeoutEvents));
        }
    }

    private static WorkflowSnapshot start(WorkflowEngine engine, String ticketId) {
        return engine.snapshot(engine.start("support-ticket", ticketId, Map.of("ticketId", ticketId)));
    }

    private static void recordTimeoutEvents(WorkflowEvent event, List<String> timeoutEvents) {
        String name = event.eventName().value();
        if (name.equals("ticket.sla_breached") || name.equals("ticket.escalated") || name.equals("timer.fired")) {
            timeoutEvents.add(name);
        }
    }
}
