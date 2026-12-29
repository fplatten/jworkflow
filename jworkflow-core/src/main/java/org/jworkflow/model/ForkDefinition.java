package org.jworkflow.model;


import java.util.Map;

/**
 * Named outgoing branches and the join node that coordinates their completion.
 * @param branches named parallel or conditional branches
 * @param joinNode node coordinating branch completion
 */
public record ForkDefinition(
        Map<String, String> branches,
        String joinNode
) {
    /**
     * Creates this value from the supplied components.
     * @param branches named parallel or conditional branches
     * @param joinNode node coordinating branch completion
     * @throws IllegalArgumentException if the supplied values violate the operation's constraints
     */
    public ForkDefinition {
        // Declared order is kept, so branch.started events follow the definition.
        branches = CanonicalText.orderedCopy(branches);
        if (branches.isEmpty()) {
            throw new IllegalArgumentException("fork requires at least one branch");
        }
        if (joinNode == null || joinNode.isBlank()) {
            throw new IllegalArgumentException("joinNode is required");
        }
    }

    /**
     * Renders the fork with branches in sorted order, so the definition checksum is the same in every JVM.
     * @return the canonical text of this fork
     */
    @Override
    public String toString() {
        return "ForkDefinition[branches=" + CanonicalText.of(branches) + ", joinNode=" + joinNode + "]";
    }
}
