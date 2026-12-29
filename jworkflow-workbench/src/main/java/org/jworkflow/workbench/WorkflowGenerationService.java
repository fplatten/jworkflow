package org.jworkflow.workbench;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.format.DateTimeParseException;
import java.util.*;
import java.util.regex.Pattern;
import org.jworkflow.definition.WorkflowDefinitionText;
import org.jworkflow.dsl.GroovyWorkflowDslCompiler;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Pure, bounded validation and the single canonical Groovy emitter (GEN-02) for the CORE-03 palette: one block per
 * pinned-core DSL construct except parallel/inclusive gateways and {@code run} listener invocations.
 */
public final class WorkflowGenerationService {
    public static final int MAX_BLOCKS = 500;
    public static final int MAX_DEPTH = 10;
    public static final String RULESET_VERSION = "m3-rules-1";
    /** Blocks that sit in the Start block's node chain and become workflow nodes. */
    static final Set<String> NODE_TYPES = Set.of("workflow_step", "workflow_branch", "workflow_wait", "workflow_gateway",
            "workflow_loop", "workflow_fork", "workflow_subworkflow", "workflow_end");
    /** Where each part block may be attached: {@code parentType.INPUT}. */
    static final Map<String, Set<String>> PART_PLACEMENT = Map.of(
            "option_retry", Set.of("workflow_step.OPTIONS"),
            "option_timeout", Set.of("workflow_step.OPTIONS", "workflow_wait.OPTIONS"),
            "gateway_when", Set.of("workflow_gateway.CONDITIONS"),
            "condition_compare", Set.of("gateway_when.CONDITION", "workflow_loop.WHILE"),
            "condition_predicate", Set.of("gateway_when.CONDITION", "workflow_loop.WHILE"),
            "fork_branch", Set.of("workflow_fork.BRANCHES"),
            "fork_join", Set.of("workflow_fork.JOIN"),
            "subworkflow_input", Set.of("workflow_subworkflow.INPUTS"));
    private static final Set<String> TYPES = types();
    /** Fields that name another workflow node. */
    static final Set<String> TARGET_FIELDS = Set.of("START", "SUCCESS", "FAILURE", "TRUE_TARGET", "FALSE_TARGET", "NEXT", "TARGET", "OTHERWISE", "DO_STEP");
    private static final Set<String> OPERATORS = Set.of("eq", "ne", "gt", "gte", "lt", "lte", "contains");
    private static final Pattern EVENT = Pattern.compile("[a-z][a-z0-9_]*\\.[a-z][a-z0-9_]*");
    private static final Set<String> JAVA_KEYWORDS = Set.of("abstract", "assert", "boolean", "break", "byte", "case", "catch", "char", "class", "const", "continue", "default", "do", "double", "else", "enum", "extends", "final", "finally", "float", "for", "goto", "if", "implements", "import", "instanceof", "int", "interface", "long", "native", "new", "package", "private", "protected", "public", "return", "short", "static", "strictfp", "super", "switch", "synchronized", "this", "throw", "throws", "transient", "try", "void", "volatile", "while", "true", "false", "null", "var", "yield", "record", "sealed", "permits", "non-sealed", "_");
    /** Blockly nests each chained block about two JSON levels deep; 500 blocks exceed Jackson's default nesting limit. */
    static final int MAX_JSON_DEPTH = 2_500;
    private final JsonMapper json = workflowJson();
    private static final JsonMapper LITERALS = JsonMapper.builder().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build();

    private static Set<String> types() {
        Set<String> all = new HashSet<>(NODE_TYPES);
        all.add("workflow_start");
        all.addAll(PART_PLACEMENT.keySet());
        return Set.copyOf(all);
    }

    /** Bounded mapper for workflow documents: deep enough for the 500-block scale target, still a hard limit. */
    static JsonMapper workflowJson() {
        var factory = tools.jackson.core.json.JsonFactory.builder()
                .streamReadConstraints(tools.jackson.core.StreamReadConstraints.builder().maxNestingDepth(MAX_JSON_DEPTH).build())
                .streamWriteConstraints(tools.jackson.core.StreamWriteConstraints.builder().maxNestingDepth(MAX_JSON_DEPTH).build()).build();
        return JsonMapper.builder(factory).build();
    }

    /** Refuses a rewrite when a future editor's block would be lost by this fixed MVP palette. */
    public static boolean hasUnsupportedBlock(String blockly) {
        try {
            JsonNode root = workflowJson().readTree(blockly == null || blockly.isBlank() ? "{}" : blockly);
            JsonNode blocks = root.path("blocks");
            if (blocks.isMissingNode() || blocks.isNull()) return false;
            if (!blocks.isObject()) return true;
            JsonNode top = blocks.path("blocks");
            return (!top.isMissingNode() && !top.isArray()) || hasUnsupported(top);
        } catch (RuntimeException malformed) { return true; }
    }

    private static boolean hasUnsupported(JsonNode values) {
        if (!values.isArray()) return false;
        for (JsonNode value : values) if (hasUnsupportedBlockNode(value)) return true;
        return false;
    }

    private static boolean hasUnsupportedBlockNode(JsonNode block) {
        if (!TYPES.contains(block.path("type").asText())) return true;
        JsonNode inputs = block.path("inputs");
        if (inputs.isObject()) for (var input : inputs.properties()) if (hasUnsupportedBlockNodeOrMissing(input.getValue().path("block"))) return true;
        return hasUnsupportedBlockNodeOrMissing(block.path("next").path("block"));
    }

    private static boolean hasUnsupportedBlockNodeOrMissing(JsonNode block) {
        return !block.isMissingNode() && !block.isNull() && hasUnsupportedBlockNode(block);
    }

    public GenerationResult generate(ProjectWorkspace.DraftView draft, List<ProjectWorkspace.Binding> bindings,
            boolean replacement, String replacementHash) {
        Checked checked = check(draft, bindings);
        List<Diagnostic> diagnostics = checked.diagnostics();
        String groovy = checked.groovy();
        List<SourceRange> sourceMap = checked.sourceMap();
        return new GenerationResult(draft.documentId(), draft.revision(), draft.hash(), RULESET_VERSION,
                List.copyOf(diagnostics), sharedRules(draft, checked.parsed()), groovy, sourceMap,
                new Compatibility("0.1.0-SNAPSHOT", "Groovy restricted DSL", "Java 17+"), replacement, replacementHash,
                groovy.isEmpty() ? "blocked" : "ready");
    }

