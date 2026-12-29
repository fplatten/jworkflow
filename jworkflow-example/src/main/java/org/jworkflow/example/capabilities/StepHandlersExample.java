package org.jworkflow.example.capabilities;

import org.jworkflow.engine.StepContext;
import org.jworkflow.engine.StepResult;
import org.jworkflow.engine.WorkflowEngine;
import org.jworkflow.model.WorkflowSnapshot;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.logging.Logger;

/**
 * Step handlers ({@code StepHandler}): plain Java functions that receive a {@link StepContext} (instance, step, variables, signal) and
 * return a {@link StepResult}. Success can add variables; failure takes the step's {@code onFailure} route.
 * Workflow: {@code workflows/invoice-processing.groovy}.
 */
public final class StepHandlersExample {
    private static final Logger LOGGER = Logger.getLogger(StepHandlersExample.class.getName());
    private static final BigDecimal CREDIT_LIMIT = new BigDecimal("1000");

    /**
     * What the example observed.
     * @param small an invoice within the credit limit
     * @param large an invoice over the credit limit
     * @param empty an invoice without lines, whose handler throws
     */
    record Outcome(WorkflowSnapshot small, WorkflowSnapshot large, WorkflowSnapshot empty) {
    }

    private StepHandlersExample() {
    }

    /**
     * Runs the example and logs what it shows.
     * @param args ignored
     */
    public static void main(String[] args) {
        Outcome outcome = run();
        for (WorkflowSnapshot invoice : List.of(outcome.small(), outcome.large(), outcome.empty())) {
            LOGGER.info(() -> invoice.businessKey() + " -> " + invoice.state() + " (total "
                    + invoice.variables().get("total") + ")");
        }
    }

    /**
     * Runs three invoices through the workflow.
     * @return what the example observed
     */
    static Outcome run() {
        try (WorkflowEngine engine = WorkflowEngine.builder()
                .definitions(ExampleSupport.workflows("invoice-processing"))
                .stepHandler("invoice.calculate", StepHandlersExample::calculateTotals)
                .stepHandler("credit.check", StepHandlersExample::checkCredit)
                .build()) {
            return new Outcome(
                    process(engine, "invoice-1", List.of(120, 380)),
                    process(engine, "invoice-2", List.of(900, 450)),
                    process(engine, "invoice-3", List.of()));
        }
    }

    private static WorkflowSnapshot process(WorkflowEngine engine, String invoiceId, List<Integer> lines) {
        WorkflowSnapshot invoice = engine.snapshot(
                engine.start("invoice-processing", invoiceId, Map.of("invoiceId", invoiceId, "lines", lines)));
        // Each signal runs the step the instance is at: first calculateTotals, then checkCredit.
        ExampleSupport.signal(engine, invoice, "invoice.submitted", Map.of());
        ExampleSupport.signal(engine, invoice, "invoice.reviewed", Map.of());
        return engine.snapshot(invoice.instanceId());
    }

    /** Adds up the invoice lines; the returned variables are merged into the workflow. */
    private static StepResult calculateTotals(StepContext context) {
        List<?> lines = (List<?>) context.variables().get("lines");
        if (lines.isEmpty()) {
            // An exception is treated like a failed result: the step takes its onFailure route.
            throw new IllegalArgumentException("Invoice " + context.businessKey() + " has no lines");
        }
        BigDecimal total = lines.stream()
                .map(line -> new BigDecimal(line.toString()))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        return StepResult.success(Map.of("total", total));
    }

    /** Fails with an error code when the total is over the credit limit. */
    private static StepResult checkCredit(StepContext context) {
        BigDecimal total = (BigDecimal) context.variables().get("total");
        if (total.compareTo(CREDIT_LIMIT) > 0) {
            return StepResult.failure("credit.limit_exceeded", "Total " + total + " is over " + CREDIT_LIMIT);
        }
        return StepResult.success(Map.of("approvedAmount", total));
    }
}
