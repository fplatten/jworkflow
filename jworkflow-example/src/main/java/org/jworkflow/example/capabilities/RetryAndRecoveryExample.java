package org.jworkflow.example.capabilities;

import org.jworkflow.engine.RetryFailedStepCommand;
import org.jworkflow.engine.StepContext;
import org.jworkflow.engine.StepResult;
import org.jworkflow.engine.WorkflowCommandMetadata;
import org.jworkflow.engine.WorkflowEngine;
import org.jworkflow.model.WorkflowSnapshot;
import org.jworkflow.model.WorkflowStatus;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;

/**
 * Automatic step retries with backoff, an {@code onFailure} route, and an operator repairing a FAILED workflow with
 * {@link RetryFailedStepCommand}. Workflow: {@code workflows/payment-capture.groovy}.
 *
 * <p>Retries wait on durable timers. This example uses SQLite with an {@link ExampleClock}, so the 30-second backoff
 * passes as soon as the clock is advanced.
 */
public final class RetryAndRecoveryExample {
    private static final Logger LOGGER = Logger.getLogger(RetryAndRecoveryExample.class.getName());
    private static final Duration BACKOFF = Duration.ofSeconds(30);

    /**
     * What the example observed.
     * @param recovered a payment whose gateway failed twice, then succeeded on the third automatic attempt
     * @param recoveredAttempts gateway calls made for that payment
     * @param exhausted the second payment after its three automatic attempts failed
     * @param repaired the second payment after the operator retried it
     * @param repairedAttempts gateway calls made for the second payment
     */
    record Outcome(WorkflowSnapshot recovered, int recoveredAttempts, WorkflowSnapshot exhausted,
                   WorkflowSnapshot repaired, int repairedAttempts) {
    }

    private RetryAndRecoveryExample() {
    }

    /**
     * Runs the example in a temporary directory and logs what it shows.
     * @param args ignored
     */
    public static void main(String[] args) {
        Outcome outcome = run(ExampleSupport.temporaryDirectory("jworkflow-retry-"));
        LOGGER.info(() -> "pay-1 after " + outcome.recoveredAttempts() + " attempts: "
                + outcome.recovered().state() + " " + outcome.recovered().status());
        LOGGER.info(() -> "pay-2 after automatic retries: " + outcome.exhausted().state() + " "
                + outcome.exhausted().status());
        LOGGER.info(() -> "pay-2 after operator retry (" + outcome.repairedAttempts() + " attempts): "
                + outcome.repaired().state() + " " + outcome.repaired().status());
    }

    /**
     * Runs two payments against a flaky gateway.
     * @param directory directory for the SQLite database
     * @return what the example observed
     */
    static Outcome run(Path directory) {
        ExampleClock clock = new ExampleClock(Instant.parse("2026-01-05T09:00:00Z"));
        PaymentGateway gateway = new PaymentGateway(Map.of("pay-1", 2, "pay-2", 3));
        Set<String> customersWithoutEmail = Set.of("pay-2");
        try (WorkflowEngine engine = ExampleSupport.sqlite(directory, "retry.sqlite")
                .clock(clock)
                .timerPollIntervalMillis(20)
                .definitions(ExampleSupport.workflows("payment-capture"))
                .stepHandler("payment.capture", gateway::capture)
                .stepHandler("receipt.send", context -> customersWithoutEmail.contains(context.businessKey())
                        ? StepResult.failure("receipt.no_email", "Customer has no email address")
                        : StepResult.success(Map.of("receiptSent", true)))
                .build()) {

            // pay-1: the first attempt fails, and the workflow WAITs for its retry timer.
            WorkflowSnapshot first = start(engine, "pay-1");
            ExampleSupport.signal(engine, first, "payment.requested", Map.of());
            for (int retry = 0; retry < 2; retry++) {
                clock.advance(BACKOFF);
                int expectedCalls = retry + 2;
                ExampleSupport.awaitTrue(() -> gateway.calls("pay-1") == expectedCalls, "retry " + expectedCalls);
            }
            ExampleSupport.await(() -> engine.snapshot(first.instanceId()),
                    snapshot -> snapshot.state().equals("sendReceipt") && snapshot.status() == WorkflowStatus.RUNNING,
                    "pay-1 to be captured");
            ExampleSupport.signal(engine, first, "receipt.requested", Map.of());
            WorkflowSnapshot recovered = engine.snapshot(first.instanceId());

            // pay-2: all three automatic attempts fail. With no onFailure route the workflow is FAILED.
            WorkflowSnapshot second = start(engine, "pay-2");
            ExampleSupport.signal(engine, second, "payment.requested", Map.of());
            clock.advance(BACKOFF);
            ExampleSupport.awaitTrue(() -> gateway.calls("pay-2") == 2, "pay-2 second attempt");
            clock.advance(BACKOFF);
            WorkflowSnapshot exhausted = ExampleSupport.await(() -> engine.snapshot(second.instanceId()),
                    snapshot -> snapshot.status() == WorkflowStatus.FAILED, "pay-2 to fail");

            // The gateway is fixed; an operator retries the failed step. It runs at once, with a fresh retry budget.
            gateway.fix("pay-2");
            engine.retryFailedStep(new RetryFailedStepCommand(second.instanceId(), "capturePayment",
                    WorkflowCommandMetadata.defaults("payment-capture", null, second.instanceId(), "pay-2")));
            // The receipt step fails, and its onFailure route still completes the workflow.
            ExampleSupport.signal(engine, second, "receipt.requested", Map.of());
            WorkflowSnapshot repaired = engine.snapshot(second.instanceId());

            return new Outcome(recovered, gateway.calls("pay-1"), exhausted, repaired, gateway.calls("pay-2"));
        }
    }

    private static WorkflowSnapshot start(WorkflowEngine engine, String paymentId) {
        return engine.snapshot(engine.start("payment-capture", paymentId,
                Map.of("paymentId", paymentId, "amount", 250)));
    }

    /** A gateway that fails a set number of times per payment. Steps can run on the timer thread. */
    private static final class PaymentGateway {
        private final Map<String, Integer> failuresLeft;
        private final Map<String, Integer> calls = new ConcurrentHashMap<>();

        PaymentGateway(Map<String, Integer> failures) {
            this.failuresLeft = new ConcurrentHashMap<>(failures);
        }

        StepResult capture(StepContext context) {
            calls.merge(context.businessKey(), 1, Integer::sum);
            if (failuresLeft.getOrDefault(context.businessKey(), 0) > 0) {
                failuresLeft.merge(context.businessKey(), -1, Integer::sum);
                return StepResult.failure("gateway.unavailable", "Payment gateway did not respond");
            }
            return StepResult.success(Map.of("captured", true));
        }

        int calls(String paymentId) {
            return calls.getOrDefault(paymentId, 0);
        }

        void fix(String paymentId) {
            failuresLeft.put(paymentId, 0);
        }
    }
}
