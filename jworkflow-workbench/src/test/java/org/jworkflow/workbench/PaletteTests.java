package org.jworkflow.workbench;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.jworkflow.definition.WorkflowDefinitionText;
import org.jworkflow.dsl.GroovyWorkflowDslCompiler;
import org.jworkflow.engine.StepResult;
import org.jworkflow.engine.WorkflowEngine;
import org.jworkflow.events.WorkflowEvent;
import org.jworkflow.model.*;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * WB-26/WB-27 (AT-39, AT-40): every CORE-03 block emits Groovy the pinned core accepts and runs, and the Groovy tab
 * converts text back into equivalent blocks or refuses it without changing anything.
 */
class PaletteTests {
    private static final JsonMapper JSON = WorkflowGenerationService.workflowJson();
    private final WorkflowGenerationService service = new WorkflowGenerationService();
    private final GroovyBlockConverter converter = new GroovyBlockConverter();
    private static final List<ProjectWorkspace.Binding> COMMANDS = java.util.stream.Stream.of("ReceiveOrder", "Notify", "Standard", "Fast", "Pick", "Invoice", "A", "N")
            .map(name -> new ProjectWorkspace.Binding("command", "demo", name, List.of(), "src/main/java/demo/" + name + ".java", 1, "")).toList();

    // ---- fixture builder ----
    static ObjectNode block(String type, String id, String... fields) {
        ObjectNode block = JSON.createObjectNode().put("type", type).put("id", id);
        ObjectNode values = block.putObject("fields");
        for (int i = 0; i < fields.length; i += 2) values.put(fields[i], fields[i + 1]);
        return block;
    }
    static ObjectNode input(ObjectNode block, String name, ObjectNode... chain) {
        ObjectNode inputs = block.has("inputs") ? (ObjectNode) block.get("inputs") : block.putObject("inputs");
        for (int i = chain.length - 2; i >= 0; i--) chain[i].putObject("next").set("block", chain[i + 1]);
        inputs.putObject(name).set("block", chain[0]);
        return block;
    }
    static String state(ObjectNode... tops) {
        ObjectNode root = JSON.createObjectNode();
        ObjectNode blocks = root.putObject("blocks");
        blocks.put("languageVersion", 0);
        ArrayNode array = blocks.putArray("blocks");
        for (ObjectNode top : tops) array.add(top);
        return JSON.writeValueAsString(root);
    }

    /** One workflow using every block type, including the kept legacy Exclusive branch. */
    static String everyBlock() {
        ObjectNode start = block("workflow_start", "start", "START", "receive", "START_EVENT", "order.created", "CORRELATE_BY", "orderId");
        start.put("x", 20).put("y", 20);
        ObjectNode receive = input(block("workflow_step", "receive", "NAME", "receive", "ACTION", "ReceiveOrder", "ON_EVENT", "order.created",
                        "SUCCESS", "awaitApproval", "SUCCESS_EVENT", "order.received", "FAILURE", "failed"),
                "OPTIONS", block("option_retry", "retry", "MAX_ATTEMPTS", "3", "BACKOFF", "PT30S"),
                block("option_timeout", "receiveTimeout", "DURATION", "PT5M", "TARGET", "failed", "EMIT", "order.delayed"));
        ObjectNode wait = input(block("workflow_wait", "wait", "NAME", "awaitApproval", "EVENT", "approval.granted", "CORRELATE_BY", "orderId", "NEXT", "route"),
                "OPTIONS", block("option_timeout", "waitTimeout", "DURATION", "P2D", "TARGET", "failed"));
        ObjectNode gateway = block("workflow_gateway", "gateway", "NAME", "route", "OTHERWISE", "standard");
        input(gateway, "CONDITIONS",
                input(block("gateway_when", "when1", "TARGET", "review"), "CONDITION", block("condition_compare", "cmp1", "VARIABLE", "amount", "OPERATOR", "gt", "VALUE_TYPE", "NUMBER", "VALUE", "1000.50")),
                input(block("gateway_when", "when2", "TARGET", "fast"), "CONDITION", block("condition_predicate", "pred", "PREDICATE", "isVip", "ARGUMENTS", "{\"tier\": \"gold\", \"limit\": 2.50, \"flags\": [1, true, null]}")));
        ObjectNode review = block("workflow_branch", "review", "NAME", "review", "VARIABLE", "express", "OPERATOR", "eq", "VALUE_TYPE", "BOOLEAN", "VALUE", "true", "TRUE_TARGET", "fast", "FALSE_TARGET", "notifyLoop");
        ObjectNode loop = input(block("workflow_loop", "loop", "NAME", "notifyLoop", "MAX", "3", "DO_STEP", "notify", "NEXT", "standard"),
                "WHILE", block("condition_compare", "cmp2", "VARIABLE", "pending", "OPERATOR", "eq", "VALUE_TYPE", "BOOLEAN", "VALUE", "true"));
        ObjectNode notify = block("workflow_step", "notify", "NAME", "notify", "ACTION", "Notify", "SUCCESS", "notifyLoop", "FAILURE", "failed");
        ObjectNode standard = block("workflow_step", "standard", "NAME", "standard", "ACTION", "Standard", "SUCCESS", "fulfil");
        ObjectNode fast = block("workflow_step", "fast", "NAME", "fast", "ACTION", "Fast", "SUCCESS", "fulfil");
        ObjectNode fork = input(input(block("workflow_fork", "fork", "NAME", "fulfil"), "BRANCHES",
                        block("fork_branch", "branch1", "BRANCH", "pick", "TARGET", "pickItems"), block("fork_branch", "branch2", "BRANCH", "bill", "TARGET", "sendInvoice")),
                "JOIN", block("fork_join", "join", "NAME", "fulfilled", "WHEN_COMPLETE", "", "NEXT", "credit", "EMIT", "order.fulfilled"));
        ObjectNode pick = block("workflow_step", "pick", "NAME", "pickItems", "ACTION", "Pick", "SUCCESS", "fulfilled");
        ObjectNode invoice = block("workflow_step", "invoice", "NAME", "sendInvoice", "ACTION", "Invoice", "SUCCESS", "fulfilled");
        ObjectNode credit = input(block("workflow_subworkflow", "credit", "NAME", "credit", "WORKFLOW", "credit-check", "VERSION", "1",
                        "SUCCESS_EVENT", "credit.approved", "SUCCESS", "done", "FAILURE_EVENT", "credit.rejected", "FAILURE", "failed"),
                "INPUTS", block("subworkflow_input", "in1", "VARIABLE", "customerId", "AS", "customer"), block("subworkflow_input", "in2", "VARIABLE", "amount", "AS", "total"));
        input(start, "NODES", receive, wait, gateway, review, loop, notify, standard, fast, fork, pick, invoice, credit,
                block("workflow_end", "done", "NAME", "done"), block("workflow_end", "failed", "NAME", "failed"));
        return state(start);
    }

