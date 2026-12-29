// Fork and join. An instance has one current state, so the engine does not run the branches itself:
// entering the fork publishes one branch.started event per branch, and the instance waits at the join
// until signals carrying the fork's forkExecutionId report every required branch complete.
workflow("order-packing") {
    version "1.0.0"
    correlateBy "orderId"
    start at: "prepare"

    fork("prepare") {
        branch "pick", goTo: "pickItems"
        branch "invoice", goTo: "issueInvoice"
        join "packed", whenComplete: ["pick", "invoice"], goTo: "ship", emit: "order.packed"
    }

    // Branch targets name the work a branch stands for; workers outside the engine do it.
    step("pickItems") {
        action "items.pick"
        onSuccess goTo: "packed"
    }

    step("issueInvoice") {
        action "invoice.issue"
        onSuccess goTo: "packed"
    }

    step("ship") {
        action "order.ship"
        onSuccess goTo: "shipped"
    }

    end("shipped")
}
