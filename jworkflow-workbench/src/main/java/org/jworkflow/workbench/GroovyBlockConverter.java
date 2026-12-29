package org.jworkflow.workbench;

import java.math.BigDecimal;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.*;
import org.codehaus.groovy.ast.ModuleNode;
import org.codehaus.groovy.ast.expr.*;
import org.codehaus.groovy.ast.stmt.BlockStatement;
import org.codehaus.groovy.ast.stmt.ExpressionStatement;
import org.codehaus.groovy.ast.stmt.Statement;
import org.codehaus.groovy.control.SourceUnit;
import org.jworkflow.definition.WorkflowDefinitionText;
import org.jworkflow.dsl.DslCompilationException;
import org.jworkflow.dsl.GroovyWorkflowDslCompiler;
import org.jworkflow.model.*;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * GEN-04: converts Groovy typed in the editor's Groovy tab back into blocks. The pinned core compiles the text, the
 * compiled definition is mapped to CORE-03 blocks, Groovy is emitted from those blocks and recompiled, and the result
 * is accepted only when both definitions are equal. Nothing is executed, read from the project or written.
 */
final class GroovyBlockConverter {
    static final int MAX_CHARACTERS = 256_000;
    private static final String ID_CHARACTERS = "!#$%()*+,-./:;=?@[]^_`{|}~ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789";
    private final JsonMapper json = WorkflowGenerationService.workflowJson();
    private final SecureRandom random = new SecureRandom();

    record Problem(String code, String message, int line, int column) {}
    /** {@code converted} with the new Blockly state, or {@code refused} with problems and no state. */
    record Conversion(String state, String blockly, String engineId, String version, List<Problem> problems, List<String> notes) {}

    Conversion convert(String groovy, String currentBlockly) {
        if (groovy == null || groovy.isBlank()) return refuse(new Problem("GROOVY_EMPTY", "There is no Groovy to convert.", 0, 0));
        if (groovy.length() > MAX_CHARACTERS) return refuse(new Problem("GROOVY_TOO_LARGE", "Groovy text exceeds " + MAX_CHARACTERS + " characters.", 0, 0));
        WorkflowDefinition definition;
        try {
            definition = compile(groovy);
        } catch (DslCompilationException rejected) {
            return new Conversion("refused", "", "", "", rejected.diagnostics().stream().map(d -> new Problem(d.code(), d.message(),
                    d.position() == null ? 0 : d.position().line(), d.position() == null ? 0 : d.position().column())).toList(), List.of());
        } catch (RuntimeException | LinkageError rejected) {
            return refuse(new Problem("CORE_REJECTED", "The pinned core rejected the Groovy: " + firstLine(rejected), 0, 0));
        }
        Facts facts;
        try { facts = scan(groovy); }
        catch (RuntimeException unexpected) { return refuse(new Problem("GROOVY_SHAPE", "The Groovy could not be mapped to blocks: " + firstLine(unexpected), 0, 0)); }
        List<Problem> problems = unsupported(definition, facts);
        if (!problems.isEmpty()) return new Conversion("refused", "", "", "", problems, List.of());

        ObjectNode current;
        try {
            JsonNode parsed = json.readTree(currentBlockly == null || currentBlockly.isBlank() ? "{}" : currentBlockly);
            current = parsed.isObject() ? (ObjectNode) parsed : json.createObjectNode();
        } catch (RuntimeException invalid) { current = json.createObjectNode(); }
        List<String> notes = new ArrayList<>();
        ObjectNode blockly = build(definition, facts, current, notes);
        String state = json.writeValueAsString(blockly);

        // Verify: the blocks must emit Groovy that compiles to the same definition. `on` events are not in the definition;
        // they are copied into ON_EVENT fields above, emitted verbatim, and the recompile checks that each is delivered.
        try {
            var service = new WorkflowGenerationService();
            var parsedBlocks = service.parse(state, new ArrayList<>());
            String emitted = service.emit(definition.name(), definition.version(), parsedBlocks).source();
            WorkflowDefinition again = compile(emitted);
            List<String> differences = differences(definition, again);
            if (!differences.isEmpty()) return refuse(new Problem("MEANING_CHANGED",
                    "Converting to blocks would change the workflow (" + String.join(", ", differences) + "). The Blocks editor cannot represent this exactly.", 0, 0));
        } catch (RuntimeException | LinkageError failed) {
            return refuse(new Problem("MEANING_CHANGED", "The converted blocks do not produce the same workflow: " + firstLine(failed), 0, 0));
        }
        return new Conversion("converted", state, definition.name(), definition.version(), List.of(), List.copyOf(notes));
    }