    static final String EVERY_BLOCK_GROOVY = """
            workflow('all-blocks') {
              version '1.0.0'
              correlateBy 'orderId'
              start at: 'receive', when: 'order.created'
              step('receive') {
                on 'order.created'
                action 'ReceiveOrder'
                retry maxAttempts: 3, backoff: 'PT30S'
                timeout 'PT5M', goTo: 'failed', emit: 'order.delayed'
                then waitFor 'order.received', goTo: 'awaitApproval'
                onFailure goTo: 'failed'
              }
              waitFor('awaitApproval') {
                event 'approval.granted'
                correlateBy 'orderId'
                timeout 'P2D', goTo: 'failed'
                then goTo: 'route'
              }
              gateway('route', type: 'exclusive') {
                when variable: 'amount', gt: 1000.50, goTo: 'review'
                when predicate: 'isVip', arguments: ['flags': [1, true, null], 'limit': 2.50, 'tier': 'gold'], goTo: 'fast'
                otherwise goTo: 'standard'
              }
              gateway('review', type: 'exclusive') {
                when variable: 'express', eq: true, goTo: 'fast'
                otherwise goTo: 'notifyLoop'
              }
              loop('notifyLoop') {
                whileCondition variable: 'pending', eq: true
                maxIterations 3
                doStep 'notify'
                then goTo: 'standard'
              }
              step('notify') {
                action 'Notify'
                onSuccess goTo: 'notifyLoop'
                onFailure goTo: 'failed'
              }
              step('standard') {
                action 'Standard'
                onSuccess goTo: 'fulfil'
              }
              step('fast') {
                action 'Fast'
                onSuccess goTo: 'fulfil'
              }
              fork('fulfil') {
                branch 'pick', goTo: 'pickItems'
                branch 'bill', goTo: 'sendInvoice'
                join 'fulfilled', whenComplete: ['pick', 'bill'], goTo: 'credit', emit: 'order.fulfilled'
              }
              step('pickItems') {
                action 'Pick'
                onSuccess goTo: 'fulfilled'
              }
              step('sendInvoice') {
                action 'Invoice'
                onSuccess goTo: 'fulfilled'
              }
              subWorkflow('credit') {
                workflow 'credit-check', version: '1'
                input variable: 'customerId', as: 'customer'
                input variable: 'amount', as: 'total'
                onSuccess emit: 'credit.approved', goTo: 'done'
                onFailure emit: 'credit.rejected', goTo: 'failed'
              }
              end('done')
              end('failed')
            }
            """;

    static ProjectWorkspace.DraftView draft(String engineId, String blockly) {
        return new ProjectWorkspace.DraftView("doc", "Flow", engineId, "1.0.0", "demo", "src/main/resources/workflows", 1, "h", blockly);
    }

    @Test void everyBlockEmitsGoldenGroovyThatThePinnedCoreAccepts() {
        var result = service.generate(draft("all-blocks", everyBlock()), COMMANDS, false, "");
        assertEquals("ready", result.state(), result.diagnostics().toString());
        assertThat(result.diagnostics()).isEmpty();
        assertEquals(EVERY_BLOCK_GROOVY, result.groovy());
        assertThat(result.sourceMap()).hasSize(15);
        var definition = compile(result.groovy());
        assertEquals(WorkflowNodeType.JOIN, definition.nodes().get("fulfilled").type());
        assertEquals(List.of("pick", "bill"), definition.nodes().get("fulfilled").join().requiredBranches());
        assertEquals(new BigDecimal("2.50"), definition.nodes().get("route").transitions().get(1).condition().arguments().get("limit"));
        // Plan guidance lists what the runtime must supply beyond step handlers.
        var needs = WorkflowGenerationService.runtimeNeeds(everyBlock());
        assertEquals(List.of("isVip"), needs.predicates());
        assertEquals(List.of("approval.granted", "order.created"), needs.deliveredEvents());
        assertEquals(List.of("credit-check version 1"), needs.subWorkflows());
        assertThat(needs.forks()).containsExactly("fulfil (branches: pick, bill)");
    }

