// Three kinds of timeout: emit-only (an SLA warning), on a wait, and on a step.
workflow("support-ticket") {
    version "1.0.0"
    correlateBy "ticketId"
    start at: "triage"

    step("triage") {
        action "ticket.triage"
        // Emit-only: announce the breach and stay in triage.
        timeout "PT4H", emit: "ticket.sla_breached"
        onSuccess goTo: "awaitCustomer"
    }

    waitFor("awaitCustomer") {
        event "customer.replied"
        correlateBy "ticketId"
        then goTo: "resolve"
        // No reply within two days closes the ticket.
        timeout "P2D", goTo: "autoClosed"
    }

    step("resolve") {
        action "ticket.resolve"
        // Moves on and announces it: goTo and emit can be combined.
        timeout "PT8H", goTo: "escalated", emit: "ticket.escalated"
        onSuccess goTo: "resolved"
    }

    end("resolved")
    end("autoClosed")
    end("escalated")
}
