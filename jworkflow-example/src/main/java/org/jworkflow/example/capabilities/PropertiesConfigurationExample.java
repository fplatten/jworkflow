package org.jworkflow.example.capabilities;

import org.jworkflow.engine.StepResult;
import org.jworkflow.engine.WorkflowEngine;
import org.jworkflow.model.WorkflowInstanceId;
import org.jworkflow.model.WorkflowSnapshot;
import org.jworkflow.query.OutboxStateView;

import java.io.IOException;
import java.io.Reader;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.logging.Logger;

/**
 * Configuring an engine from a {@code .properties} file: engine type, JDBC URL, schema initialization and SQLite
 * options use their own keys, and {@code jworkflow.setting.<name>} passes any adapter setting through. The engine is
 * also installed as the process-wide instance with {@code buildAndSetInstance()}, which the caller must still
 * close. Workflow: {@code workflows/expense-approval.groovy}.
 */
public final class PropertiesConfigurationExample {
    private static final Logger LOGGER = Logger.getLogger(PropertiesConfigurationExample.class.getName());

    /**
     * What the example observed.
     * @param configuration the properties file the engine was built from
     * @param sameInstance whether {@code WorkflowEngine.instance()} returned the engine that was built
     * @param expense the expense approved through the process-wide engine
     * @param destinations the outbox destinations of the events written, which come from a pass-through setting
     */
    record Outcome(String configuration, boolean sameInstance, WorkflowSnapshot expense, List<String> destinations) {
    }

    private PropertiesConfigurationExample() {
    }

    /**
     * Runs the example in a temporary directory and logs what it shows.
     * @param args ignored
     */
    public static void main(String[] args) {
        Outcome outcome = run(ExampleSupport.temporaryDirectory("jworkflow-properties-"));
        LOGGER.info(() -> "Configuration:\n" + outcome.configuration());
        LOGGER.info(() -> "WorkflowEngine.instance() is the built engine: " + outcome.sameInstance());
        LOGGER.info(() -> "Expense: " + outcome.expense().state() + " " + outcome.expense().status());
        LOGGER.info(() -> "Outbox destinations: " + outcome.destinations());
    }

    /**
     * Writes a properties file, builds the process-wide engine from it and approves one expense.
     * @param directory directory for the properties file and the SQLite database
     * @return what the example observed
     */
    static Outcome run(Path directory) {
        Path file = directory.resolve("jworkflow.properties");
        // Normally this file ships with the application. Its values are not expanded: use the host's secret
        // provider for credentials rather than writing them here.
        String configuration = String.join(System.lineSeparator(),
                "jworkflow.engine.type=sqlite",
                "jworkflow.jdbc.url=jdbc:sqlite:" + directory.resolve("configured.sqlite").toString().replace('\\', '/'),
                "jworkflow.schema.initialize=true",
                "jworkflow.sqlite.busy-timeout-ms=5000",
                "jworkflow.sqlite.wal-enabled=false",
                "jworkflow.setting.outbox.default-destination=audit-log",
                "");
        Properties properties = load(write(file, configuration));

        WorkflowEngine.clearInstance();
        try (WorkflowEngine engine = WorkflowEngine.builder()
                .properties(properties)
                .timerPolling(false)
                .definitions(ExampleSupport.workflows("expense-approval"))
                .stepHandler("expense.submit", context -> StepResult.success(Map.of("submitted", true)))
                .buildAndSetInstance()) {
            // Code that cannot be handed the engine can look it up.
            WorkflowEngine shared = WorkflowEngine.instance();
            WorkflowInstanceId id = shared.start("expense-approval", "expense-5", Map.of("expenseId", "expense-5"));
            WorkflowSnapshot expense = shared.snapshot(id);
            ExampleSupport.signal(shared, expense, "expense.submitted", Map.of());
            ExampleSupport.signal(shared, expense, "expense.approved", Map.of());
            List<String> destinations = shared.queries().pendingOutbox(100).stream()
                    .map(OutboxStateView::destination)
                    .distinct()
                    .toList();
            return new Outcome(configuration, shared == engine, shared.snapshot(id), destinations);
        } finally {
            // The holder does not close the engine; clear it so nothing uses a closed engine.
            WorkflowEngine.clearInstance();
        }
    }

    private static Path write(Path file, String content) {
        try {
            return Files.writeString(file, content);
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    private static Properties load(Path file) {
        Properties properties = new Properties();
        try (Reader reader = Files.newBufferedReader(file)) {
            properties.load(reader);
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
        return properties;
    }
}