    @Test void blocksToGroovyToBlocksIsStableAndKeepsEveryBlockId() throws Exception {
        String blockly = everyBlock();
        var conversion = converter.convert(EVERY_BLOCK_GROOVY, blockly);
        assertEquals("converted", conversion.state(), conversion.problems().toString());
        assertEquals("all-blocks", conversion.engineId());
        assertEquals(ids(blockly), ids(conversion.blockly()), "every block keeps its ID");
        assertEquals(EVERY_BLOCK_GROOVY, service.generate(draft("all-blocks", conversion.blockly()), COMMANDS, false, "").groovy());
        // Layout survives too.
        assertEquals(20, JSON.readTree(conversion.blockly()).path("blocks").path("blocks").get(0).path("x").asInt());
    }

    @Test void editedGroovyConvertsIntoNewBlocks() throws Exception {
        String edited = EVERY_BLOCK_GROOVY.replace("end('failed')", "end('failed')\n  end('archived')")
                .replace("onSuccess goTo: 'done'", "onSuccess goTo: 'archived'").replace("onSuccess emit: 'credit.approved', goTo: 'archived'", "onSuccess emit: 'credit.approved', goTo: 'archived'")
                .replace("timeout 'P2D', goTo: 'failed'", "timeout 'P2DT3H', emit: 'approval.delayed'");
        var conversion = converter.convert(edited, everyBlock());
        assertEquals("converted", conversion.state(), conversion.problems().toString());
        String regenerated = service.generate(draft("all-blocks", conversion.blockly()), COMMANDS, false, "").groovy();
        assertThat(regenerated).contains("end('archived')").contains("timeout 'P2DT3H', emit: 'approval.delayed'");
        assertEquals(definitionOf(edited).nodes(), definitionOf(regenerated).nodes());
        // From an empty editor: the documentation example without its run listener.
        String docs = """
                workflow("order-fulfillment") {
                    version "1.0.0"
                    correlateBy "orderId"
                    start when: "order.created"
                    step("reserveInventory") {
                        on "order.created"
                        retry maxAttempts: 3, backoff: "PT30S"
                        then waitFor "inventory.reserved", goTo: "chargePayment"
                        onFailure goTo: "failed"
                    }
                    step("chargePayment") {
                        on "inventory.reserved"
                        timeout "PT5M", emit: "payment.delayed"
                        then waitFor "payment.charged", goTo: "route"
                        onFailure goTo: "failed"
                    }
                    gateway("route", type: "exclusive") {
                        when variable: "express", eq: true, goTo: "shipExpress"
                        otherwise goTo: "awaitShipment"
                    }
                    step("shipExpress") { action "shipment.expedite"; onSuccess goTo: "completed" }
                    waitFor("awaitShipment") {
                        event "shipment.created"
                        correlateBy "orderId"
                        then goTo: "completed"
                        timeout "P2D", goTo: "failed"
                    }
                    end("completed")
                    end("failed")
                }
                """;
        var fromEmpty = converter.convert(docs, "{}");
        assertEquals("converted", fromEmpty.state(), fromEmpty.problems().toString());
        JsonNode start = JSON.readTree(fromEmpty.blockly()).path("blocks").path("blocks").get(0);
        assertEquals("reserveInventory", start.path("fields").path("START").asText());
        assertEquals("order.created", start.path("fields").path("START_EVENT").asText());
        List<String> types = new ArrayList<>();
        for (JsonNode node = start.path("inputs").path("NODES").path("block"); node.isObject(); node = node.path("next").path("block")) types.add(node.path("type").asText());
        assertEquals(List.of("workflow_step", "workflow_step", "workflow_gateway", "workflow_step", "workflow_wait", "workflow_end", "workflow_end"), types);
    }

    @Test void unsupportedOrInvalidGroovyIsRefusedWithLineDiagnostics() {
        String base = "workflow('f') {\n  version '1'\n  start at: 'a'\n%s\n  end('done')\n  end('failed')\n}\n";
        Map<String, String> cases = new LinkedHashMap<>();
        cases.put("STEP_SUCCESS_REQUIRED", "  step('a') {\n    onFailure goTo: 'failed'\n  }");
        cases.put("GATEWAY_OTHERWISE_ORDER", "  gateway('a', type: 'exclusive') {\n    otherwise goTo: 'failed'\n    when variable: 'x', eq: 1, goTo: 'done'\n  }");
        cases.put("VALUE_UNSUPPORTED", "  gateway('a', type: 'exclusive') {\n    when variable: 'x', contains: [1, 2], goTo: 'done'\n    otherwise goTo: 'failed'\n  }");
        for (var entry : cases.entrySet()) {
            var refused = converter.convert(base.formatted(entry.getValue()), "{}");
            assertEquals("refused", refused.state(), entry.getKey());
            assertThat(refused.problems()).extracting(GroovyBlockConverter.Problem::code).contains(entry.getKey());
            assertThat(refused.problems()).allSatisfy(p -> assertEquals(4, p.line(), entry.getKey()));
            assertEquals("", refused.blockly());
        }
        // Core-reported failures keep the core's line numbers.
        var syntax = converter.convert("workflow('f') {\n  version '1'\n  step('a' {\n}\n", "{}");
        assertEquals("refused", syntax.state());
        assertThat(syntax.problems()).allSatisfy(p -> assertTrue(p.line() >= 1));
        for (String core : List.of(
                base.formatted("  gateway('a', type: 'parallel') {\n    otherwise goTo: 'done'\n  }"),
                base.formatted("  step('a') {\n    sla 'PT1H', onBreach: 'x.breached'\n    onSuccess goTo: 'done'\n  }"),
                base.formatted("  step('a') {\n    on 'never.delivered'\n    onSuccess goTo: 'done'\n  }"),
                base.replace("start at: 'a'", "start at: 'missing'").formatted("  step('a') {\n    onSuccess goTo: 'done'\n  }"),
                "workflow('f') { version '1'; start at: 'a'; step('a') { onSuccess goTo: 'done' }; end('done') }\nSystem.exit(1)",
                "")) {
            var refused = converter.convert(core, "{}");
            assertEquals("refused", refused.state(), core);
            assertThat(refused.problems()).isNotEmpty();
        }
        // A Double literal compiles but cannot be represented exactly by a number block.
        var dbl = converter.convert(base.formatted("  gateway('a', type: 'exclusive') {\n    when variable: 'x', gt: 1.5d, goTo: 'done'\n    otherwise goTo: 'failed'\n  }"), "{}");
        assertEquals("refused", dbl.state());
        assertEquals("MEANING_CHANGED", dbl.problems().get(0).code());
    }

