package org.jworkflow.example.capabilities;

import org.jworkflow.application.Command;
import org.jworkflow.engine.SignalWorkflowCommand;
import org.jworkflow.engine.StartWorkflowCommand;
import org.jworkflow.engine.StepResult;
import org.jworkflow.engine.WorkflowCommandMetadata;
import org.jworkflow.engine.WorkflowEngine;
import org.jworkflow.events.EventMessage;
import org.jworkflow.inbox.InboxEventTranslator;
import org.jworkflow.inbox.InboxInsertResult;
import org.jworkflow.inbox.InboxMessage;
import org.jworkflow.inbox.InboxMessageStatus;
import org.jworkflow.inbox.ReprocessInboxMessageCommand;
import org.jworkflow.jdbc.JdbcInboxApplication;
import org.jworkflow.jdbc.JdbcOutboxApplication;
import org.jworkflow.jdbc.JdbcWorkflowEngine;
import org.jworkflow.model.WorkflowSnapshot;
import org.jworkflow.outbox.DestinationPublisher;
import org.jworkflow.outbox.OutboxMessageStatus;
import org.jworkflow.outbox.RepublishOutboxMessageCommand;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;
import java.util.logging.Logger;

/**
 * The transactional inbox and outbox on SQLite.
 *
 * <p>Inbox: external messages are accepted once per {@code (sourceSystem, externalEventId)}, and an
 * {@link InboxEventTranslator} turns each into workflow commands. A message that cannot be processed is retried and
 * then dead-lettered, and can be reprocessed with {@link ReprocessInboxMessageCommand}.
 *
 * <p>Outbox: every workflow event the engine records is written to the outbox in the same transaction as the
 * state change, then delivered by {@link DestinationPublisher}s. {@code outbox.destination.<event>} chooses a
 * destination per event; here completed orders go to the warehouse and new orders to the CRM.
 * A failing publisher is retried, then dead-lettered, and can be republished with
 * {@link RepublishOutboxMessageCommand}. Delivery is at least once.
 *
 * <p>Both workers are driven here with {@code pollOnce()}; a host would normally call {@code start()}.
 * Workflow: {@code workflows/order-dispatch.groovy}.
 */
public final class InboxOutboxExample {
    private static final Logger LOGGER = Logger.getLogger(InboxOutboxExample.class.getName());
    private static final String WORKFLOW = "order-dispatch";

    /**
     * What the example observed.
     * @param duplicateInserted whether the repeated delivery of an order was stored again
     * @param earlyPayment the inbox status of a payment that arrived before its order, after processing
     * @param reprocessedPayment the same message after reprocessing
     * @param order1 final state of the first order
     * @param order2 final state of the second order
     * @param warehouseDeliveries event names of the messages the warehouse accepted
     * @param warehouseFailures failed warehouse deliveries before it accepted
     * @param crmDeadLetter the status of a CRM message after its publisher kept failing
     * @param crmRepublished the status of that message after it was republished
     * @param auditCount messages delivered to the default {@code workflow.events} destination
     */
    record Outcome(boolean duplicateInserted, InboxMessageStatus earlyPayment, InboxMessageStatus reprocessedPayment,
                   WorkflowSnapshot order1, WorkflowSnapshot order2, List<String> warehouseDeliveries,
                   int warehouseFailures, OutboxMessageStatus crmDeadLetter,
                   OutboxMessageStatus crmRepublished, int auditCount) {
    }

    private InboxOutboxExample() {
    }

    /**
     * Runs the example in a temporary directory and logs what it shows.
     * @param args ignored
     */
    public static void main(String[] args) {
        Outcome outcome = run(ExampleSupport.temporaryDirectory("jworkflow-inbox-outbox-"));
        LOGGER.info(() -> "Duplicate order stored again: " + outcome.duplicateInserted());
        LOGGER.info(() -> "Payment before its order: " + outcome.earlyPayment() + ", after reprocessing: "
                + outcome.reprocessedPayment());
        LOGGER.info(() -> "Orders: " + outcome.order1().state() + ", " + outcome.order2().state());
        LOGGER.info(() -> "Warehouse received " + outcome.warehouseDeliveries() + " after "
                + outcome.warehouseFailures() + " failed attempt(s)");
        LOGGER.info(() -> "CRM: " + outcome.crmDeadLetter() + ", after republishing: "
                + outcome.crmRepublished());
        LOGGER.info(() -> "Audit log received " + outcome.auditCount() + " workflow events");
    }

