package org.jworkflow.example.capabilities;

import org.jworkflow.definition.DefinitionActivationException;
import org.jworkflow.definition.WorkflowDefinitionSource;
import org.jworkflow.definition.WorkflowDefinitionText;
import org.jworkflow.dsl.DslCompilationException;
import org.jworkflow.dsl.GroovyWorkflowDslCompiler;
import org.jworkflow.engine.StartWorkflowCommand;
import org.jworkflow.engine.StepResult;
import org.jworkflow.engine.WorkflowCommandMetadata;
import org.jworkflow.engine.WorkflowEngine;
import org.jworkflow.engine.WorkflowEngineBuilder;
import org.jworkflow.model.WorkflowSnapshot;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.logging.Logger;

/**
 * Definition versions and activation. Two versions of {@code discount-policy} are registered side by side; a start
 * without a version uses the latest and a start can pin an older one. A replacement that fails validation is
 * rejected and the last good definition stays active. Groovy that uses a forbidden construct is reported with
 * diagnostics. Workflows: {@code workflows/discount-policy-v1.groovy} and {@code workflows/discount-policy-v2.groovy}.
 */
public final class DefinitionLifecycleExample {
    private static final Logger LOGGER = Logger.getLogger(DefinitionLifecycleExample.class.getName());

    /** Version 2.0.0 again, with a route to a node that does not exist. */
    private static final String BROKEN_V2 = """
            workflow("discount-policy") {
                version "2.0.0"
                start at: "applyDiscount"
                step("applyDiscount") {
                    action "ApplyFlatDiscount"
                    onSuccess goTo: "nowhere"
                }
                end("priced")
            }
            """;

    /** Not a declarative definition: the DSL never runs code like this. */
    private static final String UNSAFE = """
            workflow("discount-policy") {
                version "3.0.0"
                start at: "priced"
                System.exit(1)
                end("priced")
            }
            """;

    /**
     * What the example observed.
     * @param latest an order started without a version
     * @param pinned an order started on version 1.0.0
     * @param rejectedReplacement the validation errors that rejected the broken replacement
     * @param afterRejection an order started after the rejection, still on the good version 2.0.0
     * @param diagnostics the DSL diagnostics for the unsafe source, as {@code code at line:column (message)}
     */
    record Outcome(WorkflowSnapshot latest, WorkflowSnapshot pinned, List<String> rejectedReplacement,
                   WorkflowSnapshot afterRejection, List<String> diagnostics) {
    }

    private DefinitionLifecycleExample() {
    }

    /**
     * Runs the example and logs what it shows.
     * @param args ignored
     */
    public static void main(String[] args) {
        Outcome outcome = run();
        LOGGER.info(() -> "No version given: " + outcome.latest().workflowVersion() + ", discount "
                + outcome.latest().variables().get("discount"));
        LOGGER.info(() -> "Pinned to 1.0.0: " + outcome.pinned().workflowVersion() + ", discount "
                + outcome.pinned().variables().get("discount"));
        LOGGER.info(() -> "Replacement rejected: " + outcome.rejectedReplacement());
        LOGGER.info(() -> "After the rejection: " + outcome.afterRejection().workflowVersion()
                + " revision " + outcome.afterRejection().workflowRevision());
        LOGGER.info(() -> "Unsafe source diagnostics: " + outcome.diagnostics());
    }

    /**
     * Registers both versions, tries a broken replacement and an unsafe source, and prices three orders.
     * @return what the example observed
     */
    static Outcome run() {
        WorkflowEngineBuilder builder = WorkflowEngine.builder()
                .definitions(ExampleSupport.workflows("discount-policy-v1", "discount-policy-v2"))
                .stepHandler("ApplyFlatDiscount", context -> StepResult.success(Map.of("discount", new BigDecimal("5"))))
                .stepHandler("ApplyTieredDiscount", context ->
                        StepResult.success(Map.of("discount", new BigDecimal("12.5"))));

        // Activation validates first; a rejected replacement leaves the registered version untouched.
        List<String> rejected;
        try {
            builder.definitions(inline("inline:discount-policy-v2-broken", BROKEN_V2));
            rejected = List.of();
        } catch (DefinitionActivationException expected) {
            rejected = expected.result().errors();
        }

        // Compiling directly reports each problem with its position in the source.
        List<String> diagnostics;
        try {
            new GroovyWorkflowDslCompiler().compile(new WorkflowDefinitionText("inline:unsafe", UNSAFE));
            diagnostics = List.of();
        } catch (DslCompilationException expected) {
            diagnostics = expected.diagnostics().stream()
                    .map(diagnostic -> diagnostic.code() + " at " + diagnostic.position().line() + ":"
                            + diagnostic.position().column() + " (" + diagnostic.message() + ")")
                    .toList();
        }

        try (WorkflowEngine engine = builder.build()) {
            return new Outcome(
                    price(engine, "order-1", null),
                    price(engine, "order-2", "1.0.0"),
                    rejected,
                    price(engine, "order-3", null),
                    diagnostics);
        }
    }

    /** A definition source does not have to be a file: here it is a string. */
    private static WorkflowDefinitionSource inline(String location, String groovy) {
        return () -> List.of(new WorkflowDefinitionText(location, groovy));
    }

    private static WorkflowSnapshot price(WorkflowEngine engine, String orderId, String version) {
        WorkflowSnapshot order = engine.start(new StartWorkflowCommand("discount-policy", version, orderId,
                Map.of("orderId", orderId, "amount", 800),
                WorkflowCommandMetadata.defaults("discount-policy", version, null, orderId))).snapshot();
        ExampleSupport.signal(engine, order, "order.priced", Map.of());
        return engine.snapshot(order.instanceId());
    }
}