    /** The README example: an event-started step that calls a registered listener with run { … }. */
    static final String README_EXAMPLE = """
            workflow("employee-onboarding") {
                version "1.0.0"
                correlateBy "employeeId"
                start when: "onboarding.started"

                step("requestTaxForm") {
                    on "onboarding.started"
                    run { event, context ->
                        context.listener("taxFormListener").request(event)
                    }
                    then waitFor "tax_form.completed", goTo: "completed"
                }

                end("completed")
            }
            """;

    @Test void listenerStepsFromTheReadmeConvertAndRun() throws Exception {
        var conversion = converter.convert(README_EXAMPLE, "{}");
        assertEquals("converted", conversion.state(), conversion.problems().toString());
        JsonNode step = firstNode(conversion);
        assertEquals("taxFormListener", step.path("fields").path("LISTENER").asText());
        assertEquals("request", step.path("fields").path("METHOD").asText());
        assertEquals("EVENT", step.path("fields").path("ARGUMENT").asText());
        assertEquals("tax_form.completed", step.path("fields").path("SUCCESS_EVENT").asText());
        // Without a project or discovered commands, the blocks generate Groovy the core accepts and that means the same.
        var result = service.generate(new ProjectWorkspace.DraftView("doc", "Onboarding", "employee-onboarding", "1.0.0", "", "out", 1, "h", conversion.blockly()), List.of(), false, "");
        assertEquals("ready", result.state(), result.diagnostics().toString());
        assertThat(result.groovy()).contains("    run { event, context ->\n      context.listener('taxFormListener').request(event)\n    }");
        assertEquals(compile(README_EXAMPLE).nodes(), compile(result.groovy()).nodes());
        assertThat(WorkflowGenerationService.stepActions(conversion.blockly())).isEmpty();
        assertEquals(List.of("taxFormListener"), WorkflowGenerationService.runtimeNeeds(conversion.blockly()).listeners());
        // The registered listener runs on the pinned core.
        TaxFormListener listener = new TaxFormListener();
        List<Object> received = listener.received;
        try (var engine = WorkflowEngine.builder().definition(compile(result.groovy())).listener("taxFormListener", listener).build()) {
            var id = engine.start("employee-onboarding", "e-1", Map.of("employeeId", "e-1"));
            signal(engine, id, "onboarding.started");
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (received.isEmpty() && System.nanoTime() < deadline) Thread.sleep(10);
            assertThat(received).hasSize(1);
        }
        // Context, literal and no-argument calls convert too.
        for (String call : List.of("context.listener('l').audit(context)", "context.listener('l').tier('gold')", "context.listener('l').count(5)", "context.listener('l').ping()")) {
            String text = "workflow('f') {\n  version '1'\n  start at: 'a'\n  step('a') {\n    run { event, context -> " + call + " }\n    onSuccess goTo: 'done'\n  }\n  end('done')\n}\n";
            var converted = converter.convert(text, "{}");
            assertEquals("converted", converted.state(), call + " " + converted.problems());
        }
        ObjectNode bad = input(block("workflow_start", "s", "START", "a"), "NODES",
                block("workflow_step", "a", "NAME", "a", "LISTENER", "l", "METHOD", "getClass", "ARGUMENT", "VALUE", "ARGUMENT_VALUE", "{oops", "SUCCESS", "e"), block("workflow_end", "e", "NAME", "e"));
        assertThat(service.generate(draft("f", state(bad)), COMMANDS, false, "").diagnostics()).extracting(WorkflowGenerationService.Diagnostic::code)
                .contains("LISTENER_METHOD_INVALID", "LISTENER_VALUE_INVALID").doesNotContain("ACTION_REQUIRED");
    }

    /** Listener the core invokes reflectively, so it must be public. */
    public static final class TaxFormListener {
        final List<Object> received = new CopyOnWriteArrayList<>();
        public void request(Object event) { received.add(event); }
    }