    /**
     * Emits Groovy for unsaved editor blocks (GEN-04). It needs no project, name or version and does not check actions
     * against project code: those belong to Generate. {@code empty} means there are no blocks yet; {@code problems} still
     * returns the Groovy for the blocks as they are, with the problems that Generate (and the core) would report.
     */
    public GroovyView view(ProjectWorkspace.DraftView draft) {
        Parsed parsed = parse(draft.blockly(), new ArrayList<>());
        if (parsed.all().isEmpty()) return new GroovyView("empty", "", List.of());
        String engineId = draft.engineId().isBlank() ? "workflow" : draft.engineId(), version = draft.version().isBlank() ? "1.0.0" : draft.version();
        Checked checked = check(new ProjectWorkspace.DraftView("", "", engineId, version, "", "", 0, "", draft.blockly()), null, false);
        if (!checked.groovy().isEmpty()) return new GroovyView("ready", checked.groovy(), checked.diagnostics());
        // Incomplete blocks still show as Groovy: the text reflects the blocks exactly as they are, with the problems listed.
        if (parsed.top().stream().noneMatch(b -> b.type().equals("workflow_start")))
            return new GroovyView("problems", "", checked.diagnostics());
        return new GroovyView("problems", emit(engineId, version, parsed).source(), checked.diagnostics());
    }

    private Checked check(ProjectWorkspace.DraftView draft, List<ProjectWorkspace.Binding> bindings) {
        return check(draft, bindings, true);
    }

    /** {@code bindings} null skips action discovery checks; {@code metadata} false skips name/version/package checks. */
    private Checked check(ProjectWorkspace.DraftView draft, List<ProjectWorkspace.Binding> bindings, boolean metadata) {
        List<Diagnostic> diagnostics = new ArrayList<>();
        Parsed parsed = parse(draft.blockly(), diagnostics);
        if (metadata) validateMetadata(draft, diagnostics);
        validateGraph(parsed, bindings, draft.javaPackage(), diagnostics);
        if (hasErrors(diagnostics)) return new Checked(parsed, diagnostics, "", List.of());
        Emission emission = emit(draft.engineId(), draft.version(), parsed);
        try {
            new GroovyWorkflowDslCompiler().compile(new WorkflowDefinitionText(draft.engineId() + ".groovy", emission.source()));
        } catch (RuntimeException | LinkageError rejected) {
            diagnostics.add(error("CORE_REJECTED", "Pinned core rejected the generated definition: " + safe(rejected), "", "", "Correct the highlighted workflow structure."));
            return new Checked(parsed, diagnostics, "", List.of());
        }
        return new Checked(parsed, diagnostics, emission.source(), emission.sourceMap());
    }

    Parsed parse(String blockly, List<Diagnostic> diagnostics) {
        try {
            JsonNode root = json.readTree(blockly == null || blockly.isBlank() ? "{}" : blockly);
            JsonNode tops = root.path("blocks").path("blocks");
            if (!tops.isArray()) return new Parsed(List.of(), List.of(), 0);
            ArrayList<Block> all = new ArrayList<>();
            ArrayList<Block> top = new ArrayList<>();
            int[] maxDepth = {0};
            for (JsonNode node : tops) top.add(read(node, 1, "", false, all, diagnostics, maxDepth));
            if (all.size() > MAX_BLOCKS) diagnostics.add(error("LIMIT_BLOCKS", "Workflow exceeds " + MAX_BLOCKS + " blocks.", "", "", "Delete blocks before generating."));
            return new Parsed(List.copyOf(top), List.copyOf(all), maxDepth[0]);
        } catch (RuntimeException invalid) {
            diagnostics.add(error("DOCUMENT_INVALID", "Blockly state is not valid JSON.", "", "", "Reload the saved draft or repair the document."));
            return new Parsed(List.of(), List.of(), 0);
        }
    }

    private Block read(JsonNode node, int depth, String placement, boolean parentDisabled, List<Block> all, List<Diagnostic> diagnostics, int[] maxDepth) {
        String id = text(node, "id"), type = text(node, "type");
        maxDepth[0] = Math.max(maxDepth[0], depth);
        if (depth > MAX_DEPTH) diagnostics.add(error("LIMIT_DEPTH", "Block nesting exceeds " + MAX_DEPTH + " levels.", id, "", "Flatten the workflow."));
        LinkedHashMap<String, String> fields = new LinkedHashMap<>();
        JsonNode fieldNode = node.path("fields");
        if (fieldNode.isObject()) fieldNode.properties().forEach(entry -> fields.put(entry.getKey(), entry.getValue().isValueNode() ? entry.getValue().asText() : entry.getValue().path("value").asText()));
        boolean ownDisabled = node.path("disabled").asBoolean(false)
                || (node.has("enabled") && !node.path("enabled").asBoolean(true))
                || (node.path("disabledReasons").isArray() && !node.path("disabledReasons").isEmpty());
        // Blockly greys out a disabled block's contents (not its following blocks), so contents count as disabled too.
        boolean disabled = ownDisabled || parentDisabled;
        LinkedHashMap<String, List<Block>> inputs = new LinkedHashMap<>();
        Block block = new Block(id, type, Map.copyOf(fields), disabled, placement, inputs);
        all.add(block);
        JsonNode inputNode = node.path("inputs");
        if (inputNode.isObject()) inputNode.properties().forEach(entry -> {
            JsonNode child = entry.getValue().path("block");
            List<Block> chain = new ArrayList<>();
            if (!child.isMissingNode() && !child.isNull()) readChain(child, depth + 1, type + "." + entry.getKey(), disabled, chain, all, diagnostics, maxDepth);
            inputs.put(entry.getKey(), chain);
        });
        return block;
    }

    private void readChain(JsonNode node, int depth, String placement, boolean parentDisabled, List<Block> destination, List<Block> all, List<Diagnostic> diagnostics, int[] maxDepth) {
        JsonNode current = node;
        int guard = 0;
        while (!current.isMissingNode() && !current.isNull() && guard++ <= MAX_BLOCKS) {
            destination.add(read(current, depth, placement, parentDisabled, all, diagnostics, maxDepth));
            current = current.path("next").path("block");
        }
    }

    private static List<SharedRuleResult> sharedRules(ProjectWorkspace.DraftView draft, Parsed parsed) {
        return List.of(
                shared("required", "name", SharedValidationRules.REQUIRED, draft.name().length()),
                shared("required", "engineId", SharedValidationRules.REQUIRED, draft.engineId().length()),
                shared("required", "version", SharedValidationRules.REQUIRED, draft.version().length()),
                shared("maximum", "blocks", SharedValidationRules.MAX_BLOCKS, parsed.all().size()),
                shared("maximum", "depth", SharedValidationRules.MAX_DEPTH, parsed.maxDepth()));
    }
    private static SharedRuleResult shared(String rule, String location, int ruleId, int value) {
        return new SharedRuleResult(rule, location, value, SharedValidationRules.check(ruleId, value));
    }

