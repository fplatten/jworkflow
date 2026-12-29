package org.jworkflow.engine;

import org.jworkflow.definition.WorkflowDefinitionBuilder;
import org.jworkflow.definition.WorkflowDefinitionText;
import org.jworkflow.dsl.DslCompilationException;
import org.jworkflow.dsl.GroovyWorkflowDslCompiler;
import org.jworkflow.events.EventName;
import org.jworkflow.events.WorkflowEvent;
import org.jworkflow.model.*;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Regression tests for defects found while writing the capability examples: the {@code contains} operator, events
 * declared on step transitions, the in-memory clock and fork branch order.
 */
class ReportedDefectsTest {
    private final BranchConditionEvaluator evaluator = new BranchConditionEvaluator();

    @Test void containsMatchesSubstringsAndCollectionElements() {
        var contains = new BranchCondition("tags", "contains", "vip", null, null);
        assertTrue(evaluator.evaluate(contains, Map.of("tags", List.of("new", "vip"))));
        assertFalse(evaluator.evaluate(contains, Map.of("tags", List.of("new"))));
        assertTrue(evaluator.evaluate(contains, Map.of("tags", "vip-gold")));
        assertFalse(evaluator.evaluate(contains, Map.of()), "a missing variable contains nothing");
        assertFalse(evaluator.evaluate(contains, Map.of("tags", 42)), "a number contains nothing");
        var number = new BranchCondition("codes", "contains", 3, null, null);
        assertTrue(evaluator.evaluate(number, Map.of("codes", List.of(1L, 3L))), "numbers compare by value");
    }

    @Test void conditionsTolerateNullVariables() {
        HashMap<String, Object> variables = new HashMap<>();
        variables.put("note", null);
        assertTrue(evaluator.evaluate(new BranchCondition("note", "absent", null, null, null), variables));
    }

    @Test void dslCompilesContainsAndExistenceOperatorsThatTheEngineRuns() throws Exception {
        WorkflowDefinition definition = new GroovyWorkflowDslCompiler().compile(new WorkflowDefinitionText("route.groovy", """
                workflow("route") {
                    version "1"
                    start at: "assess"
                    step("assess") {
                        action "noop"
                        onSuccess goTo: "route"
                    }
                    gateway("route", type: "exclusive") {
                        when variable: "tags", contains: "vip", goTo: "vip"
                        when variable: "coupon", present: true, goTo: "coupon"
                        otherwise goTo: "standard"
                    }
                    end("vip")
                    end("coupon")
                    end("standard")
                }
                """));
        try (WorkflowEngine engine = WorkflowEngine.builder().definition(definition)
                .stepHandler("noop", context -> StepResult.success()).build()) {
            assertEquals("vip", run(engine, "a", Map.of("tags", List.of("vip"))));
            assertEquals("coupon", run(engine, "b", Map.of("tags", List.of(), "coupon", "SAVE10")));
            assertEquals("standard", run(engine, "c", Map.of("tags", List.of())));
        }
    }

    @Test void dslRejectsExistenceOperatorsWithoutTrue() {
        String source = """
                workflow("route") {
                    version "1"
                    start at: "route"
                    gateway("route", type: "exclusive") {
                        when variable: "coupon", present: false, goTo: "done"
                        otherwise goTo: "done"
                    }
                    end("done")
                }
                """;
        assertThrows(DslCompilationException.class,
                () -> new GroovyWorkflowDslCompiler().compile(new WorkflowDefinitionText("bad.groovy", source)));
    }

    @Test void unknownOperatorsAreRejectedBeforeActivation() {
        WorkflowDefinitionBuilder builder = WorkflowDefinitionBuilder.workflow("g").version("1").startAt("route")
                .gateway("route", g -> g.when(b -> b.variable("total", "greaterThan", 5).goTo("done")).otherwise("done"))
                .end("done");
        assertTrue(assertThrows(WorkflowValidationException.class, builder::build).getMessage()
                .contains("condition.operator.unsupported"));
    }

    @Test void handlerOutcomesPublishTheEventsDeclaredOnTheirTransitions() throws Exception {
        WorkflowDefinition definition = WorkflowDefinitionBuilder.workflow("dispatch").version("1").startAt("pack")
                .step("pack", s -> s.action("pack").onSuccess("order.dispatched", "shipped")
                        .onFailure("order.rejected", "rejected"))
                .end("shipped").end("rejected").build();
        List<String> published = new CopyOnWriteArrayList<>();
        try (WorkflowEngine engine = WorkflowEngine.builder().definition(definition)
                .eventPublisher(event -> published.add(event.eventName().value() + "@" + event.metadata().headers().get("step")))
                .stepHandler("pack", context -> Boolean.TRUE.equals(context.variables().get("ok"))
                        ? StepResult.success() : StepResult.failure("stock.unavailable", "no stock"))
                .build()) {
            WorkflowInstanceId good = engine.start("dispatch", "good", Map.of("ok", true));
            engine.signal(good, signal("pack.requested", "good"));
            WorkflowInstanceId bad = engine.start("dispatch", "bad", Map.of("ok", false));
            engine.signal(bad, signal("pack.requested", "bad"));
            assertEquals("shipped", engine.snapshot(good).state());
            assertEquals("rejected", engine.snapshot(bad).state());
        }
        assertEquals(1, published.stream().filter("order.dispatched@pack"::equals).count(), published::toString);
        assertEquals(1, published.stream().filter("order.rejected@pack"::equals).count(), published::toString);
    }