    @Test void conversionKeepsShapesAndFormatsValues() throws Exception {
        // An existing Exclusive branch stays a branch while it still has one comparison and a fallback; otherwise it becomes a gateway.
        ObjectNode legacy = input(block("workflow_start", "s", "START", "r"), "NODES",
                block("workflow_branch", "keep", "NAME", "r", "VARIABLE", "v", "OPERATOR", "eq", "VALUE_TYPE", "STRING", "VALUE", "x", "TRUE_TARGET", "a", "FALSE_TARGET", "b"),
                block("workflow_end", "a", "NAME", "a"), block("workflow_end", "b", "NAME", "b"));
        String text = "workflow('f') {\n  version '1'\n  start at: 'r'\n  gateway('r', type: 'exclusive') {\n    when variable: 'v', ne: null, goTo: 'a'\n    otherwise goTo: 'b'\n  }\n  end('a')\n  end('b')\n}\n";
        JsonNode kept = firstNode(converter.convert(text, state(legacy)));
        assertEquals("workflow_branch", kept.path("type").asText());
        assertEquals("keep", kept.path("id").asText());
        assertEquals("NULL", kept.path("fields").path("VALUE_TYPE").asText());
        JsonNode widened = firstNode(converter.convert(text.replace("    otherwise", "    when variable: 'w', lt: 3000000000, goTo: 'c'\n    otherwise").replace("end('b')", "end('b')\n  end('c')"), state(legacy)));
        assertEquals("workflow_gateway", widened.path("type").asText());
        // A join that waits for some branches keeps its list; whole days stay days; event-only timeouts and default actions convert.
        String fork = "workflow('f') { version '1'; start at: 'x'\n step('x') { timeout 'PT0S', emit: 'x.delayed'; retry maxAttempts: 1, backoff: 'PT0S'; onSuccess goTo: 'f' }\n"
                + " fork('f') { branch 'a', goTo: 'p'; branch 'b', goTo: 'p2'; join 'j', whenComplete: ['b'], goTo: 'done' }\n step('p') { onSuccess goTo: 'j' }\n step('p2') { onSuccess goTo: 'j' }\n"
                + " waitFor('w') { event 'thing.happened'; timeout 'P1DT2H', goTo: 'done'; then goTo: 'done' }\n end('done') }";
        var forked = converter.convert(fork.replace("timeout 'PT0S'", "timeout 'PT90M'"), "{}");
        assertEquals("converted", forked.state(), forked.problems().toString());
        String regenerated = service.generate(new ProjectWorkspace.DraftView("doc", "Flow", "f", "1", "demo", "out", 1, "h", forked.blockly()), COMMANDS, false, "").groovy();
        assertThat(regenerated).contains("whenComplete: ['b']").contains("timeout 'PT1H30M', emit: 'x.delayed'").contains("timeout 'P1DT2H', goTo: 'done'")
                .contains("retry maxAttempts: 1, backoff: 'PT0S'").contains("action 'p'");
        assertEquals("PT0S", GroovyBlockConverter.duration(java.time.Duration.ZERO));
        assertEquals("P2D", GroovyBlockConverter.duration(java.time.Duration.ofDays(2)));
        // Empty, oversized and unparsable current state.
        assertEquals("GROOVY_EMPTY", converter.convert(" ", "{}").problems().get(0).code());
        assertEquals("GROOVY_TOO_LARGE", converter.convert("x".repeat(GroovyBlockConverter.MAX_CHARACTERS + 1), "{}").problems().get(0).code());
        assertEquals("converted", converter.convert(text, "not json").state());
        assertEquals("converted", converter.convert(text, "[1]").state());
    }

    @Test void groovyEndpointsWorkWithoutAProjectAndNeverWrite(@org.junit.jupiter.api.io.TempDir java.nio.file.Path temp) throws Exception {
        var workspace = new ProjectWorkspace(new LastProjectPreference(temp.resolve("pref.txt")));
        // Before any project: paste Groovy into an empty editor; no name, version or package needed.
        var pasted = workspace.convertGroovy(new ProjectWorkspace.BlocksRequest(EVERY_BLOCK_GROOVY, "{}"));
        assertEquals("converted", pasted.state(), pasted.problems().toString());
        var unnamed = workspace.groovyView(new ProjectWorkspace.GroovyRequest("", "", "", "", pasted.blockly()));
        assertEquals("ready", unnamed.state(), unnamed.diagnostics().toString());
        assertThat(unnamed.groovy()).startsWith("workflow('workflow') {\n  version '1.0.0'");
        // Actions are checked against project code on Generate, not here.
        assertEquals("ready", workspace.groovyView(new ProjectWorkspace.GroovyRequest("", "", "", "", pasted.blockly().replace("\"ReceiveOrder\"", "\"order.receive\""))).state());
        var startOnly = workspace.groovyView(new ProjectWorkspace.GroovyRequest("", "", "", "", state(block("workflow_start", "s"))));
        assertEquals("problems", startOnly.state());
        assertThat(startOnly.groovy()).contains("start at: ''");
        // Editing a block never hides the Groovy: README example, then point the start somewhere else or mistype it.
        String readme = converter.convert(README_EXAMPLE, "{}").blockly();
        for (var change : Map.of("\"START\":\"completed\"", "ON_EVENT_NOT_DELIVERED", "\"START\":\"requestTax\"", "REFERENCE_UNKNOWN").entrySet()) {
            var edited = workspace.groovyView(new ProjectWorkspace.GroovyRequest("", "employee-onboarding", "1.0.0", "", readme.replace("\"START\":\"requestTaxForm\"", change.getKey())));
            assertEquals("problems", edited.state(), change.getKey());
            assertThat(edited.groovy()).contains("start at: '" + change.getKey().substring(9, change.getKey().length() - 1) + "'").contains("context.listener('taxFormListener').request(event)");
            assertThat(edited.diagnostics()).extracting(WorkflowGenerationService.Diagnostic::code).contains(change.getValue());
        }
        // Every block type with every field blank or invalid still shows as Groovy rather than failing.
        ObjectNode blank = block("workflow_start", "s");
        input(blank, "NODES", input(block("workflow_step", "a", "LISTENER", "l", "ARGUMENT", "VALUE", "ARGUMENT_VALUE", "{x"), "OPTIONS", block("option_retry", "r", "MAX_ATTEMPTS", "many"), block("option_timeout", "t")),
                block("workflow_branch", "b", "VALUE_TYPE", "NUMBER", "VALUE", "1e"), block("workflow_wait", "w"), input(block("workflow_gateway", "g"), "CONDITIONS", block("gateway_when", "gw")),
                input(block("workflow_gateway", "g2"), "CONDITIONS", input(block("gateway_when", "gw2"), "CONDITION", block("condition_predicate", "p", "ARGUMENTS", "{bad"))),
                block("workflow_loop", "l", "MAX", ""), block("workflow_fork", "f"), block("workflow_subworkflow", "sw"), block("workflow_end", "e"),
                block("workflow_branch", "b2", "VALUE_TYPE", "BOOLEAN", "VALUE", "maybe"));
        var everything = workspace.groovyView(new ProjectWorkspace.GroovyRequest("", "", "", "", state(blank)));
        assertEquals("problems", everything.state());
        assertThat(everything.groovy()).contains("maxIterations ''").contains("maxAttempts: 'many'").contains("arguments: '{bad'").contains("eq: 'maybe'").contains("fork('')");
        java.nio.file.Path root = java.nio.file.Files.createDirectories(temp.resolve("p"));
        java.nio.file.Files.writeString(root.resolve("pom.xml"), "<project/>");
        workspace.confirm(root.toString());
        var view = workspace.groovyView(new ProjectWorkspace.GroovyRequest("Flow", "all-blocks", "1.0.0", "demo", everyBlock()));
        assertEquals("ready", view.state(), view.diagnostics().toString());
        assertEquals(EVERY_BLOCK_GROOVY, view.groovy());
        assertEquals("empty", workspace.groovyView(new ProjectWorkspace.GroovyRequest(null, null, null, null, "{}")).state());
        assertThrows(IllegalArgumentException.class, () -> workspace.groovyView(new ProjectWorkspace.GroovyRequest("F", "f", "1", "demo", "x".repeat(2_097_153))));
        assertEquals("converted", workspace.convertGroovy(new ProjectWorkspace.BlocksRequest(EVERY_BLOCK_GROOVY, everyBlock())).state());
        try (var files = java.nio.file.Files.list(root)) { assertEquals(List.of("pom.xml"), files.map(f -> f.getFileName().toString()).toList()); }
    }