    private void validateMetadata(ProjectWorkspace.DraftView draft, List<Diagnostic> out) {
        if (!draft.javaPackage().isBlank() && !isJavaPackage(draft.javaPackage()))
            out.add(error("JAVA_PACKAGE_INVALID", "Java package is not a valid package name: " + draft.javaPackage(), "", "javaPackage", "Enter a dotted package name such as com.example.orders."));
        required(draft.name(), "META_NAME_REQUIRED", "Workflow name is required.", "name", out);
        required(draft.engineId(), "META_ENGINE_ID_REQUIRED", "Engine ID is required.", "engineId", out);
        required(draft.version(), "META_VERSION_REQUIRED", "Workflow version is required.", "version", out);
        if (!draft.engineId().isBlank() && !draft.engineId().matches("[A-Za-z][A-Za-z0-9._-]{0,127}"))
            out.add(error("META_ENGINE_ID_INVALID", "Engine ID must start with a letter and contain only letters, digits, dot, underscore or hyphen.", "", "engineId", "Rename the workflow or correct its engine ID."));
    }

    private void validateGraph(Parsed parsed, List<ProjectWorkspace.Binding> bindings, String javaPackage, List<Diagnostic> out) {
        List<Block> starts = parsed.top().stream().filter(b -> b.type().equals("workflow_start")).toList();
        if (starts.isEmpty()) out.add(error("START_REQUIRED", "Add one workflow start block.", "", "", "Insert a Start block and attach workflow nodes."));
        if (starts.size() > 1) starts.subList(1, starts.size()).forEach(b -> out.add(error("START_MULTIPLE", "Only one workflow start block is supported.", b.id(), "", "Delete the extra Start block.")));
        Set<Block> attached = Collections.newSetFromMap(new IdentityHashMap<>());
        starts.forEach(start -> { attached.add(start); collect(start.children(), attached); });
        for (Block block : parsed.all()) {
            if (!TYPES.contains(block.type())) out.add(error("BLOCK_UNSUPPORTED", "Unsupported block type: " + block.type(), block.id(), "", "Delete the block or use a supported palette item."));
            if (!attached.contains(block)) out.add(block.disabled()
                    ? warning("BLOCK_ORPHAN_DISABLED", "Disabled detached block is ignored.", block.id(), "", "Attach or delete it before enabling it.")
                    : error("BLOCK_ORPHAN", "Enabled detached block cannot be generated.", block.id(), "", "Attach it beneath the Start block or disable it."));
            else if (!block.disabled() && TYPES.contains(block.type()) && !block.type().equals("workflow_start") && !placedCorrectly(block))
                out.add(error("BLOCK_MISPLACED", "A " + label(block.type()) + " block cannot be placed here.", block.id(), "", placementHint(block.type())));
        }
        if (starts.isEmpty()) return;
        Block start = starts.get(0);
        required(field(start, "START"), "START_TARGET_REQUIRED", "Start target is required.", start.id(), "START", out);
        event(start, "START_EVENT", false, out);
        List<Block> nodes = enabled(start, "NODES").stream().filter(b -> NODE_TYPES.contains(b.type())).toList();
        LinkedHashMap<String, Block> names = new LinkedHashMap<>();
        Set<String> actions = bindings == null ? null : new LinkedHashSet<>();
        if (bindings != null) bindings.stream().filter(b -> b.role().equals("command")).forEach(b -> { actions.add(b.name()); actions.add(b.packageName().isBlank() ? b.name() : b.packageName() + "." + b.name()); });
        List<Block> named = new ArrayList<>(nodes);
        for (Block node : nodes) if (node.type().equals("workflow_fork")) named.addAll(enabled(node, "JOIN"));
        for (Block node : named) {
            String name = field(node, "NAME");
            required(name, "NODE_NAME_REQUIRED", "Node name is required.", node.id(), "NAME", out);
            if (!name.isBlank() && names.putIfAbsent(name, node) != null) out.add(error("NODE_NAME_DUPLICATE", "Node name is duplicated: " + name, node.id(), "NAME", "Use a unique node name."));
        }
        for (Block node : nodes) {
            switch (node.type()) {
                case "workflow_step" -> validateStep(node, actions, javaPackage, out);
                case "workflow_branch" -> {
                    validateComparison(node, out);
                    required(field(node, "TRUE_TARGET"), "TRUE_TARGET_REQUIRED", "Matching target is required.", node.id(), "TRUE_TARGET", out);
                    required(field(node, "FALSE_TARGET"), "FALSE_TARGET_REQUIRED", "Fallback target is required.", node.id(), "FALSE_TARGET", out);
                    identical(node, "TRUE_TARGET", "FALSE_TARGET", out);
                }
                case "workflow_wait" -> {
                    required(field(node, "EVENT"), "EVENT_REQUIRED", "The event to wait for is required.", node.id(), "EVENT", out);
                    event(node, "EVENT", false, out);
                    required(field(node, "NEXT"), "NEXT_REQUIRED", "The node to continue with is required.", node.id(), "NEXT", out);
                    options(node, Set.of("option_timeout"), out);
                }
                case "workflow_gateway" -> {
                    List<Block> routes = enabled(node, "CONDITIONS");
                    if (routes.isEmpty()) out.add(error("GATEWAY_ROUTE_REQUIRED", "A gateway needs at least one When route.", node.id(), "", "Attach a When route inside the gateway."));
                    Set<String> targets = new HashSet<>();
                    for (Block route : routes) {
                        required(field(route, "TARGET"), "TARGET_REQUIRED", "The When route needs a node to go to.", route.id(), "TARGET", out);
                        condition(route, "CONDITION", out);
                        if (!field(route, "TARGET").isBlank() && !targets.add(field(route, "TARGET"))) duplicateTarget(node, route, "TARGET", out);
                    }
                    if (!field(node, "OTHERWISE").isBlank() && !targets.add(field(node, "OTHERWISE"))) duplicateTarget(node, node, "OTHERWISE", out);
                }
                case "workflow_loop" -> {
                    condition(node, "WHILE", out);
                    positive(node, "MAX", "MAX_ITERATIONS_INVALID", "Maximum iterations must be a whole number of at least 1.", out);
                    required(field(node, "DO_STEP"), "DO_STEP_REQUIRED", "The step the loop repeats is required.", node.id(), "DO_STEP", out);
                    required(field(node, "NEXT"), "NEXT_REQUIRED", "The node to continue with after the loop is required.", node.id(), "NEXT", out);
                }
                case "workflow_fork" -> validateFork(node, out);
                case "workflow_subworkflow" -> {
                    required(field(node, "WORKFLOW"), "SUBWORKFLOW_REQUIRED", "The sub-workflow name is required.", node.id(), "WORKFLOW", out);
                    required(field(node, "VERSION"), "SUBWORKFLOW_VERSION_REQUIRED", "The sub-workflow version is required.", node.id(), "VERSION", out);
                    for (String eventField : List.of("SUCCESS_EVENT", "FAILURE_EVENT")) {
                        required(field(node, eventField), "EVENT_REQUIRED", "The sub-workflow outcome needs an event to emit.", node.id(), eventField, out);
                        event(node, eventField, false, out);
                    }
                    required(field(node, "SUCCESS"), "SUCCESS_REQUIRED", "Success target is required.", node.id(), "SUCCESS", out);
                    required(field(node, "FAILURE"), "FAILURE_REQUIRED", "Failure target is required.", node.id(), "FAILURE", out);
                    Set<String> variables = new HashSet<>();
                    for (Block input : enabled(node, "INPUTS")) {
                        required(field(input, "VARIABLE"), "VARIABLE_REQUIRED", "The input variable is required.", input.id(), "VARIABLE", out);
                        required(field(input, "AS"), "INPUT_ALIAS_REQUIRED", "The name the sub-workflow receives is required.", input.id(), "AS", out);
                        if (!field(input, "VARIABLE").isBlank() && !variables.add(field(input, "VARIABLE")))
                            out.add(error("INPUT_DUPLICATE", "Input variable is mapped twice: " + field(input, "VARIABLE"), input.id(), "VARIABLE", "Map each variable once."));
                    }
                }
                default -> { }
            }
        }
        validateTriggers(start, nodes, out);
        Set<String> known = names.keySet();
        for (Block block : parsed.all()) {
            if (block.disabled() || !attached.contains(block)) continue;
            for (String target : TARGET_FIELDS) if (block.fields().containsKey(target)) reference(field(block, target), known, block, target, out);
        }
    }

