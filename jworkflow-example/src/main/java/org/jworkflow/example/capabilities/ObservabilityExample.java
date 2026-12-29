package org.jworkflow.example.capabilities;

import org.jworkflow.engine.StepResult;
import org.jworkflow.engine.WorkflowEngine;
import org.jworkflow.model.WorkflowSnapshot;
import org.jworkflow.observability.CompositeWorkflowLifecycleObserver;
import org.jworkflow.observability.MetricsWorkflowLifecycleObserver;
import org.jworkflow.observability.SystemLoggerWorkflowLifecycleObserver;
import org.jworkflow.observability.WorkflowLifecycleEvent;
import org.jworkflow.observability.WorkflowLifecycleEventType;
import org.jworkflow.observability.WorkflowLifecycleObserver;
import org.jworkflow.observability.WorkflowMetrics;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Logger;

/**
 * Lifecycle observers: a custom {@link WorkflowLifecycleObserver}, {@link MetricsWorkflowLifecycleObserver} feeding
 * a {@link WorkflowMetrics} counter, and {@link SystemLoggerWorkflowLifecycleObserver}, combined with
 * {@link CompositeWorkflowLifecycleObserver}. An observer that throws cannot change workflow state.
 * Workflow: {@code workflows/invoice-processing.groovy}.
 */
public final class ObservabilityExample {
    private static final Logger LOGGER = Logger.getLogger(ObservabilityExample.class.getName());

    /**
     * What the example observed.
     * @param approved an invoice that was approved, despite an observer that throws on every event
     * @param rejected an invoice that was rejected
     * @param observed the lifecycle event types the custom observer saw, in order
     * @param metrics counter values from the metrics observer, by metric name
     */
    record Outcome(WorkflowSnapshot approved, WorkflowSnapshot rejected, List<WorkflowLifecycleEventType> observed,
                   Map<String, Integer> metrics) {
    }

    private ObservabilityExample() {
    }

    /**
     * Runs the example and logs what it shows.
     * @param args ignored
     */
    public static void main(String[] args) {
        Outcome outcome = run();
        LOGGER.info(() -> "Invoices: " + outcome.approved().state() + ", " + outcome.rejected().state());
        LOGGER.info(() -> "Observed: " + outcome.observed());
        LOGGER.info(() -> "Metrics: " + outcome.metrics());
    }

    /**
     * Runs two invoices with several observers attached.
     * @return what the example observed
     */
    static Outcome run() {
        List<WorkflowLifecycleEventType> observed = new CopyOnWriteArrayList<>();
        Map<String, Integer> counters = new ConcurrentHashMap<>();
        WorkflowMetrics metrics = (metric, tags) -> counters.merge(metric, 1, Integer::sum);
        WorkflowLifecycleObserver recording = event -> observed.add(event.type());
        WorkflowLifecycleObserver broken = ObservabilityExample::alwaysFails;

        try (WorkflowEngine engine = WorkflowEngine.builder()
                .definitions(ExampleSupport.workflows("invoice-processing"))
                .stepHandler("invoice.calculate", context -> StepResult.success(Map.of("total",
                        new BigDecimal(context.variables().get("amount").toString()))))
                .stepHandler("credit.check", context ->
                        ((BigDecimal) context.variables().get("total")).compareTo(new BigDecimal("1000")) > 0
                                ? StepResult.failure("credit.limit_exceeded", "Over the limit")
                                : StepResult.success())
                .lifecycleObserver(CompositeWorkflowLifecycleObserver.of(
                        recording,
                        new MetricsWorkflowLifecycleObserver(metrics),
                        // Writes each event to System.Logger "org.jworkflow.lifecycle" at INFO level.
                        new SystemLoggerWorkflowLifecycleObserver(),
                        broken))
                .build()) {
            return new Outcome(process(engine, "invoice-10", 300), process(engine, "invoice-11", 4_000),
                    List.copyOf(observed), new TreeMap<>(counters));
        }
    }

    private static WorkflowSnapshot process(WorkflowEngine engine, String invoiceId, int amount) {
        WorkflowSnapshot invoice = engine.snapshot(engine.start("invoice-processing", invoiceId,
                Map.of("invoiceId", invoiceId, "amount", amount)));
        ExampleSupport.signal(engine, invoice, "invoice.submitted", Map.of());
        ExampleSupport.signal(engine, invoice, "invoice.reviewed", Map.of());
        return engine.snapshot(invoice.instanceId());
    }

    private static void alwaysFails(WorkflowLifecycleEvent event) {
        throw new IllegalStateException("Telemetry backend unavailable");
    }
}