    private static JsonNode firstNode(GroovyBlockConverter.Conversion conversion) throws Exception {
        assertEquals("converted", conversion.state(), conversion.problems().toString());
        return JSON.readTree(conversion.blockly()).path("blocks").path("blocks").get(0).path("inputs").path("NODES").path("block");
    }

    @Test void disabledAndDetachedBlocksSurviveConversion() throws Exception {
        ObjectNode spare = block("workflow_end", "spare", "NAME", "spare"); spare.put("enabled", false);
        ObjectNode start = input(block("workflow_start", "s", "START", "done"), "NODES", block("workflow_end", "e", "NAME", "done"), spare);
        ObjectNode detached = block("workflow_step", "loose", "NAME", "loose"); detached.put("x", 300);
        var conversion = converter.convert("workflow('f') {\n  version '2'\n  start at: 'done'\n  end('done')\n  end('other')\n}\n", state(start, detached));
        assertEquals("converted", conversion.state(), conversion.problems().toString());
        assertEquals("2", conversion.version());
        assertThat(conversion.notes()).singleElement().asString().contains("1 disabled block");
        JsonNode tops = JSON.readTree(conversion.blockly()).path("blocks").path("blocks");
        assertEquals(2, tops.size());
        assertEquals("loose", tops.get(1).path("id").asText());
        List<String> chain = new ArrayList<>();
        for (JsonNode node = tops.get(0).path("inputs").path("NODES").path("block"); node.isObject(); node = node.path("next").path("block")) chain.add(node.path("id").asText());
        assertEquals(3, chain.size());
        assertEquals("e", chain.get(0));
        assertEquals("spare", chain.get(2));
    }