    private void validateStep(Block node, Set<String> actions, String javaPackage, List<Diagnostic> out) {
        String action = field(node, "ACTION");
        if (callsListener(node)) {
            // `run { event, context -> context.listener("id").method(arg) }`: the user's registered listener does the work,
            // so no command or generated listener is involved and the action is optional.
            String method = field(node, "METHOD");
            required(method, "LISTENER_METHOD_REQUIRED", "The listener method to call is required.", node.id(), "METHOD", out);
            if (!method.isBlank() && (!isJavaIdentifier(method) || FORBIDDEN_LISTENER_METHODS.contains(method)))
                out.add(error("LISTENER_METHOD_INVALID", "Not a callable listener method name: " + method, node.id(), "METHOD", "Enter the name of a public method on your listener, such as request."));
            String argument = field(node, "ARGUMENT");
            if (!Set.of("", "NONE", "EVENT", "CONTEXT", "VALUE").contains(argument))
                out.add(error("LISTENER_ARGUMENT_UNSUPPORTED", "Choose nothing, the event, the context or a value.", node.id(), "ARGUMENT", "Choose a listener argument."));
            if (argument.equals("VALUE")) {
                try { LITERALS.readTree(field(node, "ARGUMENT_VALUE")); }
                catch (RuntimeException invalid) { out.add(error("LISTENER_VALUE_INVALID", "The listener argument must be a JSON literal, such as \"gold\", 5 or true.", node.id(), "ARGUMENT_VALUE", "Enter a JSON value.")); }
            }
        } else required(action, "ACTION_REQUIRED", "A command action is required.", node.id(), "ACTION", out);
        if (actions != null && !callsListener(node) && !action.isBlank() && !actions.contains(action)) {
            // INT-01: a missing command is proposed for creation as a record in the confirmed package.
            if (!isJavaIdentifier(action)) out.add(error("ACTION_UNKNOWN", "Command action was not discovered and is not a valid new Java class name: " + action, node.id(), "ACTION", "Choose a discovered command or enter a simple Java class name to create one."));
            else if (javaPackage == null || javaPackage.isBlank()) out.add(error("JAVA_PACKAGE_REQUIRED", "Command " + action + " was not discovered; a Java package is needed to create it.", node.id(), "ACTION", "Confirm a Java package or choose a discovered command."));
            else out.add(warning("COMMAND_WILL_BE_CREATED", "Command " + action + " was not discovered; the source proposal will create record " + javaPackage + "." + action + ".", node.id(), "ACTION", "Review the new command in the source proposal, or choose a discovered command."));
        }
        required(field(node, "SUCCESS"), "SUCCESS_REQUIRED", "Success target is required.", node.id(), "SUCCESS", out);
        identical(node, "SUCCESS", "FAILURE", out);
        event(node, "ON_EVENT", false, out);
        event(node, "SUCCESS_EVENT", false, out);
        options(node, Set.of("option_retry", "option_timeout"), out);
    }

    private void validateFork(Block node, List<Diagnostic> out) {
        List<Block> branches = enabled(node, "BRANCHES");
        if (branches.isEmpty()) out.add(error("FORK_BRANCH_REQUIRED", "A fork needs at least one Branch.", node.id(), "", "Attach Branch blocks inside the fork."));
        LinkedHashSet<String> ids = new LinkedHashSet<>();
        for (Block branch : branches) {
            String id = field(branch, "BRANCH");
            required(id, "BRANCH_ID_REQUIRED", "The branch ID is required.", branch.id(), "BRANCH", out);
            if (!id.isBlank() && !ids.add(id)) out.add(error("BRANCH_DUPLICATE", "Branch ID is duplicated: " + id, branch.id(), "BRANCH", "Use a unique branch ID within the fork."));
            required(field(branch, "TARGET"), "TARGET_REQUIRED", "The branch needs a node to go to.", branch.id(), "TARGET", out);
        }
        List<Block> joins = enabled(node, "JOIN");
        if (joins.size() != 1) { out.add(error("FORK_JOIN_REQUIRED", "A fork needs exactly one Join.", node.id(), "", "Attach one Join block to the fork.")); return; }
        Block join = joins.get(0);
        required(field(join, "NEXT"), "NEXT_REQUIRED", "The node to continue with after the join is required.", join.id(), "NEXT", out);
        event(join, "EMIT", false, out);
        List<String> waited = whenComplete(join, branches);
        Set<String> seen = new HashSet<>();
        for (String id : waited) {
            if (!ids.contains(id)) out.add(error("JOIN_BRANCH_UNKNOWN", "Join waits for a branch the fork does not declare: " + id, join.id(), "WHEN_COMPLETE", "List declared branch IDs separated by commas, or leave it blank for all."));
            if (!seen.add(id)) out.add(error("JOIN_BRANCH_DUPLICATE", "Join lists a branch twice: " + id, join.id(), "WHEN_COMPLETE", "List each branch once."));
        }
    }

