package org.jworkflow.internal.model;
import org.jworkflow.model.*;


import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Checks workflow structure, transitions, fork/join and referenced definitions before activation. Validation does
 * not execute step handlers or DSL closures.
 */
public final class DefinitionValidator {
    /** Creates a stateless validator for workflow graph constraints. */
    public DefinitionValidator() {
        // Default construction requires no additional setup.
    }

    /**
     * Collects structural definition errors without executing handlers; the registry overload also resolves
     * referenced definitions.
     * @param definition immutable workflow definition
     * @return the resulting definition validation result
     */
    public DefinitionValidationResult validate(WorkflowDefinition definition) {
        ArrayList<DefinitionValidationError> errors = new ArrayList<>();
        if (definition == null) {
            errors.add(error("definition.required", "Workflow definition is required", null));
            return new DefinitionValidationResult(errors);
        }

        Map<String, WorkflowNode> nodes = definition.nodes();
        if (nodes.isEmpty()) {
            errors.add(error("nodes.required", "Workflow definition must contain at least one node", definition.name()));
            return new DefinitionValidationResult(errors);
        }
        if (!nodes.containsKey(definition.startNode())) {
            errors.add(error("start.unknown", "Start node does not exist: " + definition.startNode(), definition.startNode()));
        }

        boolean hasTerminal = false;
        for (WorkflowNode node : nodes.values()) {
            if (node.type() == WorkflowNodeType.END) {
                hasTerminal = true;
            }
            validateNode(node, nodes, errors);
        }
        validateAutomaticCycles(nodes, errors);
        if (!hasTerminal) {
            errors.add(error("terminal.required", "Workflow definition must contain at least one terminal node", definition.name()));
        } else {
            Set<String> reachable = reachableNodes(definition.startNode(), nodes);
            if (nodes.values().stream().noneMatch(node -> reachable.contains(node.name())
                    && node.type() == WorkflowNodeType.END)) {
                errors.add(error("terminal.unreachable", "No terminal node is reachable from the start node", definition.name()));
            }
        }

        return new DefinitionValidationResult(errors);
    }

    /**
     * Collects structural definition errors without executing handlers; the registry overload also resolves
     * referenced definitions.
     * @param definition immutable workflow definition
     * @param registry registry retaining activated workflow definitions
     * @return the resulting definition validation result
     */
    public DefinitionValidationResult validate(WorkflowDefinition definition, WorkflowDefinitionRegistry registry) {
        DefinitionValidationResult base = validate(definition);
        ArrayList<DefinitionValidationError> errors = new ArrayList<>(base.errors());
        if (definition != null && registry != null) {
            for (WorkflowNode node : definition.nodes().values()) {
                if (node.subWorkflow() != null
                        && registry.find(
                        node.subWorkflow().workflowName(),
                        node.subWorkflow().workflowVersion()).isEmpty()) {
                    errors.add(error(
                            "subworkflow.unknown",
                            "Sub-workflow target does not exist: "
                                    + node.subWorkflow().workflowName()
                                    + ":"
                                    + node.subWorkflow().workflowVersion(),
                            node.name()));
                }
            }
        }
        return new DefinitionValidationResult(errors);
    }

    private static void validateNode(
            WorkflowNode node,
            Map<String, WorkflowNode> nodes,
            ArrayList<DefinitionValidationError> errors
    ) {
        Set<String> targets = new HashSet<>();
        for (WorkflowTransition transition : node.transitions()) {
            if (!nodes.containsKey(transition.targetNode())) {
                errors.add(error(
                        "transition.target.unknown",
                        "Transition target does not exist: " + transition.targetNode(),
                        node.name()));
            }
            if (!targets.add(transition.targetNode())) {
                errors.add(error(
                        "transition.target.duplicate",
                        "Duplicate transition target from node: " + transition.targetNode(),
                        node.name()));
            }
        }
        validateStructuredNode(node, nodes, errors);
        if (node.type() == WorkflowNodeType.GATEWAY && node.transitions().isEmpty()) {
            errors.add(error("gateway.transitions.required", "Gateway must declare at least one route", node.name()));
        }
        // Only exclusive (first matching route) gateways are implemented; accepting other types would silently
        // run them as exclusive.
        if (node.type() == WorkflowNodeType.GATEWAY && node.gatewayType() != null
                && node.gatewayType() != GatewayType.EXCLUSIVE) {
            errors.add(error("gateway.type.unsupported",
                    "Only EXCLUSIVE gateways are supported, not " + node.gatewayType(), node.name()));
        }
        node.transitions().stream()
                .map(WorkflowTransition::condition)
                .forEach(condition -> validateCondition(condition, node.name(), errors));
        if (node.loop() != null) {
            validateCondition(node.loop().whileCondition(), node.name(), errors);
        }
        if (node.timeout() != null && (node.timeout().targetNode() == null || node.timeout().targetNode().isBlank())
                && node.timeout().emittedEvent() == null) {
            errors.add(error("timeout.action.required",
                    "Timeout must declare a target node, an emitted event, or both", node.name()));
        }
    }