    @Test void validationReportsNewBlockRules() {
        ObjectNode start = block("workflow_start", "s", "START", "a", "START_EVENT", "Order.Create");
        input(start, "NODES",
                input(block("workflow_step", "a", "NAME", "a", "ACTION", "A", "SUCCESS", "w", "ON_EVENT", "other.created"), "OPTIONS",
                        block("option_retry", "r", "MAX_ATTEMPTS", "0", "BACKOFF", "soon"), block("option_timeout", "t", "DURATION", "PT0S"), block("option_timeout", "t2", "DURATION", "PT1M", "EMIT", "x.y")),
                block("workflow_wait", "w", "NAME", "w"),
                block("workflow_gateway", "g", "NAME", "g"),
                block("workflow_loop", "l", "NAME", "l", "MAX", "x"),
                input(block("workflow_fork", "f", "NAME", "f"), "BRANCHES", block("fork_branch", "b1", "BRANCH", "p", "TARGET", "a"), block("fork_branch", "b2", "BRANCH", "p")),
                input(input(block("workflow_fork", "f2", "NAME", "f2"), "BRANCHES", block("fork_branch", "b3", "BRANCH", "q", "TARGET", "a")),
                        "JOIN", block("fork_join", "j2", "NAME", "j2", "WHEN_COMPLETE", "q, zz, q", "NEXT", "a")),
                block("option_retry", "misplaced", "MAX_ATTEMPTS", "1", "BACKOFF", "PT1S"),
                input(block("workflow_subworkflow", "sub", "NAME", "sub"), "INPUTS", block("subworkflow_input", "i1", "VARIABLE", "v", "AS", "x"), block("subworkflow_input", "i2", "VARIABLE", "v")));
        var codes = service.generate(draft("f", state(start)), COMMANDS, false, "").diagnostics().stream().map(WorkflowGenerationService.Diagnostic::code).toList();
        assertThat(codes).contains("EVENT_NAME_INVALID", "ON_EVENT_NOT_DELIVERED", "RETRY_ATTEMPTS_INVALID", "DURATION_INVALID", "TIMEOUT_ACTION_REQUIRED",
                "OPTION_DUPLICATE", "EVENT_REQUIRED", "NEXT_REQUIRED", "GATEWAY_ROUTE_REQUIRED", "CONDITION_REQUIRED", "MAX_ITERATIONS_INVALID", "DO_STEP_REQUIRED",
                "BRANCH_DUPLICATE", "TARGET_REQUIRED", "FORK_JOIN_REQUIRED", "JOIN_BRANCH_UNKNOWN", "JOIN_BRANCH_DUPLICATE", "BLOCK_MISPLACED",
                "SUBWORKFLOW_REQUIRED", "SUBWORKFLOW_VERSION_REQUIRED", "INPUT_ALIAS_REQUIRED", "INPUT_DUPLICATE", "SUCCESS_REQUIRED", "FAILURE_REQUIRED")
                .doesNotContain("FAILURE_REQUIRED_STEP");
        // A step without a failure route is valid: a failure then fails the instance.
        assertThat(codes.stream().filter(c -> c.equals("FAILURE_REQUIRED")).count()).isEqualTo(1);
        // Predicate arguments must be a JSON object.
        ObjectNode bad = block("workflow_start", "s", "START", "g");
        input(bad, "NODES", input(block("workflow_gateway", "g", "NAME", "g", "OTHERWISE", "e"), "CONDITIONS",
                input(block("gateway_when", "w", "TARGET", "e"), "CONDITION", block("condition_predicate", "p", "PREDICATE", "isVip", "ARGUMENTS", "[1]"))), block("workflow_end", "e", "NAME", "e"));
        assertThat(service.generate(draft("f", state(bad)), COMMANDS, false, "").diagnostics()).extracting(WorkflowGenerationService.Diagnostic::code).contains("ARGUMENTS_INVALID");
        // The core rejects two gateway routes to the same node; validation reports it on the route.
        ObjectNode twice = block("workflow_start", "s", "START", "g");
        input(twice, "NODES", input(block("workflow_gateway", "g", "NAME", "g", "OTHERWISE", "e"), "CONDITIONS",
                input(block("gateway_when", "w", "TARGET", "e"), "CONDITION", block("condition_predicate", "p", "PREDICATE", "isVip"))), block("workflow_end", "e", "NAME", "e"));
        assertThat(service.generate(draft("f", state(twice)), COMMANDS, false, "").diagnostics()).singleElement()
                .satisfies(d -> { assertEquals("TARGETS_IDENTICAL", d.code()); assertEquals("OTHERWISE", d.field()); });
    }

    // ---- AT-39: generated definitions run on the pinned core ----

    private WorkflowDefinition generated(String groovy) {
        var conversion = converter.convert(groovy, "{}");
        assertEquals("converted", conversion.state(), conversion.problems().toString());
        var result = service.generate(new ProjectWorkspace.DraftView("doc", "Flow", conversion.engineId(), conversion.version(), "demo", "src/main/resources/workflows", 1, "h", conversion.blockly()), COMMANDS, false, "");
        assertEquals("ready", result.state(), result.diagnostics().toString());
        return compile(result.groovy());
    }