    /** {@code on} is checked by the core: the event must be the start event (start step) or be emitted into the step. */
    private void validateTriggers(Block start, List<Block> nodes, List<Diagnostic> out) {
        for (Block node : nodes) {
            String trigger = field(node, "ON_EVENT");
            if (!node.type().equals("workflow_step") || trigger.isBlank()) continue;
            String name = field(node, "NAME");
            boolean delivered = (name.equals(field(start, "START")) && trigger.equals(field(start, "START_EVENT")))
                    || nodes.stream().anyMatch(other -> other.type().equals("workflow_step") && name.equals(field(other, "SUCCESS")) && trigger.equals(field(other, "SUCCESS_EVENT")));
            if (!delivered) out.add(error("ON_EVENT_NOT_DELIVERED", "Step '" + name + "' waits on " + trigger + ", but neither the start event nor a step routing here emits it.",
                    node.id(), "ON_EVENT", "Set it to the start event (for the start step), emit it on success from a step that routes here, or clear it."));
        }
    }

    private void options(Block node, Set<String> allowed, List<Diagnostic> out) {
        Map<String, Integer> counts = new HashMap<>();
        for (Block option : enabled(node, "OPTIONS")) {
            if (!allowed.contains(option.type())) continue;
            if (counts.merge(option.type(), 1, Integer::sum) > 1)
                out.add(error("OPTION_DUPLICATE", "Only one " + label(option.type()) + " may be attached.", option.id(), "", "Delete the extra option."));
            if (option.type().equals("option_retry")) {
                positive(option, "MAX_ATTEMPTS", "RETRY_ATTEMPTS_INVALID", "Retry attempts must be a whole number of at least 1.", out);
                duration(option, "BACKOFF", true, out);
            } else {
                duration(option, "DURATION", false, out);
                if (field(option, "TARGET").isBlank() && field(option, "EMIT").isBlank())
                    out.add(error("TIMEOUT_ACTION_REQUIRED", "A timeout needs a node to go to, an event to emit, or both.", option.id(), "TARGET", "Enter a target node or an event."));
                event(option, "EMIT", false, out);
            }
        }
    }

    private void condition(Block owner, String input, List<Diagnostic> out) {
        List<Block> conditions = enabled(owner, input);
        if (conditions.isEmpty()) { out.add(error("CONDITION_REQUIRED", "Attach a comparison or predicate condition.", owner.id(), "", "Drag a condition block into the slot.")); return; }
        Block condition = conditions.get(0);
        if (condition.type().equals("condition_compare")) validateComparison(condition, out);
        else if (condition.type().equals("condition_predicate")) {
            required(field(condition, "PREDICATE"), "PREDICATE_REQUIRED", "The registered predicate name is required.", condition.id(), "PREDICATE", out);
            String arguments = field(condition, "ARGUMENTS");
            if (!arguments.isBlank()) {
                try {
                    if (!LITERALS.readTree(arguments).isObject()) throw new IllegalArgumentException();
                } catch (RuntimeException invalid) {
                    out.add(error("ARGUMENTS_INVALID", "Predicate arguments must be a JSON object of literal values.", condition.id(), "ARGUMENTS", "Enter for example {\"tier\": \"gold\"}, or leave it blank."));
                }
            }
        }
    }

    private void validateComparison(Block node, List<Diagnostic> out) {
        required(field(node, "VARIABLE"), "VARIABLE_REQUIRED", "Branch variable is required.", node.id(), "VARIABLE", out);
        if (!OPERATORS.contains(field(node, "OPERATOR"))) out.add(error("OPERATOR_UNSUPPORTED", "Choose a supported comparison operator.", node.id(), "OPERATOR", "Choose eq, ne, gt, gte, lt, lte or contains."));
        validateLiteral(node, out);
    }

    private static void duplicateTarget(Block gateway, Block route, String fieldName, List<Diagnostic> out) {
        out.add(error("TARGETS_IDENTICAL", "Two routes of gateway '" + field(gateway, "NAME") + "' go to '" + field(route, fieldName) + "'; the pinned core needs a different target per route.",
                route.id(), fieldName, "Route each condition to a different node, or combine the conditions."));
    }

    private static void identical(Block node, String first, String second, List<Diagnostic> out) {
        String a = field(node, first), b = field(node, second);
        if (!a.isBlank() && a.equals(b)) out.add(error("TARGETS_IDENTICAL", "Both routes of '" + field(node, "NAME") + "' go to '" + a + "'; the pinned core needs different targets.",
                node.id(), second, "Route the second outcome to a different node, for example a separate end."));
    }

    private void validateLiteral(Block node, List<Diagnostic> out) {
        String type = field(node, "VALUE_TYPE"), value = field(node, "VALUE");
        if (!Set.of("STRING", "NUMBER", "BOOLEAN", "NULL").contains(type)) {
            out.add(error("LITERAL_TYPE_UNSUPPORTED", "Choose a supported literal type.", node.id(), "VALUE_TYPE", "Choose string, number, boolean or null.")); return;
        }
        if (type.equals("NULL")) return;
        required(value, "LITERAL_REQUIRED", "Comparison value is required.", node.id(), "VALUE", out);
        if (type.equals("NUMBER") && !value.isBlank()) try { new BigDecimal(value); } catch (NumberFormatException invalid) { out.add(error("LITERAL_NUMBER_INVALID", "Number is not a finite decimal.", node.id(), "VALUE", "Enter a decimal number.")); }
        if (type.equals("BOOLEAN") && !(value.equals("true") || value.equals("false"))) out.add(error("LITERAL_BOOLEAN_INVALID", "Boolean must be true or false.", node.id(), "VALUE", "Enter true or false."));
    }

    private static void event(Block block, String name, boolean required, List<Diagnostic> out) {
        String value = field(block, name);
        if (value.isBlank()) { if (required) required(value, "EVENT_REQUIRED", "An event name is required.", block.id(), name, out); return; }
        String action = value.substring(value.indexOf('.') + 1);
        if (!EVENT.matcher(value).matches() || !(action.endsWith("ed") || action.equals("taken")))
            out.add(error("EVENT_NAME_INVALID", "Event names use lowercase subject.action with a past-tense action, such as order.created: " + value, block.id(), name, "Enter a name like payment.charged."));
    }