    @Test void theArrivingSuccessEventIsNotPublishedAgain() throws Exception {
        WorkflowDefinition definition = WorkflowDefinitionBuilder.workflow("await").version("1").startAt("pay")
                .step("pay", s -> s.action("payment.capture").onSuccess("payment.captured", "done"))
                .end("done").build();
        List<WorkflowEvent> published = new CopyOnWriteArrayList<>();
        try (WorkflowEngine engine = WorkflowEngine.builder().definition(definition).eventPublisher(published::add).build()) {
            WorkflowInstanceId id = engine.start("await", "p-1", Map.of());
            engine.signal(id, signal("payment.captured", "p-1"));
            assertEquals(WorkflowStatus.COMPLETED, engine.snapshot(id).status());
        }
        assertTrue(published.stream().noneMatch(event -> event.eventName().value().equals("payment.captured")),
                "the event that completed the step came from outside and must not be echoed");
    }

    @Test void inMemoryEngineRecordsTimesFromTheBuilderClock() throws Exception {
        Instant fixed = Instant.parse("2030-01-02T03:04:05Z");
        WorkflowDefinition definition = WorkflowDefinitionBuilder.workflow("clocked").version("1").startAt("s")
                .step("s", s -> s.action("noop").onSuccess("done")).end("done").build();
        try (WorkflowEngine engine = WorkflowEngine.builder().definition(definition)
                .clock(Clock.fixed(fixed, ZoneOffset.UTC)).build()) {
            WorkflowInstanceId id = engine.start("clocked", "c-1", Map.of());
            assertEquals(fixed, engine.snapshot(id).createdAt());
            assertEquals(fixed, engine.snapshot(id).updatedAt());
        }
    }

    @Test void forkBranchesKeepDeclaredOrderAndTheChecksumIsOrderIndependent() throws Exception {
        LinkedHashMap<String, String> forward = new LinkedHashMap<>();
        forward.put("pick", "pickItems");
        forward.put("invoice", "issueInvoice");
        forward.put("notify", "sendNotice");
        LinkedHashMap<String, String> reverse = new LinkedHashMap<>();
        List.of("notify", "invoice", "pick").forEach(key -> reverse.put(key, forward.get(key)));

        assertEquals(List.of("pick", "invoice", "notify"), List.copyOf(new ForkDefinition(forward, "join").branches().keySet()));
        assertEquals(forkWorkflow(forward).checksum(), forkWorkflow(reverse).checksum(),
                "the checksum identifies the graph, not the order its branches were declared in");

        List<String> started = new CopyOnWriteArrayList<>();
        try (WorkflowEngine engine = WorkflowEngine.builder().definition(forkWorkflow(forward))
                .eventPublisher(event -> {
                    if (event.eventName().value().equals("branch.started")) started.add(event.metadata().headers().get("branch"));
                }).build()) {
            engine.start("fork", "f-1", Map.of());
        }
        assertEquals(List.of("pick", "invoice", "notify"), started);
    }

    @Test void subWorkflowMappingsKeepOrderAndChecksumsIgnoreIt() {
        LinkedHashMap<String, String> forward = new LinkedHashMap<>();
        forward.put("a", "x");
        forward.put("b", "y");
        LinkedHashMap<String, String> reverse = new LinkedHashMap<>();
        reverse.put("b", "y");
        reverse.put("a", "x");
        SubWorkflowDefinition first = new SubWorkflowDefinition("child", "1", forward, new EventName("child.completed"),
                new EventName("child.failed"), "done", "done");
        SubWorkflowDefinition second = new SubWorkflowDefinition("child", "1", reverse, new EventName("child.completed"),
                new EventName("child.failed"), "done", "done");
        assertEquals(List.of("a", "b"), List.copyOf(first.inputMappings().keySet()));
        assertEquals(first.toString(), second.toString());
        assertEquals(first, second);
    }

    private static WorkflowDefinition forkWorkflow(Map<String, String> branches) {
        return WorkflowDefinitionBuilder.workflow("fork").version("1").startAt("split")
                .fork("split", f -> {
                    branches.forEach(f::branch);
                    f.joinAt("join");
                })
                .join("join", j -> j.require("invoice", "notify", "pick").then("done"))
                .step("pickItems", s -> s.action("noop").onSuccess("done"))
                .step("issueInvoice", s -> s.action("noop").onSuccess("done"))
                .step("sendNotice", s -> s.action("noop").onSuccess("done"))
                .end("done").build();
    }

    private static String run(WorkflowEngine engine, String businessKey, Map<String, Object> variables) throws Exception {
        WorkflowInstanceId id = engine.start("route", businessKey, variables);
        engine.signal(id, signal("claim.assessed", businessKey));
        return engine.snapshot(id).state();
    }

    private static WorkflowSignal signal(String eventType, String businessKey) {
        return new WorkflowSignal(eventType, "corr-" + businessKey, null, businessKey, Instant.now(), Map.of());
    }
}
