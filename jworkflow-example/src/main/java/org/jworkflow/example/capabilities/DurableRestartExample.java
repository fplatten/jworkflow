package org.jworkflow.example.capabilities;

import org.jworkflow.engine.WorkflowEngine;
import org.jworkflow.events.EventName;
import org.jworkflow.events.WorkflowEvent;
import org.jworkflow.model.WorkflowInstanceId;
import org.jworkflow.model.WorkflowSnapshot;
import org.jworkflow.model.WorkflowStatus;
import org.jworkflow.routing.WorkflowEventRoute;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.logging.Logger;

/**
 * Durability on SQLite. Each engine below stands for a separate process run against the same database file: the
 * first starts two trials and stops; the second has no definitions registered, reloads the persisted definition
 * revision and completes one trial from an event; the third starts after the 14-day timeout is due, and its timer
 * worker expires the other trial. Workflow: {@code workflows/trial-period.groovy}.
 */
public final class DurableRestartExample {
    private static final Logger LOGGER = Logger.getLogger(DurableRestartExample.class.getName());
    private static final Instant DAY_ONE = Instant.parse("2026-02-01T08:00:00Z");

    /**
     * What the example observed.
     * @param afterStart the second trial as the first process left it
     * @param converted the first trial, completed by the second process
     * @param expired the second trial, expired by the third process
     */
    record Outcome(WorkflowSnapshot afterStart, WorkflowSnapshot converted, WorkflowSnapshot expired) {
    }

    private DurableRestartExample() {
    }

    /**
     * Runs the example in a temporary directory and logs what it shows.
     * @param args ignored
     */
    public static void main(String[] args) {
        Outcome outcome = run(ExampleSupport.temporaryDirectory("jworkflow-restart-"));
        LOGGER.info(() -> "After the first process: " + outcome.afterStart().state() + " "
                + outcome.afterStart().status());
        LOGGER.info(() -> "acct-1 after a restart: " + outcome.converted().state()
                + ", plan " + outcome.converted().variables().get("plan"));
        LOGGER.info(() -> "acct-2 after 15 days: " + outcome.expired().state()
                + ", price " + outcome.expired().variables().get("monthlyPrice"));
    }

    /**
     * Runs three engine lifetimes against one database.
     * @param directory directory for the SQLite database
     * @return what the example observed
     */
    static Outcome run(Path directory) {
        WorkflowInstanceId first;
        WorkflowInstanceId second;
        WorkflowSnapshot afterStart;

        // Process 1: register the definition and start two trials. Nothing is kept in memory after close().
        try (WorkflowEngine engine = ExampleSupport.sqlite(directory, "trials.sqlite")
                .clock(new ExampleClock(DAY_ONE))
                .timerPolling(false)
                .definitions(ExampleSupport.workflows("trial-period"))
                .build()) {
            first = startTrial(engine, "acct-1");
            second = startTrial(engine, "acct-2");
            afterStart = engine.snapshot(second);
        }

        // Process 2, three days later: no definitions are registered; the persisted revision is loaded.
        try (WorkflowEngine engine = ExampleSupport.sqlite(directory, "trials.sqlite")
                .clock(new ExampleClock(DAY_ONE.plus(Duration.ofDays(3))))
                .timerPolling(false)
                .build()) {
            WorkflowEvent converted = WorkflowEvent.named("trial.converted", Map.of("plan", "annual"));
            engine.route(converted, WorkflowEventRoute.businessKey(
                    "trial-period", "acct-1", new EventName("trial.converted")));
        }

        // Process 3, fifteen days in: the timer worker finds the overdue timeout and fires it.
        try (WorkflowEngine engine = ExampleSupport.sqlite(directory, "trials.sqlite")
                .clock(new ExampleClock(DAY_ONE.plus(Duration.ofDays(15))))
                .timerPollIntervalMillis(20)
                .build()) {
            WorkflowSnapshot expired = ExampleSupport.await(() -> engine.snapshot(second),
                    snapshot -> snapshot.status() == WorkflowStatus.COMPLETED, "acct-2 to expire");
            return new Outcome(afterStart, engine.snapshot(first), expired);
        }
    }

    private static WorkflowInstanceId startTrial(WorkflowEngine engine, String accountId) {
        // Variables keep their exact types across restarts: BigDecimal stays BigDecimal.
        return engine.start("trial-period", accountId,
                Map.of("accountId", accountId, "monthlyPrice", new BigDecimal("9.99")));
    }
}