    private static void duration(Block block, String name, boolean zeroAllowed, List<Diagnostic> out) {
        String value = field(block, name);
        if (value.isBlank()) { out.add(error("DURATION_REQUIRED", "A duration is required.", block.id(), name, "Enter an ISO-8601 duration such as PT30S, PT5M or P2D.")); return; }
        try {
            Duration parsed = Duration.parse(value);
            if (parsed.isNegative() || (!zeroAllowed && parsed.isZero())) throw new DateTimeParseException("not positive", value, 0);
        } catch (DateTimeParseException invalid) {
            out.add(error("DURATION_INVALID", "Not a " + (zeroAllowed ? "non-negative" : "positive") + " ISO-8601 duration: " + value, block.id(), name, "Enter a duration such as PT30S, PT5M or P2D."));
        }
    }

    private static void positive(Block block, String name, String code, String message, List<Diagnostic> out) {
        String value = field(block, name);
        try { if (Integer.parseInt(value) >= 1) return; } catch (NumberFormatException invalid) { /* reported below */ }
        out.add(error(code, message, block.id(), name, "Enter 1 or more."));
    }

    private static boolean placedCorrectly(Block block) {
        if (NODE_TYPES.contains(block.type())) return block.placement().equals("workflow_start.NODES");
        Set<String> allowed = PART_PLACEMENT.get(block.type());
        return allowed != null && allowed.contains(block.placement());
    }

    private static String placementHint(String type) {
        if (NODE_TYPES.contains(type)) return "Attach workflow nodes directly inside the Start block.";
        return switch (type) {
            case "option_retry" -> "Attach Retry inside a Step.";
            case "option_timeout" -> "Attach Timeout inside a Step or Wait for event.";
            case "gateway_when" -> "Attach When routes inside a Gateway.";
            case "condition_compare", "condition_predicate" -> "Plug conditions into a When route or a Loop.";
            case "fork_branch", "fork_join" -> "Attach Branch and Join blocks inside a Fork.";
            default -> "Attach inputs inside a Sub-workflow.";
        };
    }

    static String label(String type) {
        return switch (type) {
            case "workflow_start" -> "Start"; case "workflow_step" -> "Step"; case "workflow_branch" -> "Exclusive branch";
            case "workflow_wait" -> "Wait for event"; case "workflow_gateway" -> "Gateway"; case "workflow_loop" -> "Loop";
            case "workflow_fork" -> "Fork"; case "workflow_subworkflow" -> "Sub-workflow"; case "workflow_end" -> "End";
            case "option_retry" -> "Retry"; case "option_timeout" -> "Timeout"; case "gateway_when" -> "When";
            case "condition_compare" -> "Comparison"; case "condition_predicate" -> "Predicate"; case "fork_branch" -> "Branch";
            case "fork_join" -> "Join"; case "subworkflow_input" -> "Input";
            default -> type;
        };
    }

    Emission emit(String engineId, String version, Parsed parsed) {
        Block start = parsed.top().stream().filter(b -> b.type().equals("workflow_start")).findFirst().orElseThrow();
        Writer w = new Writer();
        w.line("workflow(" + quote(engineId) + ") {");
        w.line("  version " + quote(version));
        if (!field(start, "CORRELATE_BY").isBlank()) w.line("  correlateBy " + quote(field(start, "CORRELATE_BY")));
        int first = w.next();
        w.line("  start at: " + quote(field(start, "START")) + (field(start, "START_EVENT").isBlank() ? "" : ", when: " + quote(field(start, "START_EVENT"))));
        w.map(start.id(), first);
        for (Block node : enabled(start, "NODES")) {
            if (!NODE_TYPES.contains(node.type())) continue;
            first = w.next();
            String name = quote(field(node, "NAME"));
            switch (node.type()) {
                case "workflow_step" -> {
                    w.line("  step(" + name + ") {");
                    if (!field(node, "ON_EVENT").isBlank()) w.line("    on " + quote(field(node, "ON_EVENT")));
                    if (!field(node, "ACTION").isBlank()) w.line("    action " + quote(field(node, "ACTION")));
                    if (callsListener(node)) {
                        String argument = switch (field(node, "ARGUMENT")) {
                            case "EVENT" -> "event"; case "CONTEXT" -> "context";
                            case "VALUE" -> jsonOrQuoted(field(node, "ARGUMENT_VALUE")); default -> "";
                        };
                        w.line("    run { event, context ->");
                        w.line("      context.listener(" + quote(field(node, "LISTENER")) + ")." + field(node, "METHOD") + "(" + argument + ")");
                        w.line("    }");
                    }
                    emitOptions(node, w);
                    if (field(node, "SUCCESS_EVENT").isBlank()) w.line("    onSuccess goTo: " + quote(field(node, "SUCCESS")));
                    else w.line("    then waitFor " + quote(field(node, "SUCCESS_EVENT")) + ", goTo: " + quote(field(node, "SUCCESS")));
                    if (!field(node, "FAILURE").isBlank()) w.line("    onFailure goTo: " + quote(field(node, "FAILURE")));
                    w.line("  }");
                }
                case "workflow_branch" -> {
                    w.line("  gateway(" + name + ", type: 'exclusive') {");
                    w.line("    when " + comparison(node) + ", goTo: " + quote(field(node, "TRUE_TARGET")));
                    w.line("    otherwise goTo: " + quote(field(node, "FALSE_TARGET")));
                    w.line("  }");
                }
                case "workflow_wait" -> {
                    w.line("  waitFor(" + name + ") {");
                    w.line("    event " + quote(field(node, "EVENT")));
                    if (!field(node, "CORRELATE_BY").isBlank()) w.line("    correlateBy " + quote(field(node, "CORRELATE_BY")));
                    emitOptions(node, w);
                    w.line("    then goTo: " + quote(field(node, "NEXT")));
                    w.line("  }");
                }
                case "workflow_gateway" -> {
                    w.line("  gateway(" + name + ", type: 'exclusive') {");
                    for (Block route : enabled(node, "CONDITIONS"))
                        if (route.type().equals("gateway_when")) w.line("    when " + condition(first(route, "CONDITION")) + ", goTo: " + quote(field(route, "TARGET")));
                    if (!field(node, "OTHERWISE").isBlank()) w.line("    otherwise goTo: " + quote(field(node, "OTHERWISE")));
                    w.line("  }");
                }
                case "workflow_loop" -> {
                    w.line("  loop(" + name + ") {");
                    w.line("    whileCondition " + condition(first(node, "WHILE")));
                    w.line("    maxIterations " + integer(field(node, "MAX")));
                    w.line("    doStep " + quote(field(node, "DO_STEP")));
                    w.line("    then goTo: " + quote(field(node, "NEXT")));
                    w.line("  }");
                }
                case "workflow_fork" -> {
                    w.line("  fork(" + name + ") {");
                    List<Block> branches = enabled(node, "BRANCHES").stream().filter(b -> b.type().equals("fork_branch")).toList();
                    for (Block branch : branches) w.line("    branch " + quote(field(branch, "BRANCH")) + ", goTo: " + quote(field(branch, "TARGET")));
                    Block join = first(node, "JOIN");
                    if (join == null) { w.line("  }"); break; }
                    StringBuilder line = new StringBuilder("    join ").append(quote(field(join, "NAME"))).append(", whenComplete: [");
                    List<String> waited = whenComplete(join, branches);
                    for (int i = 0; i < waited.size(); i++) line.append(i == 0 ? "" : ", ").append(quote(waited.get(i)));
                    line.append("], goTo: ").append(quote(field(join, "NEXT")));
                    if (!field(join, "EMIT").isBlank()) line.append(", emit: ").append(quote(field(join, "EMIT")));
                    w.line(line.toString());
                    w.line("  }");
                }
                case "workflow_subworkflow" -> {
                    w.line("  subWorkflow(" + name + ") {");
                    w.line("    workflow " + quote(field(node, "WORKFLOW")) + ", version: " + quote(field(node, "VERSION")));
                    for (Block input : enabled(node, "INPUTS"))
                        if (input.type().equals("subworkflow_input")) w.line("    input variable: " + quote(field(input, "VARIABLE")) + ", as: " + quote(field(input, "AS")));
                    w.line("    onSuccess emit: " + quote(field(node, "SUCCESS_EVENT")) + ", goTo: " + quote(field(node, "SUCCESS")));
                    w.line("    onFailure emit: " + quote(field(node, "FAILURE_EVENT")) + ", goTo: " + quote(field(node, "FAILURE")));
                    w.line("  }");
                }
                default -> w.line("  end(" + name + ")");
            }
            w.map(node.id(), first);
        }
        w.line("}");
        return new Emission(w.source.toString(), List.copyOf(w.map));
    }