    @Test void waitGatewayOrderLoopLimitForkJoinAndSubWorkflowRunOnThePinnedCore() throws Exception {
        // Wait for event: the instance stops at the wait until the event arrives.
        var wait = generated("workflow('waiting') { version '1'; start at: 'a'\n step('a') { action 'A'; onSuccess goTo: 'w' }\n waitFor('w') { event 'approval.granted'; then goTo: 'done' }\n end('done') }");
        try (var engine = WorkflowEngine.builder().definition(wait).stepHandler("A", c -> StepResult.success()).build()) {
            var id = engine.start("waiting", "k1", Map.of());
            signal(engine, id, "order.requested");
            awaitState(engine, id, "w");
            signal(engine, id, "approval.granted");
            assertEquals(WorkflowStatus.COMPLETED, awaitDone(engine, id).status());
        }
        // Gateway: when routes are tried in order and the first match wins; otherwise is the fallback.
        var gateway = generated("workflow('routing') { version '1'; start at: 'a'\n step('a') { action 'A'; onSuccess goTo: 'g' }\n"
                + " gateway('g', type: 'exclusive') { when variable: 'amount', gt: 10, goTo: 'big'; when variable: 'amount', gt: 5.5, goTo: 'mid'; otherwise goTo: 'small' }\n"
                + " end('big'); end('mid'); end('small') }");
        for (var expected : Map.of(20, "big", 7, "mid", 1, "small").entrySet()) {
            try (var engine = WorkflowEngine.builder().definition(gateway).stepHandler("A", c -> StepResult.success()).build()) {
                var id = engine.start("routing", "k" + expected.getKey(), Map.of("amount", expected.getKey()));
                signal(engine, id, "order.requested");
                assertEquals(expected.getValue(), awaitDone(engine, id).state());
            }
        }
        // Loop: the body runs at most maxIterations times, then the loop exits.
        var loop = generated("workflow('looping') { version '1'; start at: 'l'\n loop('l') { whileCondition variable: 'pending', eq: true; maxIterations 2; doStep 'n'; then goTo: 'done' }\n"
                + " step('n') { action 'N'; onSuccess goTo: 'l' }\n end('done') }");
        AtomicInteger runs = new AtomicInteger();
        try (var engine = WorkflowEngine.builder().definition(loop).stepHandler("N", c -> { runs.incrementAndGet(); return StepResult.success(); }).build()) {
            var id = engine.start("looping", "k", Map.of("pending", true));
            for (int i = 0; i < 5 && engine.snapshot(id).status() != WorkflowStatus.COMPLETED; i++) signal(engine, id, "loop.ticked");
            assertEquals("done", awaitDone(engine, id).state());
            assertEquals(2, runs.get());
        }
        // Fork and join: the engine announces each branch; the join continues once every branch reports back.
        var fork = generated("workflow('forking') { version '1'; start at: 'f'\n fork('f') { branch 'pick', goTo: 'p'; branch 'bill', goTo: 'b'; join 'j', whenComplete: ['pick', 'bill'], goTo: 'done', emit: 'order.fulfilled' }\n"
                + " step('p') { action 'A'; onSuccess goTo: 'j' }\n step('b') { action 'A'; onSuccess goTo: 'j' }\n end('done') }");
        List<WorkflowEvent> events = new CopyOnWriteArrayList<>();
        try (var engine = WorkflowEngine.builder().definition(fork).eventPublisher(events::add).stepHandler("A", c -> StepResult.success()).build()) {
            var id = engine.start("forking", "k", Map.of());
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (branchEvents(events, id).size() < 2 && System.nanoTime() < deadline) Thread.sleep(10);
            List<WorkflowEvent> started = branchEvents(events, id);
            assertEquals(Set.of("pick", "bill"), Set.copyOf(started.stream().map(e -> e.metadata().headers().get("branch")).toList()));
            String execution = started.get(0).metadata().headers().get("forkExecutionId");
            complete(engine, id, "pick", execution);
            assertEquals("j", engine.snapshot(id).state());
            complete(engine, id, "bill", execution);
            assertEquals(WorkflowStatus.COMPLETED, awaitDone(engine, id).status());
        }
        // Sub-workflow: a completed child takes onSuccess.
        var child = compile("workflow('credit-check') { version '1'; start at: 'fin'; end('fin') }");
        var parent = generated("workflow('parent') { version '1'; start at: 'a'\n step('a') { action 'A'; onSuccess goTo: 'c' }\n"
                + " subWorkflow('c') { workflow 'credit-check', version: '1'; input variable: 'customerId', as: 'customer'; onSuccess emit: 'credit.approved', goTo: 'ok'; onFailure emit: 'credit.rejected', goTo: 'bad' }\n"
                + " end('ok'); end('bad') }");
        try (var engine = WorkflowEngine.builder().definition(parent).definition(child).stepHandler("A", c -> StepResult.success()).build()) {
            var id = engine.start("parent", "k", Map.of("customerId", "c-1"));
            signal(engine, id, "order.requested");
            assertEquals("ok", awaitDone(engine, id).state());
        }
    }

    private static List<WorkflowEvent> branchEvents(List<WorkflowEvent> events, WorkflowInstanceId id) {
        return events.stream().filter(e -> e.metadata().eventName().value().equals("branch.started") && id.equals(e.metadata().workflowInstanceId())).toList();
    }
    private static void complete(WorkflowEngine engine, WorkflowInstanceId id, String branch, String execution) {
        engine.signal(id, new WorkflowSignal("branch.completed", id.toString(), null, null, Instant.now(), Map.of("branch", branch, "forkExecutionId", execution)));
    }
    private static void signal(WorkflowEngine engine, WorkflowInstanceId id, String event) {
        engine.signal(id, new WorkflowSignal(event, id.toString(), null, null, Instant.now(), Map.of()));
    }
    private static void awaitState(WorkflowEngine engine, WorkflowInstanceId id, String state) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!engine.snapshot(id).state().equals(state) && System.nanoTime() < deadline) Thread.sleep(10);
        assertEquals(state, engine.snapshot(id).state());
    }
    private static WorkflowSnapshot awaitDone(WorkflowEngine engine, WorkflowInstanceId id) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        var snapshot = engine.snapshot(id);
        while (snapshot.status() != WorkflowStatus.COMPLETED && snapshot.status() != WorkflowStatus.FAILED && System.nanoTime() < deadline) { Thread.sleep(10); snapshot = engine.snapshot(id); }
        return snapshot;
    }

    private static WorkflowDefinition compile(String groovy) {
        return new GroovyWorkflowDslCompiler().compile(new WorkflowDefinitionText("test.groovy", groovy));
    }
    private static WorkflowDefinition definitionOf(String groovy) { return compile(groovy); }
    private static Set<String> ids(String blockly) throws Exception {
        Set<String> ids = new TreeSet<>();
        collectIds(JSON.readTree(blockly), ids);
        return ids;
    }
    private static void collectIds(JsonNode node, Set<String> ids) {
        if (node.isObject()) { if (node.has("type") && node.has("id")) ids.add(node.path("id").asText()); node.forEach(child -> collectIds(child, ids)); }
        else if (node.isArray()) node.forEach(child -> collectIds(child, ids));
    }
}