    private static WorkflowDefinition compile(String groovy) {
        return new GroovyWorkflowDslCompiler().compile(new WorkflowDefinitionText("editor.groovy", groovy));
    }

    private static List<String> differences(WorkflowDefinition first, WorkflowDefinition second) {
        List<String> out = new ArrayList<>();
        if (!first.name().equals(second.name())) out.add("workflow name");
        if (!first.version().equals(second.version())) out.add("version");
        if (!first.startNode().equals(second.startNode())) out.add("start node");
        if (!metadata(first).equals(metadata(second))) out.add("start event or correlateBy");
        TreeSet<String> names = new TreeSet<>(first.nodes().keySet()); names.addAll(second.nodes().keySet());
        for (String name : names) if (!Objects.equals(first.nodes().get(name), second.nodes().get(name))) out.add("node '" + name + "'");
        return out;
    }

    private static Map<String, String> metadata(WorkflowDefinition definition) {
        Map<String, String> copy = new TreeMap<>(definition.metadata());
        copy.remove("source");
        return copy;
    }

    /** Constructs the palette cannot hold; each is refused with its line instead of being approximated. */
    private static List<Problem> unsupported(WorkflowDefinition definition, Facts facts) {
        List<Problem> problems = new ArrayList<>();
        for (WorkflowNode node : definition.nodes().values()) {
            int line = facts.lines().getOrDefault(node.name(), 0);
            switch (node.type()) {
                case STEP -> {
                    if (transition(node, "success") == null)
                        problems.add(new Problem("STEP_SUCCESS_REQUIRED", "Step '" + node.name() + "' has no success route. Add onSuccess goTo: \"…\" (the Blocks editor requires it).", line, 0));
                }
                case GATEWAY -> {
                    if (node.gatewayType() != GatewayType.EXCLUSIVE)
                        problems.add(new Problem("GATEWAY_TYPE_UNSUPPORTED", "Only exclusive gateways are supported.", line, 0));
                    boolean fallbackSeen = false;
                    for (WorkflowTransition transition : node.transitions()) {
                        if (transition.condition() == null) fallbackSeen = true;
                        else if (fallbackSeen) problems.add(new Problem("GATEWAY_OTHERWISE_ORDER", "Gateway '" + node.name() + "' declares otherwise before a when route. Move otherwise to the end.", line, 0));
                        else conditionProblem(transition.condition(), node.name(), line, problems);
                    }
                }
                case LOOP -> conditionProblem(node.loop().whileCondition(), node.name(), line, problems);
                case BRANCH -> problems.add(new Problem("NODE_UNSUPPORTED", "Node '" + node.name() + "' has a type the Blocks editor does not offer.", line, 0));
                default -> { }
            }
        }
        return problems;
    }

    private static void conditionProblem(BranchCondition condition, String node, int line, List<Problem> problems) {
        if (condition.predicate() == null && !(condition.value() == null || condition.value() instanceof String || condition.value() instanceof Boolean || condition.value() instanceof Number))
            problems.add(new Problem("VALUE_UNSUPPORTED", "'" + node + "' compares " + condition.variable() + " with a list or map. Blocks compare with a string, number, boolean or null.", line, 0));
    }

    // ---- definition → Blockly state ----

