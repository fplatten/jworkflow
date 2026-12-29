package org.jworkflow.example.capabilities;

import org.jworkflow.engine.StepResult;
import org.jworkflow.engine.WorkflowEngine;
import org.jworkflow.events.WorkflowEvent;
import org.jworkflow.model.WorkflowSnapshot;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Logger;

/**
 * Fork and join. Entering the fork publishes a {@code branch.started} event per branch, carrying the
 * {@code forkExecutionId}; the instance waits at the join. Workers (here, plain code) do each branch's work and
 * report back with a signal carrying the {@code branch} and {@code forkExecutionId} headers. When every required
 * branch is in, the join emits {@code order.packed} and moves on. Workflow: {@code workflows/order-packing.groovy}.
 */
public final class ForkJoinExample {
    private static final Logger LOGGER = Logger.getLogger(ForkJoinExample.class.getName());

    /**
     * What the example observed.
     * @param branchesStarted the {@code branch} header of each {@code branch.started} event, in the order the
     *                        branches are declared
     * @param afterFirstBranch the order after one branch reported, plus one report with a stale fork id
     * @param finished the order after both branches reported
     * @param joinEmitted whether the join published {@code order.packed}
     */
    record Outcome(List<String> branchesStarted, WorkflowSnapshot afterFirstBranch, WorkflowSnapshot finished,
                   boolean joinEmitted) {
    }

    private ForkJoinExample() {
    }

    /**
     * Runs the example and logs what it shows.
     * @param args ignored
     */
    public static void main(String[] args) {
        Outcome outcome = run();
        LOGGER.info(() -> "Branches started: " + outcome.branchesStarted());
        LOGGER.info(() -> "After one branch: " + outcome.afterFirstBranch().state());
        LOGGER.info(() -> "After both branches: " + outcome.finished().state() + " "
                + outcome.finished().status() + ", order.packed published: " + outcome.joinEmitted());
    }

    /**
     * Packs one order with two parallel branches.
     * @return what the example observed
     */
    static Outcome run() {
        List<WorkflowEvent> published = new CopyOnWriteArrayList<>();
        try (WorkflowEngine engine = WorkflowEngine.builder()
                .definitions(ExampleSupport.workflows("order-packing"))
                .stepHandler("order.ship", context -> StepResult.success(Map.of("carrier", "parcel-co")))
                .eventPublisher(published::add)
                .build()) {
            // A fork at the start node runs as soon as the instance starts.
            WorkflowSnapshot order = engine.snapshot(
                    engine.start("order-packing", "order-77", Map.of("orderId", "order-77")));
            List<WorkflowEvent> branches = published.stream()
                    .filter(event -> event.eventName().value().equals("branch.started"))
                    .toList();

            // A report from an earlier fork execution is ignored.
            report(engine, order, "pick", "stale-fork-execution");
            WorkflowEvent pick = branch(branches, "pick");
            report(engine, order, "pick", pick.metadata().headers().get("forkExecutionId"));
            WorkflowSnapshot afterFirstBranch = engine.snapshot(order.instanceId());

            WorkflowEvent invoice = branch(branches, "invoice");
            report(engine, order, "invoice", invoice.metadata().headers().get("forkExecutionId"));

            return new Outcome(
                    branches.stream().map(event -> event.metadata().headers().get("branch")).toList(),
                    afterFirstBranch,
                    engine.snapshot(order.instanceId()),
                    published.stream().anyMatch(event -> event.eventName().value().equals("order.packed")));
        }
    }

    private static WorkflowEvent branch(List<WorkflowEvent> branches, String name) {
        return branches.stream()
                .filter(event -> name.equals(event.metadata().headers().get("branch")))
                .findFirst()
                .orElseThrow();
    }

    /** A worker reporting that its branch is done. */
    private static void report(WorkflowEngine engine, WorkflowSnapshot order, String branch, String forkExecutionId) {
        ExampleSupport.send(engine, order, ExampleSupport.signal("branch.completed", order.businessKey(),
                Map.of("branch", branch, "forkExecutionId", forkExecutionId), Map.of()));
    }
}