    private static void emitOptions(Block node, Writer w) {
        for (Block option : enabled(node, "OPTIONS")) {
            if (option.type().equals("option_retry"))
                w.line("    retry maxAttempts: " + integer(field(option, "MAX_ATTEMPTS")) + ", backoff: " + quote(field(option, "BACKOFF")));
            else if (option.type().equals("option_timeout")) {
                StringBuilder line = new StringBuilder("    timeout ").append(quote(field(option, "DURATION")));
                if (!field(option, "TARGET").isBlank()) line.append(", goTo: ").append(quote(field(option, "TARGET")));
                if (!field(option, "EMIT").isBlank()) line.append(", emit: ").append(quote(field(option, "EMIT")));
                w.line(line.toString());
            }
        }
    }

    /*
     * The emitter also serves the Groovy tab for incomplete blocks (GEN-04), so it never fails on a missing or invalid
     * field: it writes the value as text, the problems list explains it, and Generate still emits only valid blocks.
     */
    private static String condition(Block condition) {
        if (condition == null) return "variable: '', eq: null";
        if (condition.type().equals("condition_predicate")) {
            String arguments = field(condition, "ARGUMENTS");
            JsonNode parsed;
            try { parsed = arguments.isBlank() ? null : LITERALS.readTree(arguments); }
            catch (RuntimeException invalid) { return "predicate: " + quote(field(condition, "PREDICATE")) + ", arguments: " + quote(arguments); }
            return "predicate: " + quote(field(condition, "PREDICATE")) + (parsed == null || parsed.isEmpty() ? "" : ", arguments: " + groovyLiteral(parsed));
        }
        return comparison(condition);
    }

    private static Block first(Block block, String input) {
        List<Block> blocks = enabled(block, input);
        return blocks.isEmpty() ? null : blocks.get(0);
    }

    private static String integer(String value) {
        try { return Integer.toString(Integer.parseInt(value)); } catch (NumberFormatException invalid) { return quote(value); }
    }

    private static String jsonOrQuoted(String value) {
        try { return groovyLiteral(LITERALS.readTree(value)); } catch (RuntimeException invalid) { return quote(value); }
    }

    private static String comparison(Block block) {
        return "variable: " + quote(field(block, "VARIABLE")) + ", " + (OPERATORS.contains(field(block, "OPERATOR")) ? field(block, "OPERATOR") : "eq") + ": " + literal(block);
    }

    /** Groovy literal for a JSON value; decimals keep their scale and map keys are quoted and sorted. */
    static String groovyLiteral(JsonNode value) {
        if (value.isObject()) {
            if (value.isEmpty()) return "[:]";
            // Keys are sorted: the core keeps arguments as an unordered map, so sorted keys keep Groovy ⇄ blocks stable.
            StringJoiner entries = new StringJoiner(", ", "[", "]");
            TreeMap<String, JsonNode> sorted = new TreeMap<>();
            for (var entry : value.properties()) sorted.put(entry.getKey(), entry.getValue());
            sorted.forEach((key, item) -> entries.add(quote(key) + ": " + groovyLiteral(item)));
            return entries.toString();
        }
        if (value.isArray()) {
            StringJoiner items = new StringJoiner(", ", "[", "]");
            for (JsonNode item : value) items.add(groovyLiteral(item));
            return items.toString();
        }
        if (value.isNumber()) return value.isIntegralNumber() ? value.bigIntegerValue().toString() : value.decimalValue().toPlainString();
        if (value.isBoolean()) return Boolean.toString(value.booleanValue());
        if (value.isNull()) return "null";
        return quote(value.asText());
    }

    /** Join's required branches: the listed IDs, or every enabled branch when the field is blank. */
    static List<String> whenComplete(Block join, List<Block> branches) {
        String listed = field(join, "WHEN_COMPLETE");
        if (listed.isBlank()) return branches.stream().map(b -> field(b, "BRANCH")).toList();
        return Arrays.stream(listed.split(",")).map(String::strip).filter(s -> !s.isEmpty()).toList();
    }

    /** Enabled step actions attached beneath the Start block, in workflow order and without duplicates. */
    static List<String> stepActions(String blockly) {
        Parsed parsed = new WorkflowGenerationService().parse(blockly, new ArrayList<>());
        return parsed.top().stream().filter(b -> b.type().equals("workflow_start")).findFirst()
                .map(start -> enabled(start, "NODES").stream().filter(b -> b.type().equals("workflow_step") && !callsListener(b))
                        .map(b -> field(b, "ACTION")).filter(a -> !a.isBlank()).distinct().toList())
                .orElse(List.of());
    }