    /** A variable comparison must use an operator the evaluator implements, or it would fail only at run time. */
    private static void validateCondition(
            BranchCondition condition,
            String location,
            ArrayList<DefinitionValidationError> errors
    ) {
        if (condition != null && condition.variable() != null
                && !BranchConditionEvaluator.supportsOperator(condition.operator())) {
            errors.add(error("condition.operator.unsupported",
                    "Unsupported condition operator: " + condition.operator(), location));
        }
    }

    private static void validateStructuredNode(
            WorkflowNode node,
            Map<String, WorkflowNode> nodes,
            ArrayList<DefinitionValidationError> errors
    ) {
        if (node.subWorkflow() != null) {
            validateOptionalTarget("subworkflow.success.target", node.subWorkflow().successTargetNode(), nodes, node.name(), errors);
            validateOptionalTarget("subworkflow.failure.target", node.subWorkflow().failureTargetNode(), nodes, node.name(), errors);
        }
        if (node.loop() != null) {
            validateOptionalTarget("loop.step.target", node.loop().stepNode(), nodes, node.name(), errors);
            validateOptionalTarget("loop.next.target", node.loop().nextNode(), nodes, node.name(), errors);
        }
        validateFork(node, nodes, errors);
        validateJoin(node, nodes, errors);
        if (node.waitDefinition() != null) {
            validateOptionalTarget("wait.next.target", node.waitDefinition().targetNode(), nodes, node.name(), errors);
        }
        if (node.timeout() != null) {
            validateOptionalTarget("timeout.target", node.timeout().targetNode(), nodes, node.name(), errors);
        }
    }

    private static void validateFork(
            WorkflowNode node,
            Map<String, WorkflowNode> nodes,
            ArrayList<DefinitionValidationError> errors
    ) {
        if (node.fork() != null) {
            validateOptionalTarget("fork.join.target", node.fork().joinNode(), nodes, node.name(), errors);
            for (String branchTarget : node.fork().branches().values()) {
                validateOptionalTarget("fork.branch.target", branchTarget, nodes, node.name(), errors);
            }
            WorkflowNode joinNode = nodes.get(node.fork().joinNode());
            if (joinNode != null && joinNode.join() != null) {
                for (String requiredBranch : joinNode.join().requiredBranches()) {
                    if (!node.fork().branches().containsKey(requiredBranch)) {
                        errors.add(error(
                                "join.branch.unknown",
                                "Join requires a branch not declared by fork " + node.name() + ": " + requiredBranch,
                                joinNode.name()));
                    }
                }
            }
        }
    }

    private static void validateJoin(
            WorkflowNode node,
            Map<String, WorkflowNode> nodes,
            ArrayList<DefinitionValidationError> errors
    ) {
        if (node.join() != null) {
            validateOptionalTarget("join.next.target", node.join().nextNode(), nodes, node.name(), errors);
            if (node.join().requiredBranches().isEmpty()) {
                errors.add(error("join.branches.required", "Join must require at least one branch", node.name()));
            }
        }
    }

    private static Set<String> reachableNodes(String start, Map<String, WorkflowNode> nodes) {
        Set<String> reachable = new HashSet<>();
        ArrayList<String> pending = new ArrayList<>();
        pending.add(start);
        while (!pending.isEmpty()) {
            String name = pending.remove(pending.size() - 1);
            WorkflowNode node = nodes.get(name);
            if (reachable.add(name) && node != null) {
                addReachableTargets(node, pending);
            }
        }
        return reachable;
    }