    private ObjectNode build(WorkflowDefinition definition, Facts facts, ObjectNode current, List<String> notes) {
        ArrayNode tops = current.path("blocks").path("blocks") instanceof ArrayNode array ? array.deepCopy() : json.createArrayNode();
        int startIndex = -1;
        for (int i = 0; i < tops.size(); i++) if (tops.get(i).path("type").asText().equals("workflow_start")) { startIndex = i; break; }
        JsonNode oldStart = startIndex < 0 ? null : tops.get(startIndex);
        Map<String, JsonNode> oldNodes = new HashMap<>();
        List<JsonNode> disabledNodes = new ArrayList<>();
        if (oldStart != null) for (JsonNode node : chain(oldStart.path("inputs").path("NODES").path("block"))) {
            if (disabled(node)) disabledNodes.add(node);
            else if (!node.path("fields").path("NAME").asText("").isBlank()) oldNodes.putIfAbsent(fieldText(node, "NAME"), node);
        }
        List<String> order = new ArrayList<>();
        for (String name : facts.order()) if (definition.nodes().containsKey(name) && !order.contains(name)) order.add(name);
        new TreeSet<>(definition.nodes().keySet()).forEach(name -> { if (!order.contains(name)) order.add(name); });

        List<ObjectNode> nodes = new ArrayList<>();
        for (String name : order) {
            WorkflowNode node = definition.nodes().get(name);
            if (node.type() == WorkflowNodeType.JOIN) continue;
            nodes.add(node(node, definition, facts, oldNodes.get(name)));
        }
        for (JsonNode kept : disabledNodes) nodes.add(stripNext(kept));
        if (!disabledNodes.isEmpty()) notes.add(disabledNodes.size() + " disabled block(s) are not part of the Groovy and were kept unchanged at the end of the workflow.");

        ObjectNode start = reuse("workflow_start", oldStart);
        if (oldStart == null) { start.put("x", 20); start.put("y", 20); }
        ObjectNode fields = start.putObject("fields");
        fields.put("START", definition.startNode());
        fields.put("START_EVENT", definition.metadata().getOrDefault("startEvent", ""));
        fields.put("CORRELATE_BY", definition.metadata().getOrDefault("correlateBy", ""));
        ObjectNode inputs = start.putObject("inputs");
        if (!nodes.isEmpty()) inputs.putObject("NODES").set("block", link(nodes));
        if (startIndex < 0) tops.insert(0, start); else tops.set(startIndex, start);

        ObjectNode root = current.deepCopy();
        ObjectNode blocks = root.putObject("blocks");
        blocks.put("languageVersion", current.path("blocks").path("languageVersion").asInt(0));
        blocks.set("blocks", tops);
        return root;
    }

