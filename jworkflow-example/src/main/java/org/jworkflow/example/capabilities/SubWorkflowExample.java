package org.jworkflow.example.capabilities;

import org.jworkflow.definition.DefinitionActivationException;
import org.jworkflow.engine.StepResult;
import org.jworkflow.engine.WorkflowEngine;
import org.jworkflow.events.WorkflowEvent;
import org.jworkflow.model.WorkflowSnapshot;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Logger;

/**
 * A parent workflow calling a child as a sub-workflow, with a pinned child version and an input mapping. The child
 * runs to completion inside the call: a COMPLETED child takes {@code onSuccess}; a FAILED child, or one that would
 * have to wait for an event (it is canceled), takes {@code onFailure}. Each route can emit an event.
 * Workflows: {@code workflows/loan-application.groovy} and {@code workflows/credit-check.groovy}.
 */
public final class SubWorkflowExample {
    private static final Logger LOGGER = Logger.getLogger(SubWorkflowExample.class.getName());

    /**
     * One loan application and its credit-check child.
     * @param parent final state of the loan application
     * @param child final state of the credit-check child
     */
    record Application(WorkflowSnapshot parent, WorkflowSnapshot child) {
    }

    /**
     * What the example observed.
     * @param childMustBeLoadedFirst the error when the parent is registered before its child
     * @param goodCredit a score the child approves
     * @param poorCredit a score the child declines, so it fails
     * @param flagged a score that sends the child to a wait, so it is canceled
     * @param routeEvents the success and failure events the calls emitted, in order
     */
    record Outcome(String childMustBeLoadedFirst, Application goodCredit, Application poorCredit,
                   Application flagged, List<String> routeEvents) {
    }

    private SubWorkflowExample() {
    }

    /**
     * Runs the example and logs what it shows.
     * @param args ignored
     */
    public static void main(String[] args) {
        Outcome outcome = run();
        LOGGER.info(() -> "Parent before child: " + outcome.childMustBeLoadedFirst());
        for (Application application : List.of(outcome.goodCredit(), outcome.poorCredit(), outcome.flagged())) {
            LOGGER.info(() -> application.parent().businessKey() + ": loan " + application.parent().state()
                    + ", credit check " + application.child().status());
        }
        LOGGER.info(() -> "Route events: " + outcome.routeEvents());
    }

    /**
     * Runs three applications with different credit scores.
     * @return what the example observed
     */
    static Outcome run() {
        String childMustBeLoadedFirst;
        try {
            WorkflowEngine.builder().definitions(ExampleSupport.workflows("loan-application"));
            childMustBeLoadedFirst = "accepted";
        } catch (DefinitionActivationException expected) {
            childMustBeLoadedFirst = String.join("; ", expected.result().errors());
        }

        List<String> routeEvents = new CopyOnWriteArrayList<>();
        try (WorkflowEngine engine = WorkflowEngine.builder()
                // The child is listed first, so the parent's reference to credit-check version 1 resolves.
                .definitions(ExampleSupport.workflows("credit-check", "loan-application"))
                .stepHandler("application.collect", context -> StepResult.success(Map.of("collected", true)))
                .stepHandler("credit.inquire", context -> StepResult.success(Map.of("inquiryRecorded", true)))
                .stepHandler("credit.decline", context ->
                        StepResult.failure("credit.declined", "Score " + context.variables().get("score")))
                .eventPublisher(event -> recordRouteEvent(event, routeEvents))
                .build()) {
            return new Outcome(childMustBeLoadedFirst,
                    apply(engine, "loan-1", 720),
                    apply(engine, "loan-2", 450),
                    apply(engine, "loan-3", 250),
                    List.copyOf(routeEvents));
        }
    }

    private static Application apply(WorkflowEngine engine, String applicationId, int creditScore) {
        WorkflowSnapshot application = engine.snapshot(engine.start("loan-application", applicationId,
                Map.of("applicationId", applicationId, "creditScore", creditScore, "applicant", "A. Person")));
        // The signal runs collectApplication; the sub-workflow call follows straight away.
        ExampleSupport.signal(engine, application, "application.submitted", Map.of());
        // The child shares the parent's business key.
        return new Application(engine.snapshot(application.instanceId()),
                engine.snapshot("credit-check", applicationId));
    }

    private static void recordRouteEvent(WorkflowEvent event, List<String> routeEvents) {
        String name = event.eventName().value();
        if (name.equals("credit.approved") || name.equals("credit.rejected")) {
            routeEvents.add(name);
        }
    }
}
