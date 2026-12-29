package org.jworkflow.example.capabilities;

import org.jworkflow.engine.StepResult;
import org.jworkflow.engine.WorkflowEngine;
import org.jworkflow.model.WorkflowSnapshot;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Logger;

/**
 * An exclusive gateway with variable comparisons ({@code eq}, {@code contains}, {@code gt}, {@code ne}), a Java
 * predicate registered
 * with {@code branchPredicate(...)} and given arguments from the DSL, and an {@code otherwise} fallback. Routes are
 * tried in order and the first match wins. Workflow: {@code workflows/claim-routing.groovy}.
 */
public final class GatewayBranchingExample {
    private static final Logger LOGGER = Logger.getLogger(GatewayBranchingExample.class.getName());

    private GatewayBranchingExample() {
    }

    /**
     * Runs the example and logs where each claim went.
     * @param args ignored
     */
    public static void main(String[] args) {
        run().forEach((claim, route) -> LOGGER.info(() -> claim + " -> " + route));
    }

    /**
     * Routes six claims, each matching a different gateway route.
     * @return the end state of each claim, by claim id
     */
    static Map<String, String> run() {
        try (WorkflowEngine engine = WorkflowEngine.builder()
                .definitions(ExampleSupport.workflows("claim-routing"))
                // The assess step derives a variable for the gateway to test.
                .stepHandler("claim.assess", context -> StepResult.success(Map.of("suspectedFraud",
                        ((Number) context.variables().get("claimsLastYear")).intValue() >= 3)))
                // (workflow variables, arguments from the DSL) -> boolean
                .branchPredicate("isLongStandingCustomer", (variables, arguments) ->
                        ((Number) variables.get("customerYears")).intValue()
                                >= ((Number) arguments.get("minimumYears")).intValue())
                .build()) {
            Map<String, String> routes = new LinkedHashMap<>();
            // Frequent claims are checked first, even for a long-standing customer.
            routes.put("claim-1", route(engine, "claim-1", 4, 10, 800, "domestic", List.of()));
            // A claim flagged for legal review goes there, even for a long-standing customer.
            routes.put("claim-6", route(engine, "claim-6", 0, 8, 800, "domestic", List.of("water-damage", "legal")));
            // The predicate comes before the amount check, so a loyal customer is fast-tracked.
            routes.put("claim-2", route(engine, "claim-2", 0, 8, 20_000, "domestic", List.of()));
            routes.put("claim-3", route(engine, "claim-3", 1, 1, 25_000, "domestic", List.of()));
            routes.put("claim-4", route(engine, "claim-4", 0, 2, 900, "overseas", List.of()));
            routes.put("claim-5", route(engine, "claim-5", 0, 2, 900, "domestic", List.of("glass")));
            return routes;
        }
    }

    private static String route(WorkflowEngine engine, String claimId, int claimsLastYear, int customerYears,
                                int amount, String region, List<String> flags) {
        WorkflowSnapshot claim = engine.snapshot(engine.start("claim-routing", claimId, Map.of(
                "claimId", claimId,
                "claimsLastYear", claimsLastYear,
                "customerYears", customerYears,
                "amount", amount,
                "region", region,
                "flags", flags)));
        // The signal runs the assess step; the gateway then routes straight away.
        ExampleSupport.signal(engine, claim, "claim.submitted", Map.of());
        return engine.snapshot(claim.instanceId()).state();
    }
}