    private ObjectNode node(WorkflowNode node, WorkflowDefinition definition, Facts facts, JsonNode old) {
        String name = node.name();
        return switch (node.type()) {
            case STEP -> {
                ObjectNode block = block("workflow_step", old, "NAME", name, "ACTION", node.action());
                WorkflowTransition success = transition(node, "success"), failure = transition(node, "failure");
                ObjectNode fields = (ObjectNode) block.get("fields");
                fields.put("SUCCESS", success.targetNode());
                fields.put("FAILURE", failure == null ? "" : failure.targetNode());
                fields.put("ON_EVENT", facts.triggers().getOrDefault(name, ""));
                fields.put("SUCCESS_EVENT", success.emittedEvent() == null ? "" : success.emittedEvent().value());
                ListenerInvocation call = node.listenerInvocation();
                fields.put("LISTENER", call == null ? "" : call.listenerId());
                fields.put("METHOD", call == null ? "" : call.methodName());
                ListenerArgument argument = call == null || call.arguments().isEmpty() ? null : call.arguments().get(0);
                fields.put("ARGUMENT", argument == null ? "NONE" : argument instanceof ListenerArgument.CurrentEvent ? "EVENT"
                        : argument instanceof ListenerArgument.CurrentContext ? "CONTEXT" : "VALUE");
                fields.put("ARGUMENT_VALUE", argument instanceof ListenerArgument.Literal literal ? jsonLiteral(literal.value()) : "");
                List<ObjectNode> options = new ArrayList<>();
                if (node.retryPolicy() != null) options.add(block("option_retry", child(old, "OPTIONS", "option_retry", 0),
                        "MAX_ATTEMPTS", Integer.toString(node.retryPolicy().maxAttempts()), "BACKOFF", duration(node.retryPolicy().backoff())));
                if (node.timeout() != null) options.add(timeout(node.timeout(), child(old, "OPTIONS", "option_timeout", 0)));
                statements(block, "OPTIONS", options, old);
                yield block;
            }
            case WAIT -> {
                WaitDefinition wait = node.waitDefinition();
                ObjectNode block = block("workflow_wait", old, "NAME", name, "EVENT", wait.eventName().value(),
                        "CORRELATE_BY", wait.correlateBy() == null ? "" : wait.correlateBy(), "NEXT", wait.targetNode());
                statements(block, "OPTIONS", node.timeout() == null ? List.of() : List.of(timeout(node.timeout(), child(old, "OPTIONS", "option_timeout", 0))), old);
                yield block;
            }
            case GATEWAY -> gateway(node, old);
            case LOOP -> {
                LoopDefinition loop = node.loop();
                ObjectNode block = block("workflow_loop", old, "NAME", name, "MAX", Integer.toString(loop.maxIterations()), "DO_STEP", loop.stepNode(), "NEXT", loop.nextNode());
                ((ObjectNode) block.putObject("inputs")).putObject("WHILE").set("block", condition(loop.whileCondition(), child(old, "WHILE", null, 0)));
                yield block;
            }
            case FORK -> {
                ForkDefinition fork = node.fork();
                JoinDefinition join = definition.nodes().get(fork.joinNode()).join();
                ObjectNode block = block("workflow_fork", old, "NAME", name);
                List<String> branchOrder = new ArrayList<>(facts.branches().getOrDefault(name, List.of()));
                new TreeSet<>(fork.branches().keySet()).forEach(id -> { if (!branchOrder.contains(id)) branchOrder.add(id); });
                List<ObjectNode> branches = new ArrayList<>();
                int index = 0;
                for (String id : branchOrder) if (fork.branches().containsKey(id))
                    branches.add(block("fork_branch", child(old, "BRANCHES", "fork_branch", index++), "BRANCH", id, "TARGET", fork.branches().get(id)));
                statements(block, "BRANCHES", branches, old);
                boolean all = join.requiredBranches().equals(branchOrder);
                ObjectNode joinBlock = block("fork_join", child(old, "JOIN", "fork_join", 0), "NAME", fork.joinNode(),
                        "WHEN_COMPLETE", all ? "" : String.join(", ", join.requiredBranches()), "NEXT", join.nextNode(),
                        "EMIT", join.emittedEvent() == null ? "" : join.emittedEvent().value());
                statements(block, "JOIN", List.of(joinBlock), old);
                yield block;
            }
            case SUB_WORKFLOW -> {
                SubWorkflowDefinition sub = node.subWorkflow();
                ObjectNode block = block("workflow_subworkflow", old, "NAME", name, "WORKFLOW", sub.workflowName(), "VERSION", sub.workflowVersion(),
                        "SUCCESS_EVENT", sub.successEvent().value(), "SUCCESS", sub.successTargetNode(),
                        "FAILURE_EVENT", sub.failureEvent().value(), "FAILURE", sub.failureTargetNode());
                List<String> inputOrder = new ArrayList<>(facts.inputs().getOrDefault(name, List.of()));
                new TreeSet<>(sub.inputMappings().keySet()).forEach(v -> { if (!inputOrder.contains(v)) inputOrder.add(v); });
                List<ObjectNode> inputs = new ArrayList<>();
                int index = 0;
                for (String variable : inputOrder) if (sub.inputMappings().containsKey(variable))
                    inputs.add(block("subworkflow_input", child(old, "INPUTS", "subworkflow_input", index++), "VARIABLE", variable, "AS", sub.inputMappings().get(variable)));
                statements(block, "INPUTS", inputs, old);
                yield block;
            }
            default -> block("workflow_end", old, "NAME", name);
        };
    }

