package org.jworkflow.example.capabilities;

import org.jworkflow.definition.ClasspathWorkflowDefinitionSource;
import org.jworkflow.engine.SignalWorkflowCommand;
import org.jworkflow.engine.WorkflowCommandMetadata;
import org.jworkflow.engine.WorkflowCommandResult;
import org.jworkflow.engine.WorkflowEngine;
import org.jworkflow.engine.WorkflowEngineBuilder;
import org.jworkflow.events.EventMessage;
import org.jworkflow.model.WorkflowInstanceId;
import org.jworkflow.model.WorkflowSignal;
import org.jworkflow.model.WorkflowSnapshot;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Predicate;
import java.util.function.Supplier;

/** Small helpers shared by the capability examples, so each example shows only the feature it is about. */
final class ExampleSupport {
    private ExampleSupport() {
    }

    /**
     * Loads Groovy workflow definitions from {@code src/main/groovy/workflows}.
     * @param names file names without the {@code .groovy} extension
     * @return a classpath source for the named definitions
     */
    static ClasspathWorkflowDefinitionSource workflows(String... names) {
        return new ClasspathWorkflowDefinitionSource(
                Arrays.stream(names).map(name -> "workflows/" + name + ".groovy").toList());
    }

    /**
     * Starts configuring a durable SQLite engine whose database file lives in {@code directory}.
     * @param directory directory that holds the database file
     * @param fileName database file name
     * @return a builder with the SQLite type, URL and schema initialization set
     */
    static WorkflowEngineBuilder sqlite(Path directory, String fileName) {
        return WorkflowEngine.builder()
                .type(WorkflowEngine.Type.SQLITE)
                .jdbcUrl("jdbc:sqlite:" + directory.resolve(fileName))
                .initialize();
    }

    /**
     * Creates a temporary directory for an example run from {@code main}.
     * @param prefix directory name prefix
     * @return the new directory
     */
    static Path temporaryDirectory(String prefix) {
        try {
            return Files.createTempDirectory(prefix);
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    /**
     * Builds a signal for a business key, carrying an optional JSON payload.
     * @param eventType event name, such as {@code expense.approved}
     * @param businessKey business key, also used as the correlation id
     * @param payload event payload; wait nodes merge it into the workflow variables
     * @return the signal
     */
    static WorkflowSignal signal(String eventType, String businessKey, Map<String, Object> payload) {
        return signal(eventType, businessKey, Map.of(), payload);
    }

    /**
     * Builds a signal with headers, such as the {@code branch} and {@code forkExecutionId} a join needs.
     * @param eventType event name
     * @param businessKey business key, also used as the correlation id
     * @param headers signal headers
     * @param payload event payload
     * @return the signal
     */
    static WorkflowSignal signal(
            String eventType, String businessKey, Map<String, String> headers, Map<String, Object> payload) {
        return new WorkflowSignal(eventType, businessKey, null, businessKey, Instant.now(), headers,
                payload.isEmpty() ? EventMessage.empty() : EventMessage.json(payload));
    }

    /**
     * Sends a prepared signal to an instance through the command API.
     * @param engine engine that owns the instance
     * @param snapshot current state of the instance
     * @param signal the signal
     * @return the command result
     */
    static WorkflowCommandResult send(WorkflowEngine engine, WorkflowSnapshot snapshot, WorkflowSignal signal) {
        return engine.signal(new SignalWorkflowCommand(snapshot.instanceId(), signal,
                WorkflowCommandMetadata.defaults(snapshot.workflowKey(), null, snapshot.instanceId(),
                        snapshot.businessKey())));
    }

    /**
     * Sends a signal to an instance through the command API.
     * @param engine engine that owns the instance
     * @param snapshot current state of the instance; supplies its id, key and business key
     * @param eventType event name
     * @param payload event payload
     * @return the command result
     */
    static WorkflowCommandResult signal(
            WorkflowEngine engine, WorkflowSnapshot snapshot, String eventType, Map<String, Object> payload) {
        return signal(engine, snapshot.instanceId(), snapshot.workflowKey(), snapshot.businessKey(), eventType, payload);
    }

    /**
     * Sends a signal to an instance through the command API.
     * @param engine engine that owns the instance
     * @param instanceId instance to signal
     * @param workflowKey workflow name, recorded in the command metadata
     * @param businessKey business key of the instance
     * @param eventType event name
     * @param payload event payload
     * @return the command result
     */
    static WorkflowCommandResult signal(WorkflowEngine engine, WorkflowInstanceId instanceId, String workflowKey,
                                        String businessKey, String eventType, Map<String, Object> payload) {
        return engine.signal(new SignalWorkflowCommand(
                instanceId,
                signal(eventType, businessKey, payload),
                WorkflowCommandMetadata.defaults(workflowKey, null, instanceId, businessKey)));
    }

    /**
     * Polls until a snapshot satisfies a condition. Used for work done on the engine's background threads.
     * @param read reads the current snapshot
     * @param condition condition to wait for
     * @param description what is awaited, for the failure message
     * @return the first snapshot that satisfied the condition
     * @throws IllegalStateException if the condition does not hold within ten seconds
     */
    static WorkflowSnapshot await(
            Supplier<WorkflowSnapshot> read, Predicate<WorkflowSnapshot> condition, String description) {
        Instant deadline = Instant.now().plus(Duration.ofSeconds(10));
        WorkflowSnapshot current = read.get();
        while (!condition.test(current)) {
            if (Instant.now().isAfter(deadline)) {
                throw new IllegalStateException("Timed out waiting for " + description + "; last state "
                        + current.state() + " " + current.status());
            }
            LockSupport.parkNanos(Duration.ofMillis(10).toNanos());
            current = read.get();
        }
        return current;
    }

    /**
     * Polls until a condition holds.
     * @param condition condition to wait for
     * @param description what is awaited, for the failure message
     * @throws IllegalStateException if the condition does not hold within ten seconds
     */
    static void awaitTrue(Supplier<Boolean> condition, String description) {
        Instant deadline = Instant.now().plus(Duration.ofSeconds(10));
        while (!Boolean.TRUE.equals(condition.get())) {
            if (Instant.now().isAfter(deadline)) {
                throw new IllegalStateException("Timed out waiting for " + description);
            }
            LockSupport.parkNanos(Duration.ofMillis(10).toNanos());
        }
    }
}