    /**
     * Feeds two orders and their payments through the inbox, then publishes the outbox.
     * @param directory directory for the SQLite database
     * @return what the example observed
     */
    static Outcome run(Path directory) {
        List<String> warehouse = new CopyOnWriteArrayList<>();
        AtomicInteger warehouseFailures = new AtomicInteger();
        AtomicBoolean crmUp = new AtomicBoolean(false);
        Set<UUID> refusedByCrm = ConcurrentHashMap.newKeySet();
        List<String> audit = new CopyOnWriteArrayList<>();

        try (JdbcWorkflowEngine engine = (JdbcWorkflowEngine) ExampleSupport.sqlite(directory, "messaging.sqlite")
                .timerPolling(false)
                .definitions(ExampleSupport.workflows(WORKFLOW))
                .stepHandler("order.dispatch", context -> StepResult.success(Map.of("dispatchedAt", "dock-4")))
                // Inbox: one attempt, then dead-letter. Outbox: two attempts. 10 ms backoff keeps the example short.
                .inboxRetry(1, 10, 10)
                .outboxRetry(2, 10, 10)
                // Per-event destinations; every other event goes to the default "workflow.events".
                .setting("outbox.destination.workflow.completed", "warehouse")
                .setting("outbox.destination.workflow.started", "crm")
                .build();
             JdbcInboxApplication inbox = engine.inbox(translator(engine));
             JdbcOutboxApplication outbox = engine.outbox(Map.of(
                     "workflow.events", message -> audit.add(message.messageId().toString()),
                     "warehouse", message -> {
                         // Fails once, then accepts: the outbox retries.
                         if (warehouseFailures.get() == 0) {
                             warehouseFailures.incrementAndGet();
                             throw new IllegalStateException("Warehouse API timed out");
                         }
                         warehouse.add(message.message().attributes().get("eventName"));
                     },
                     "crm", message -> {
                         if (!crmUp.get()) {
                             refusedByCrm.add(message.messageId());
                             throw new IllegalStateException("CRM is down for maintenance");
                         }
                     }))) {

            // The same order delivered twice by the source is stored once.
            inbox.accept(message("orders", "order-evt-1", "order.placed", "order-1"));
            InboxInsertResult duplicate = inbox.accept(message("orders", "order-evt-1", "order.placed", "order-1"));
            inbox.accept(message("payments", "pay-evt-1", "payment.settled", "order-1"));
            // A payment for an order that has not arrived yet cannot be translated, and is dead-lettered.
            InboxMessage early = inbox.accept(message("payments", "pay-evt-2", "payment.settled", "order-2")).message();
            drain(inbox);
            InboxMessageStatus earlyStatus = inbox.find(early.messageId()).orElseThrow().status();

            // The order arrives; an operator reprocesses the payment.
            inbox.accept(message("orders", "order-evt-2", "order.placed", "order-2"));
            drain(inbox);
            inbox.reprocess(new ReprocessInboxMessageCommand(early.messageId(), "operator-3",
                    "order-2 has arrived", Instant.now()));
            drain(inbox);
            InboxMessageStatus reprocessedStatus = inbox.find(early.messageId()).orElseThrow().status();

            // Publish until only dead letters are left (pendingOutbox lists every unpublished message, dead
            // letters included). The CRM messages use up their two attempts.
            ExampleSupport.awaitTrue(() -> {
                outbox.pollOnce();
                return warehouse.size() == 2 && engine.queries().pendingOutbox(100).stream()
                        .allMatch(view -> view.status() == OutboxMessageStatus.DEAD_LETTER);
            }, "the outbox to settle");
            UUID crm = refusedByCrm.iterator().next();
            OutboxMessageStatus deadLetter = outbox.find(crm).orElseThrow().status();

            // The CRM is back; republish a dead letter. The original message and its identity are kept.
            crmUp.set(true);
            outbox.republish(new RepublishOutboxMessageCommand(crm, "operator-3", "CRM restored", Instant.now()));
            ExampleSupport.awaitTrue(() -> {
                outbox.pollOnce();
                return outbox.find(crm).orElseThrow().status() == OutboxMessageStatus.PUBLISHED;
            }, "the CRM message to publish");

            return new Outcome(duplicate.inserted(), earlyStatus, reprocessedStatus,
                    engine.snapshot(WORKFLOW, "order-1"), engine.snapshot(WORKFLOW, "order-2"),
                    List.copyOf(warehouse), warehouseFailures.get(), deadLetter,
                    outbox.find(crm).orElseThrow().status(), audit.size());
        }
    }

    /** Translates inbox messages into commands: orders start a workflow, payments signal it. */
    private static InboxEventTranslator translator(WorkflowEngine engine) {
        return message -> {
            String orderId = message.correlationId();
            String type = message.message().schemaName();
            List<Command> commands;
            if (type.equals("order.placed")) {
                commands = List.of(new StartWorkflowCommand(WORKFLOW, null, orderId, Map.of("orderId", orderId),
                        WorkflowCommandMetadata.defaults(WORKFLOW, null, null, orderId)));
            } else {
                // Throws WorkflowInstanceNotFoundException when the order is unknown: processing fails.
                WorkflowSnapshot order = engine.snapshot(WORKFLOW, orderId);
                commands = List.of(new SignalWorkflowCommand(order.instanceId(),
                        ExampleSupport.signal(type, orderId, Map.of()),
                        WorkflowCommandMetadata.defaults(WORKFLOW, null, order.instanceId(), orderId)));
            }
            return commands;
        };
    }

    private static InboxMessage message(String source, String externalId, String type, String orderId) {
        EventMessage body = new EventMessage(Map.of("orderId", orderId), "application/json", type, "1", false,
                Map.of());
        return new InboxMessage(null, externalId, source, body, orderId, null, Instant.now(), null,
                InboxMessageStatus.RECEIVED, 0, null, null, null, null);
    }

    /** Polls until a pass processes nothing, waiting for retry backoff where needed. */
    private static void drain(JdbcInboxApplication inbox) {
        int idlePolls = 0;
        while (idlePolls < 3) {
            idlePolls = inbox.pollOnce() == 0 ? idlePolls + 1 : 0;
            LockSupport.parkNanos(Duration.ofMillis(20).toNanos());
        }
    }
}