    private ObjectNode gateway(WorkflowNode node, JsonNode old) {
        List<WorkflowTransition> routes = node.transitions().stream().filter(t -> t.condition() != null).toList();
        WorkflowTransition fallback = node.transitions().stream().filter(t -> t.condition() == null).findFirst().orElse(null);
        // Keep an existing simple Exclusive branch block when the gateway still has its one comparison and fallback.
        if (old != null && old.path("type").asText().equals("workflow_branch") && routes.size() == 1 && fallback != null && routes.get(0).condition().predicate() == null) {
            ObjectNode block = block("workflow_branch", old, "NAME", node.name(), "TRUE_TARGET", routes.get(0).targetNode(), "FALSE_TARGET", fallback.targetNode());
            comparisonFields((ObjectNode) block.get("fields"), routes.get(0).condition());
            return block;
        }
        ObjectNode block = block("workflow_gateway", old, "NAME", node.name(), "OTHERWISE", fallback == null ? "" : fallback.targetNode());
        List<ObjectNode> whens = new ArrayList<>();
        for (int i = 0; i < routes.size(); i++) {
            JsonNode oldWhen = child(old, "CONDITIONS", "gateway_when", i);
            ObjectNode when = block("gateway_when", oldWhen, "TARGET", routes.get(i).targetNode());
            ((ObjectNode) when.putObject("inputs")).putObject("CONDITION").set("block", condition(routes.get(i).condition(), child(oldWhen, "CONDITION", null, 0)));
            whens.add(when);
        }
        statements(block, "CONDITIONS", whens, old);
        return block;
    }

    private ObjectNode condition(BranchCondition condition, JsonNode old) {
        if (condition.predicate() != null) {
            String arguments = condition.arguments().isEmpty() ? "" : jsonLiteral(new TreeMap<>(condition.arguments()));
            return block("condition_predicate", old, "PREDICATE", condition.predicate(), "ARGUMENTS", arguments);
        }
        ObjectNode block = block("condition_compare", old);
        comparisonFields((ObjectNode) block.get("fields"), condition);
        return block;
    }

    private static void comparisonFields(ObjectNode fields, BranchCondition condition) {
        Object value = condition.value();
        fields.put("VARIABLE", condition.variable());
        fields.put("OPERATOR", condition.operator());
        fields.put("VALUE_TYPE", value == null ? "NULL" : value instanceof Boolean ? "BOOLEAN" : value instanceof Number ? "NUMBER" : "STRING");
        fields.put("VALUE", value == null ? "" : value instanceof BigDecimal decimal ? decimal.toPlainString() : value.toString());
    }

    private ObjectNode timeout(TimeoutDefinition timeout, JsonNode old) {
        return block("option_timeout", old, "DURATION", duration(timeout.duration()), "TARGET", timeout.targetNode() == null ? "" : timeout.targetNode(),
                "EMIT", timeout.emittedEvent() == null ? "" : timeout.emittedEvent().value());
    }

    /** A block of {@code type}, keeping the old block's ID, layout, comment and collapsed state when the type matches. */
    private ObjectNode block(String type, JsonNode old, String... fieldPairs) {
        ObjectNode block = reuse(type, old);
        ObjectNode fields = block.putObject("fields");
        for (int i = 0; i + 1 < fieldPairs.length; i += 2) fields.put(fieldPairs[i], fieldPairs[i + 1]);
        return block;
    }

    private ObjectNode reuse(String type, JsonNode old) {
        ObjectNode block = json.createObjectNode();
        block.put("type", type);
        if (old != null && old.isObject() && old.path("type").asText().equals(type)) {
            for (var property : old.properties())
                if (!Set.of("type", "fields", "inputs", "next").contains(property.getKey())) block.set(property.getKey(), property.getValue().deepCopy());
        }
        if (!block.hasNonNull("id")) block.put("id", newId());
        return block;
    }

