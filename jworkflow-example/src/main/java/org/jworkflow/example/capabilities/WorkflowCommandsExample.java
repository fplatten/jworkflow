package org.jworkflow.example.capabilities;

import org.jworkflow.engine.CancelWorkflowCommand;
import org.jworkflow.engine.ResumeWorkflowCommand;
import org.jworkflow.engine.RetryFailedStepCommand;
import org.jworkflow.engine.SignalWorkflowCommand;
import org.jworkflow.engine.StartWorkflowCommand;
import org.jworkflow.engine.StartWorkflowResult;
import org.jworkflow.engine.WorkflowCommandMetadata;
import org.jworkflow.engine.WorkflowCommandResult;
import org.jworkflow.engine.WorkflowCommandStatus;
import org.jworkflow.engine.WorkflowDefinitionNotFoundException;
import org.jworkflow.engine.WorkflowEngine;
import org.jworkflow.engine.WorkflowIdempotencyConflictException;
import org.jworkflow.engine.WorkflowInstanceNotFoundException;
import org.jworkflow.engine.WorkflowInvalidStateException;
import org.jworkflow.model.WorkflowInstanceId;
import org.jworkflow.model.WorkflowSnapshot;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.logging.Logger;

/**
 * The command API: typed {@code Start/Signal/Cancel/Resume/RetryFailedStep} commands with
 * {@link WorkflowCommandMetadata}, idempotency keys that make a repeated command return its original result, and
 * the typed exceptions for conflicting or invalid commands. Workflow: {@code workflows/subscription.groovy}.
 */
public final class WorkflowCommandsExample {
    private static final Logger LOGGER = Logger.getLogger(WorkflowCommandsExample.class.getName());
    private static final String WORKFLOW = "subscription";

    /**
     * What the example observed.
     * @param repeatedStartIsSameInstance whether repeating the start command returned the first instance
     * @param repeatedStartFlagged whether that repeat was marked as an idempotent repeat
     * @param repeatedSignalFlagged whether repeating the signal command was marked as an idempotent repeat
     * @param cancel status of the first cancel command
     * @param secondCancel status of cancelling again
     * @param resumeRunning status of resuming an instance that is already running
     * @param canceled final state of the canceled subscription
     * @param rejections the exception type each invalid command raised, by description
     */
    record Outcome(boolean repeatedStartIsSameInstance, boolean repeatedStartFlagged, boolean repeatedSignalFlagged,
                   WorkflowCommandStatus cancel, WorkflowCommandStatus secondCancel,
                   WorkflowCommandStatus resumeRunning, WorkflowSnapshot canceled, Map<String, String> rejections) {
    }

    private WorkflowCommandsExample() {
    }

    /**
     * Runs the example and logs what it shows.
     * @param args ignored
     */
    public static void main(String[] args) {
        Outcome outcome = run();
        LOGGER.info(() -> "Repeated start returned the same instance: " + outcome.repeatedStartIsSameInstance()
                + " (idempotent repeat: " + outcome.repeatedStartFlagged() + ")");
        LOGGER.info(() -> "Repeated signal was an idempotent repeat: " + outcome.repeatedSignalFlagged());
        LOGGER.info(() -> "Cancel: " + outcome.cancel() + ", cancel again: " + outcome.secondCancel()
                + ", final status " + outcome.canceled().status());
        LOGGER.info(() -> "Resume while running: " + outcome.resumeRunning());
        outcome.rejections().forEach((command, error) -> LOGGER.info(() -> command + " -> " + error));
    }

    /**
     * Sends a sequence of commands to two subscriptions.
     * @return what the example observed
     */
    static Outcome run() {
        try (WorkflowEngine engine = WorkflowEngine.builder()
                .definitions(ExampleSupport.workflows(WORKFLOW))
                .build()) {
            // An idempotency key identifies a command. Sending it again returns the original result.
            StartWorkflowCommand start = new StartWorkflowCommand(WORKFLOW, "1.0.0", "sub-1",
                    Map.of("subscriptionId", "sub-1", "plan", "monthly"), metadata("start-sub-1", null, "sub-1"));
            StartWorkflowResult first = engine.start(start);
            StartWorkflowResult repeat = engine.start(start);
            WorkflowInstanceId id = first.workflowInstanceId();

            SignalWorkflowCommand activate = new SignalWorkflowCommand(id,
                    ExampleSupport.signal("subscription.activated", "sub-1", Map.of("activatedBy", "billing")),
                    metadata("activate-sub-1", id, "sub-1"));
            engine.signal(activate);
            WorkflowCommandResult repeatedSignal = engine.signal(activate);

            // Resuming an instance that is running changes nothing.
            WorkflowCommandResult resumeRunning = engine.resume(
                    new ResumeWorkflowCommand(id, metadata(null, id, "sub-1")));

            // Cancel ends the workflow; cancelling again is a no-op.
            WorkflowCommandResult cancel = engine.cancel(new CancelWorkflowCommand(id, metadata(null, id, "sub-1")));
            WorkflowCommandResult secondCancel =
                    engine.cancel(new CancelWorkflowCommand(id, metadata(null, id, "sub-1")));

            Map<String, String> rejections = new LinkedHashMap<>();
            // The same key with different content is a conflict, not a repeat.
            rejections.put("reuse a start key for other content", errorOf(() -> engine.start(
                    new StartWorkflowCommand(WORKFLOW, "1.0.0", "sub-1",
                            Map.of("subscriptionId", "sub-1", "plan", "yearly"),
                            metadata("start-sub-1", null, "sub-1")))));
            rejections.put("resume a canceled workflow", errorOf(() -> engine.resume(
                    new ResumeWorkflowCommand(id, metadata(null, id, "sub-1")))));
            rejections.put("retry a step of a workflow that has not failed", errorOf(() -> engine.retryFailedStep(
                    new RetryFailedStepCommand(id, "active", metadata(null, id, "sub-1")))));
            rejections.put("signal an unknown instance", errorOf(() -> engine.signal(new SignalWorkflowCommand(
                    WorkflowInstanceId.random(), ExampleSupport.signal("subscription.ended", "sub-9", Map.of()),
                    metadata(null, null, "sub-9")))));
            rejections.put("start an unknown workflow", errorOf(() -> engine.start(new StartWorkflowCommand(
                    "no-such-workflow", null, "x-1", Map.of(), metadata(null, null, "x-1")))));

            return new Outcome(
                    repeat.workflowInstanceId().equals(id), repeat.idempotentRepeat(),
                    repeatedSignal.idempotentRepeat(), cancel.status(), secondCancel.status(),
                    resumeRunning.status(), engine.snapshot(id), rejections);
        }
    }

    /** Full command metadata: who asked, from where, with which correlation and idempotency key. */
    private static WorkflowCommandMetadata metadata(String idempotencyKey, WorkflowInstanceId id, String businessKey) {
        return new WorkflowCommandMetadata(UUID.randomUUID(), idempotencyKey, WORKFLOW, null, id, businessKey,
                businessKey, null, "trace-" + businessKey, null, "billing-service", "operator-3", Instant.now(),
                Map.of());
    }

    private static String errorOf(Supplier<?> command) {
        try {
            command.get();
            return "accepted";
        } catch (WorkflowIdempotencyConflictException | WorkflowInvalidStateException
                 | WorkflowInstanceNotFoundException | WorkflowDefinitionNotFoundException expected) {
            return expected.getClass().getSimpleName();
        }
    }
}
