package org.jworkflow.example.capabilities;

import org.jworkflow.definition.WorkflowDefinitionBuilder;
import org.jworkflow.definition.WorkflowDefinitionText;
import org.jworkflow.dsl.GroovyWorkflowDslCompiler;
import org.jworkflow.engine.StepResult;
import org.jworkflow.engine.WorkflowEngine;
import org.jworkflow.model.WorkflowDefinition;
import org.jworkflow.model.WorkflowSnapshot;

import java.util.Map;
import java.util.logging.Logger;

/**
 * Defines one workflow in the Groovy DSL and again with the Java {@link WorkflowDefinitionBuilder}, and shows that
 * both produce the same model and behave the same. Every other example uses the Groovy DSL only.
 */
public final class DefinitionStylesExample {
    private static final Logger LOGGER = Logger.getLogger(DefinitionStylesExample.class.getName());

    /**
     * What the example observed.
     * @param groovy the definition compiled from {@code workflows/expense-approval.groovy}
     * @param java the definition built in Java
     * @param fromGroovy final state of an instance run on the Groovy definition
     * @param fromJava final state of an instance run on the Java definition
     */
    record Outcome(WorkflowDefinition groovy, WorkflowDefinition java,
                   WorkflowSnapshot fromGroovy, WorkflowSnapshot fromJava) {
    }

    private DefinitionStylesExample() {
    }

    /**
     * Runs the example and logs what it shows.
     * @param args ignored
     */
    public static void main(String[] args) {
        Outcome outcome = run();
        LOGGER.info(() -> "Groovy checksum: " + outcome.groovy().checksum());
        LOGGER.info(() -> "Java checksum:   " + outcome.java().checksum());
        LOGGER.info(() -> "Same nodes: " + outcome.groovy().nodes().equals(outcome.java().nodes()));
        LOGGER.info(() -> "Metadata: " + outcome.groovy().metadata());
        LOGGER.info(() -> "Groovy instance: " + outcome.fromGroovy().state() + " " + outcome.fromGroovy().status());
        LOGGER.info(() -> "Java instance:   " + outcome.fromJava().state() + " " + outcome.fromJava().status());
    }

    /**
     * Compiles both definitions and runs one instance on each.
     * @return what the example observed
     */
    static Outcome run() {
        // 1. Groovy: the source is parsed by a deny-by-default validator, never executed.
        WorkflowDefinitionText text = ExampleSupport.workflows("expense-approval").load().get(0);
        WorkflowDefinition groovy = new GroovyWorkflowDslCompiler().compile(text);

        // 2. Java: the same graph, node by node. The DSL compiler records where the source came from as
        //    "source" metadata, and metadata is part of the checksum, so the Java twin records the same location.
        WorkflowDefinition java = WorkflowDefinitionBuilder.workflow("expense-approval")
                .version("1.0.0")
                .metadata("source", text.location())
                .correlateBy("expenseId")
                .startAt("submit")
                .step("submit", step -> step.action("expense.submit").onSuccess("awaitApproval"))
                .waitFor("awaitApproval", wait -> wait
                        .event("expense.approved")
                        .correlateBy("expenseId")
                        .then("approved"))
                .end("approved")
                .build();

        return new Outcome(groovy, java, execute(groovy, "expense-g1"), execute(java, "expense-j1"));
    }

    private static WorkflowSnapshot execute(WorkflowDefinition definition, String expenseId) {
        try (WorkflowEngine engine = WorkflowEngine.builder()
                .definition(definition)
                .stepHandler("expense.submit", context -> StepResult.success(Map.of("submitted", true)))
                .build()) {
            WorkflowSnapshot started = engine.snapshot(
                    engine.start("expense-approval", expenseId, Map.of("expenseId", expenseId, "amount", 42)));
            // A signal runs the current step ("submit"); the instance then waits for the approval.
            ExampleSupport.signal(engine, started, "expense.submitted", Map.of());
            ExampleSupport.signal(engine, started, "expense.approved", Map.of("approvedBy", "manager-7"));
            return engine.snapshot(started.instanceId());
        }
    }
}