    /** Attaches a statement chain, followed by the old block's disabled children in that input (kept unchanged). */
    private void statements(ObjectNode block, String input, List<ObjectNode> children, JsonNode old) {
        List<ObjectNode> all = new ArrayList<>(children);
        if (old != null && old.path("type").asText().equals(block.path("type").asText()))
            for (JsonNode child : chain(old.path("inputs").path(input).path("block"))) if (disabled(child)) all.add(stripNext(child));
        if (all.isEmpty()) return;
        ObjectNode inputs = block.has("inputs") ? (ObjectNode) block.get("inputs") : block.putObject("inputs");
        inputs.putObject(input).set("block", link(all));
    }

    private ObjectNode link(List<ObjectNode> chain) {
        for (int i = chain.size() - 2; i >= 0; i--) chain.get(i).putObject("next").set("block", chain.get(i + 1));
        return chain.get(0);
    }

    private static ObjectNode stripNext(JsonNode node) {
        ObjectNode copy = (ObjectNode) node.deepCopy();
        copy.remove("next");
        return copy;
    }

    /** The {@code index}-th enabled child of {@code type} (any type when null) in an old block's input, for ID reuse. */
    private static JsonNode child(JsonNode old, String input, String type, int index) {
        if (old == null) return null;
        int seen = 0;
        for (JsonNode child : chain(old.path("inputs").path(input).path("block"))) {
            if (disabled(child) || (type != null && !child.path("type").asText().equals(type))) continue;
            if (seen++ == index) return child;
        }
        return null;
    }

    private static List<JsonNode> chain(JsonNode first) {
        List<JsonNode> out = new ArrayList<>();
        for (JsonNode current = first; current != null && current.isObject() && out.size() <= WorkflowGenerationService.MAX_BLOCKS; current = current.path("next").path("block"))
            out.add(current);
        return out;
    }

    private static boolean disabled(JsonNode node) {
        return node.path("disabled").asBoolean(false) || (node.has("enabled") && !node.path("enabled").asBoolean(true))
                || (node.path("disabledReasons").isArray() && !node.path("disabledReasons").isEmpty());
    }

    private static String fieldText(JsonNode node, String name) {
        JsonNode value = node.path("fields").path(name);
        return (value.isValueNode() ? value.asText() : value.path("value").asText()).strip();
    }

    private static WorkflowTransition transition(WorkflowNode node, String name) {
        return node.transitions().stream().filter(t -> name.equals(t.name())).findFirst().orElse(null);
    }

    /** ISO-8601 with whole days kept as days, e.g. P2D rather than PT48H. */
    static String duration(Duration value) {
        if (value.isZero()) return "PT0S";
        long days = value.toDays();
        Duration rest = value.minusDays(days);
        if (days == 0) return rest.toString();
        return rest.isZero() ? "P" + days + "D" : "P" + days + "D" + rest.toString().substring(1);
    }

    private String jsonLiteral(Object value) {
        if (value == null) return "null";
        if (value instanceof BigDecimal decimal) return decimal.toPlainString();
        if (value instanceof Number || value instanceof Boolean) return value.toString();
        if (value instanceof Map<?, ?> map) {
            StringJoiner out = new StringJoiner(", ", "{", "}");
            new TreeMap<>(map.entrySet().stream().collect(java.util.stream.Collectors.toMap(e -> String.valueOf(e.getKey()), Map.Entry::getValue)))
                    .forEach((key, item) -> out.add(json.writeValueAsString(key) + ": " + jsonLiteral(item)));
            return out.toString();
        }
        if (value instanceof List<?> list) {
            StringJoiner out = new StringJoiner(", ", "[", "]");
            for (Object item : list) out.add(jsonLiteral(item));
            return out.toString();
        }
        return json.writeValueAsString(value.toString());
    }

    private String newId() {
        StringBuilder id = new StringBuilder(20);
        for (int i = 0; i < 20; i++) id.append(ID_CHARACTERS.charAt(random.nextInt(ID_CHARACTERS.length())));
        return id.toString();
    }

    private static Conversion refuse(Problem problem) { return new Conversion("refused", "", "", "", List.of(problem), List.of()); }
    private static String firstLine(Throwable failure) {
        String value = failure.getMessage();
        if (value == null || value.isBlank()) return failure.getClass().getSimpleName();
        int newline = value.indexOf('\n');
        return newline < 0 ? value : value.substring(0, newline);
    }