    private static void addReachableTargets(WorkflowNode node, ArrayList<String> pending) {
        node.transitions().forEach(transition -> pending.add(transition.targetNode()));
        if (node.waitDefinition() != null) pending.add(node.waitDefinition().targetNode());
        if (node.timeout() != null && node.timeout().targetNode() != null) pending.add(node.timeout().targetNode());
        if (node.loop() != null) {
            pending.add(node.loop().stepNode());
            pending.add(node.loop().nextNode());
        }
        if (node.fork() != null) {
            pending.addAll(node.fork().branches().values());
            pending.add(node.fork().joinNode());
        }
        if (node.join() != null) pending.add(node.join().nextNode());
        if (node.subWorkflow() != null) {
            pending.add(node.subWorkflow().successTargetNode());
            pending.add(node.subWorkflow().failureTargetNode());
        }
    }

    /**
     * Gateways, forks, sub-workflow calls and loop exits advance without waiting for input. A cycle made only of such
     * edges would spin forever while holding the instance lock. A loop's body edge is excluded because its iteration
     * guard bounds it; its exit edge is included because the guard resets when the loop exits.
     */
    private static void validateAutomaticCycles(Map<String, WorkflowNode> nodes, ArrayList<DefinitionValidationError> errors) {
        Map<String, Integer> state = new HashMap<>();
        for (String name : nodes.keySet()) {
            String cycleNode = findAutomaticCycle(name, nodes, state);
            if (cycleNode != null) {
                errors.add(error("routing.cycle",
                        "Automatic routing forms a cycle with no step, wait or bounded loop body: " + cycleNode, cycleNode));
                return;
            }
        }
    }

    private static String findAutomaticCycle(String start, Map<String, WorkflowNode> nodes, Map<String, Integer> state) {
        // Iterative depth-first search: 1 = on the current path, 2 = finished.
        ArrayDeque<Iterator<String>> stack = new ArrayDeque<>();
        ArrayDeque<String> path = new ArrayDeque<>();
        if (!isAutomatic(nodes.get(start)) || state.containsKey(start)) return null;
        state.put(start, 1);
        path.push(start);
        stack.push(automaticTargets(nodes.get(start)).iterator());
        while (!stack.isEmpty()) {
            Iterator<String> next = stack.peek();
            if (!next.hasNext()) {
                stack.pop();
                state.put(path.pop(), 2);
                continue;
            }
            String target = next.next();
            WorkflowNode node = target == null ? null : nodes.get(target);
            if (!isAutomatic(node)) continue;
            Integer seen = state.get(target);
            if (seen != null && seen == 1) return target;
            if (seen == null) {
                state.put(target, 1);
                path.push(target);
                stack.push(automaticTargets(node).iterator());
            }
        }
        return null;
    }

    private static boolean isAutomatic(WorkflowNode node) {
        return node != null && (node.type() == WorkflowNodeType.GATEWAY || node.type() == WorkflowNodeType.FORK
                || node.type() == WorkflowNodeType.SUB_WORKFLOW || node.type() == WorkflowNodeType.LOOP);
    }

    private static List<String> automaticTargets(WorkflowNode node) {
        ArrayList<String> targets = new ArrayList<>();
        if (node.type() == WorkflowNodeType.GATEWAY) node.transitions().forEach(transition -> targets.add(transition.targetNode()));
        if (node.fork() != null) targets.add(node.fork().joinNode());
        if (node.loop() != null) targets.add(node.loop().nextNode());
        if (node.subWorkflow() != null) {
            targets.add(node.subWorkflow().successTargetNode());
            targets.add(node.subWorkflow().failureTargetNode());
        }
        return targets;
    }

    private static void validateOptionalTarget(
            String code,
            String target,
            Map<String, WorkflowNode> nodes,
            String location,
            ArrayList<DefinitionValidationError> errors
    ) {
        if (target != null && !target.isBlank() && !nodes.containsKey(target)) {
            errors.add(error(code, "Target does not exist: " + target, location));
        }
    }

    private static DefinitionValidationError error(String code, String message, String location) {
        return new DefinitionValidationError(code, message, location);
    }
}