    /** What the user's runtime must supply beyond step handlers, for the integration plan (CORE-03). */
    static RuntimeNeeds runtimeNeeds(String blockly) {
        Parsed parsed = new WorkflowGenerationService().parse(blockly, new ArrayList<>());
        TreeSet<String> listeners = new TreeSet<>(), predicates = new TreeSet<>(), events = new TreeSet<>(), emitted = new TreeSet<>(), forks = new TreeSet<>(), subWorkflows = new TreeSet<>();
        parsed.top().stream().filter(b -> b.type().equals("workflow_start")).findFirst().ifPresent(start -> {
            if (!field(start, "START_EVENT").isBlank()) events.add(field(start, "START_EVENT"));
            Set<Block> attached = Collections.newSetFromMap(new IdentityHashMap<>());
            collect(start.children(), attached);
            for (Block block : attached) {
                if (block.disabled()) continue;
                switch (block.type()) {
                    case "condition_predicate" -> predicates.add(field(block, "PREDICATE"));
                    case "workflow_step" -> { if (callsListener(block)) listeners.add(field(block, "LISTENER")); }
                    case "workflow_wait" -> events.add(field(block, "EVENT"));
                    case "workflow_fork" -> forks.add(field(block, "NAME") + " (branches: " + String.join(", ", enabled(block, "BRANCHES").stream().map(b -> field(b, "BRANCH")).toList()) + ")");
                    case "workflow_subworkflow" -> subWorkflows.add(field(block, "WORKFLOW") + " version " + field(block, "VERSION"));
                    default -> { }
                }
                for (String name : List.of("SUCCESS_EVENT", "FAILURE_EVENT", "EMIT"))
                    if (!field(block, name).isBlank() && !block.type().equals("workflow_start")) emitted.add(field(block, name));
            }
        });
        predicates.remove(""); events.remove("");
        return new RuntimeNeeds(List.copyOf(listeners), List.copyOf(predicates), List.copyOf(events), List.copyOf(emitted), List.copyOf(forks), List.copyOf(subWorkflows));
    }

    private static final Set<String> FORBIDDEN_LISTENER_METHODS = Set.of("getClass", "wait", "notify", "notifyAll", "hashCode", "equals", "toString", "clone", "finalize");
    static boolean callsListener(Block step) { return !field(step, "LISTENER").isBlank(); }

    static boolean isJavaIdentifier(String value) {
        return value != null && value.matches("[A-Za-z_$][A-Za-z0-9_$]*") && !JAVA_KEYWORDS.contains(value);
    }
    static boolean isJavaPackage(String value) {
        return value != null && !value.isBlank() && Arrays.stream(value.split("\\.", -1)).allMatch(WorkflowGenerationService::isJavaIdentifier);
    }
    private static String literal(Block block) {
        String type = field(block, "VALUE_TYPE"), value = field(block, "VALUE");
        return switch (type) {
            case "NUMBER" -> { try { yield new BigDecimal(value).toPlainString(); } catch (NumberFormatException invalid) { yield quote(value); } }
            case "BOOLEAN" -> value.equals("true") || value.equals("false") ? value : quote(value);
            case "NULL" -> "null";
            default -> quote(value);
        };
    }
    static String quote(String value) {
        StringBuilder out = new StringBuilder("'");
        for (char c : value.toCharArray()) switch (c) {
            case '\\' -> out.append("\\\\"); case '\'' -> out.append("\\'"); case '\n' -> out.append("\\n");
            case '\r' -> out.append("\\r"); case '\t' -> out.append("\\t"); default -> { if (c < 0x20) out.append(String.format("\\u%04x", (int)c)); else out.append(c); }
        }
        return out.append('\'').toString();
    }
    static List<Block> enabled(Block block, String input) { return block.inputs().getOrDefault(input, List.of()).stream().filter(b -> !b.disabled()).toList(); }
    static String field(Block block, String name) { return block.fields().getOrDefault(name, "").strip(); }
    private static String text(JsonNode node, String name) { return node.path(name).asText(""); }
    private static void collect(List<Block> values, Set<Block> into) { for (Block value : values) { into.add(value); collect(value.children(), into); } }
    private static void required(String value, String code, String message, String field, List<Diagnostic> out) { required(value, code, message, "", field, out); }
    private static void required(String value, String code, String message, String block, String field, List<Diagnostic> out) { if (value == null || value.isBlank()) out.add(error(code, message, block, field, "Enter a value.")); }
    private static void reference(String value, Set<String> known, Block block, String field, List<Diagnostic> out) { if (!value.isBlank() && !known.contains(value)) out.add(error("REFERENCE_UNKNOWN", "Target does not name an enabled node: " + value, block.id(), field, "Choose an enabled node name.")); }
    private static boolean hasErrors(List<Diagnostic> values) { return values.stream().anyMatch(d -> d.severity().equals("error")); }
    private static Diagnostic error(String code, String message, String block, String field, String correction) { return new Diagnostic(code, "error", message, correction, block, field); }
    private static Diagnostic warning(String code, String message, String block, String field, String correction) { return new Diagnostic(code, "warning", message, correction, block, field); }
    private static String safe(Throwable failure) { String value = failure.getMessage(); if (value == null || value.isBlank()) return failure.getClass().getSimpleName(); int newline = value.indexOf('\n'); return newline < 0 ? value : value.substring(0, newline); }

    /** Line-numbered output with a block source map. */
    private static final class Writer {
        final StringBuilder source = new StringBuilder(); final List<SourceRange> map = new ArrayList<>(); int line = 1;
        void line(String text) { source.append(text).append('\n'); line++; }
        int next() { return line; }
        void map(String blockId, int first) { map.add(new SourceRange(blockId, first, line - 1)); }
    }

    record Block(String id, String type, Map<String, String> fields, boolean disabled, String placement, Map<String, List<Block>> inputs) {
        List<Block> children() { return inputs.values().stream().flatMap(List::stream).toList(); }
    }
    record Parsed(List<Block> top, List<Block> all, int maxDepth) {}
    record Emission(String source, List<SourceRange> sourceMap) {}
    private record Checked(Parsed parsed, List<Diagnostic> diagnostics, String groovy, List<SourceRange> sourceMap) {}
    public record Diagnostic(String code, String severity, String message, String correction, String blockId, String field) {}
    public record SourceRange(String blockId, int startLine, int endLine) {}
    public record Compatibility(String coreVersion, String format, String javaTarget) {}
    public record SharedRuleResult(String rule, String location, int value, int result) {}
    public record GenerationResult(String documentId, long revision, String documentHash, String rulesetVersion,
            List<Diagnostic> diagnostics, List<SharedRuleResult> sharedRules, String groovy, List<SourceRange> sourceMap, Compatibility compatibility,
            boolean replacement, String replacementHash, String state) {}
    /** GEN-04 Groovy tab view of unsaved blocks. */
    public record GroovyView(String state, String groovy, List<Diagnostic> diagnostics) {}
    record RuntimeNeeds(List<String> listeners, List<String> predicates, List<String> deliveredEvents, List<String> emittedEvents, List<String> forks, List<String> subWorkflows) {}
}