    // ---- source facts the compiled definition does not keep ----

    /**
     * Declaration order, line numbers, fork branch and sub-workflow input order, and step {@code on} events. The text
     * has already compiled, so it is only parsed (to CONVERSION, never compiled or run) to read these.
     */
    record Facts(List<String> order, Map<String, Integer> lines, Map<String, String> triggers, Map<String, List<String>> branches, Map<String, List<String>> inputs) {}

    static Facts scan(String groovy) {
        SourceUnit unit = SourceUnit.create("editor.groovy", groovy);
        unit.parse(); unit.completePhase(); unit.nextPhase(); unit.convert();
        ModuleNode module = unit.getAST();
        List<String> order = new ArrayList<>();
        Map<String, Integer> lines = new HashMap<>();
        Map<String, String> triggers = new TreeMap<>();
        Map<String, List<String>> branches = new HashMap<>(), inputs = new HashMap<>();
        for (MethodCallExpression root : calls(module.getStatementBlock())) {
            if (!"workflow".equals(root.getMethodAsString())) continue;
            ClosureExpression body = closure(root);
            if (body == null) continue;
            for (MethodCallExpression call : calls(body.getCode())) {
                String method = call.getMethodAsString(), name = firstString(call);
                if (name == null || !Set.of("step", "waitFor", "gateway", "fork", "loop", "subWorkflow", "end").contains(method)) continue;
                order.add(name);
                lines.putIfAbsent(name, call.getLineNumber());
                ClosureExpression closure = closure(call);
                if (closure == null) continue;
                for (MethodCallExpression item : calls(closure.getCode())) {
                    String itemMethod = item.getMethodAsString();
                    if (method.equals("step") && "on".equals(itemMethod) && firstString(item) != null) triggers.put(name, firstString(item).trim().toLowerCase(Locale.ROOT));
                    if (method.equals("fork") && "branch".equals(itemMethod) && firstString(item) != null) branches.computeIfAbsent(name, k -> new ArrayList<>()).add(firstString(item));
                    if (method.equals("fork") && "join".equals(itemMethod) && firstString(item) != null) { order.add(firstString(item)); lines.putIfAbsent(firstString(item), item.getLineNumber()); }
                    if (method.equals("subWorkflow") && "input".equals(itemMethod)) {
                        Object variable = named(item, "variable");
                        if (variable instanceof String text) inputs.computeIfAbsent(name, k -> new ArrayList<>()).add(text);
                    }
                }
            }
        }
        return new Facts(List.copyOf(order), Map.copyOf(lines), Map.copyOf(triggers), Map.copyOf(branches), Map.copyOf(inputs));
    }

    private static List<MethodCallExpression> calls(Statement code) {
        List<MethodCallExpression> out = new ArrayList<>();
        if (code instanceof BlockStatement block) for (Statement statement : block.getStatements()) out.addAll(calls(statement));
        else if (code instanceof ExpressionStatement statement && statement.getExpression() instanceof MethodCallExpression call) out.add(call);
        return out;
    }

    private static List<Expression> arguments(MethodCallExpression call) {
        return call.getArguments() instanceof TupleExpression tuple ? tuple.getExpressions() : List.of(call.getArguments());
    }

    private static ClosureExpression closure(MethodCallExpression call) {
        for (Expression argument : arguments(call)) if (argument instanceof ClosureExpression closure) return closure;
        return null;
    }

    private static String firstString(MethodCallExpression call) {
        for (Expression argument : arguments(call)) if (argument instanceof ConstantExpression constant && constant.getValue() instanceof String text) return text;
        return null;
    }

    private static Object named(MethodCallExpression call, String key) {
        for (Expression argument : arguments(call)) if (argument instanceof MapExpression map)
            for (MapEntryExpression entry : map.getMapEntryExpressions())
                if (entry.getKeyExpression() instanceof ConstantExpression k && key.equals(k.getValue()) && entry.getValueExpression() instanceof ConstantExpression v) return v.getValue();
        return null;
    }
}
