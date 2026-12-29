package org.jworkflow.example.capabilities;

import org.jworkflow.engine.StepResult;
import org.jworkflow.engine.WorkflowEngine;
import org.jworkflow.events.EventPublisher;
import org.jworkflow.events.WorkflowEvent;
import org.jworkflow.model.WorkflowSnapshot;
import org.jworkflow.model.WorkflowStatus;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Logger;

/**
 * Event-driven workflows. Publishing {@code account.requested} starts {@code account-opening}, which declares
 * {@code start when:}. Its steps call registered listener objects through {@code run { ... }} blocks, and those
 * listeners publish the events that move the workflow on. {@code builder.startWorkflowOn(...)} then starts a
 * second workflow, {@code welcome-pack}, on {@code account.opened}.
 * Workflows: {@code workflows/account-opening.groovy} and {@code workflows/welcome-pack.groovy}.
 *
 * <p>Published events are processed on the engine's event thread, so the example waits for the outcome.
 */
public final class ListenersAndEventStartExample {
    private static final Logger LOGGER = Logger.getLogger(ListenersAndEventStartExample.class.getName());

    /**
     * What the example observed.
     * @param account the account-opening instance started by the event
     * @param welcomePack the welcome-pack instance started on {@code account.opened}
     * @param listenerCalls the listener methods called, in order
     */
    record Outcome(WorkflowSnapshot account, WorkflowSnapshot welcomePack, List<String> listenerCalls) {
    }

    private ListenersAndEventStartExample() {
    }

    /**
     * Runs the example and logs what it shows.
     * @param args ignored
     */
    public static void main(String[] args) {
        Outcome outcome = run();
        LOGGER.info(() -> "Listener calls: " + outcome.listenerCalls());
        LOGGER.info(() -> "account-opening: " + outcome.account().state() + ", account "
                + outcome.account().variables().get("accountNumber"));
        LOGGER.info(() -> "welcome-pack: " + outcome.welcomePack().state());
    }

    /**
     * Publishes one account request and waits for both workflows to finish.
     * @return what the example observed
     */
    static Outcome run() {
        List<String> calls = new CopyOnWriteArrayList<>();
        try (WorkflowEngine engine = WorkflowEngine.builder()
                .definitions(ExampleSupport.workflows("account-opening", "welcome-pack"))
                .startWorkflowOn("account.opened", "welcome-pack")
                .stepHandler("welcome_pack.send", context -> StepResult.success(Map.of("packSent", true)))
                .build()) {
            // Listeners are infrastructure objects. The DSL can only call them by their registered id.
            engine.registerListener("identityListener", new IdentityListener(engine, calls));
            engine.registerListener("accountListener", new AccountListener(engine, calls));

            // The workflow correlates by customerId, read from the event payload.
            engine.publish(WorkflowEvent.named("account.requested",
                    Map.of("customerId", "cust-5", "name", "Sam Example")));

            // The instances only exist once the event thread has processed the events.
            awaitCompleted(engine, "account-opening");
            awaitCompleted(engine, "welcome-pack");
            return new Outcome(engine.snapshot("account-opening", "cust-5"),
                    engine.snapshot("welcome-pack", "cust-5"), List.copyOf(calls));
        }
    }

    private static void awaitCompleted(WorkflowEngine engine, String workflowKey) {
        ExampleSupport.awaitTrue(() -> engine.context().getWorkflow(workflowKey, "cust-5")
                .map(snapshot -> snapshot.status() == WorkflowStatus.COMPLETED).orElse(false), workflowKey);
    }

    /** Verifies the customer, then reports the result as an event. */
    public static final class IdentityListener {
        private final EventPublisher events;
        private final List<String> calls;

        IdentityListener(EventPublisher events, List<String> calls) {
            this.events = events;
            this.calls = calls;
        }

        /**
         * Called by the {@code verifyIdentity} step.
         * @param event the event that brought the workflow to the step
         */
        public void verify(WorkflowEvent event) {
            calls.add("identityListener.verify(" + event.eventName().value() + ")");
            Map<?, ?> request = (Map<?, ?>) event.message().payload();
            events.publish(WorkflowEvent.named("kyc.verified",
                    Map.of("customerId", request.get("customerId"), "kycLevel", "standard")));
        }
    }

    /** Opens the account, then reports it as an event. */
    public static final class AccountListener {
        private final EventPublisher events;
        private final List<String> calls;

        AccountListener(EventPublisher events, List<String> calls) {
            this.events = events;
            this.calls = calls;
        }

        /**
         * Called by the {@code openAccount} step.
         * @param event the event that brought the workflow to the step
         */
        public void open(WorkflowEvent event) {
            calls.add("accountListener.open(" + event.eventName().value() + ")");
            Map<?, ?> verified = (Map<?, ?>) event.message().payload();
            events.publish(WorkflowEvent.named("account.opened",
                    Map.of("customerId", verified.get("customerId"), "accountNumber", "NL00-0001")));
        }
    }
}
