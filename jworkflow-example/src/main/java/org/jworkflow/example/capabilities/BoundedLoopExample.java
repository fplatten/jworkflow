package org.jworkflow.example.capabilities;

import org.jworkflow.engine.StepContext;
import org.jworkflow.engine.StepResult;
import org.jworkflow.engine.WorkflowEngine;
import org.jworkflow.model.WorkflowSnapshot;

import java.util.Map;
import java.util.logging.Logger;

/**
 * A bounded loop: while the invoice is unpaid, send a reminder, at most three times. The loop exits when its
 * condition stops holding or when {@code maxIterations} is reached, whichever comes first.
 * Workflow: {@code workflows/payment-reminders.groovy}.
 */
public final class BoundedLoopExample {
    private static final Logger LOGGER = Logger.getLogger(BoundedLoopExample.class.getName());

    /**
     * What the example observed.
     * @param paid an invoice paid after the first reminder
     * @param unpaid an invoice that is never paid
     */
    record Outcome(WorkflowSnapshot paid, WorkflowSnapshot unpaid) {
    }

    private BoundedLoopExample() {
    }

    /**
     * Runs the example and logs what it shows.
     * @param args ignored
     */
    public static void main(String[] args) {
        Outcome outcome = run();
        LOGGER.info(() -> "invoice-1: " + outcome.paid().state() + " after "
                + outcome.paid().variables().get("remindersSent") + " reminder(s)");
        LOGGER.info(() -> "invoice-2: " + outcome.unpaid().state() + " after "
                + outcome.unpaid().variables().get("remindersSent") + " reminder(s)");
    }

    /**
     * Runs one invoice that gets paid and one that does not.
     * @return what the example observed
     */
    static Outcome run() {
        try (WorkflowEngine engine = WorkflowEngine.builder()
                .definitions(ExampleSupport.workflows("payment-reminders"))
                .stepHandler("reminder.send", BoundedLoopExample::sendReminder)
                .build()) {
            // Each "reminder.due" signal is a scheduler tick. The first one enters the loop.
            WorkflowSnapshot paid = start(engine, "invoice-1");
            ExampleSupport.signal(engine, paid, "reminder.due", Map.of());
            ExampleSupport.signal(engine, paid, "reminder.due", Map.of());
            ExampleSupport.signal(engine, paid, "invoice.paid", Map.of());

            WorkflowSnapshot unpaid = start(engine, "invoice-2");
            for (int tick = 0; tick < 6; tick++) {
                ExampleSupport.signal(engine, unpaid, "reminder.due", Map.of());
            }
            return new Outcome(engine.snapshot(paid.instanceId()), engine.snapshot(unpaid.instanceId()));
        }
    }

    private static WorkflowSnapshot start(WorkflowEngine engine, String invoiceId) {
        return engine.snapshot(engine.start("payment-reminders", invoiceId,
                Map.of("invoiceId", invoiceId, "paid", false, "remindersSent", 0)));
    }

    /** Sends a reminder, unless the signal that woke the step says the invoice has been paid. */
    private static StepResult sendReminder(StepContext context) {
        if (context.signal() != null && context.signal().eventType().equals("invoice.paid")) {
            return StepResult.success(Map.of("paid", true));
        }
        int sent = ((Number) context.variables().get("remindersSent")).intValue();
        return StepResult.success(Map.of("remindersSent", sent + 1));
    }
}
