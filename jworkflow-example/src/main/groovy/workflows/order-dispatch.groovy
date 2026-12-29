// Fed by the inbox, publishing through the outbox.
workflow("order-dispatch") {
    version "1.0.0"
    correlateBy "orderId"
    start at: "dispatch"

    step("dispatch") {
        action "order.dispatch"
        onSuccess goTo: "dispatched"
    }

    end("dispatched")
}
