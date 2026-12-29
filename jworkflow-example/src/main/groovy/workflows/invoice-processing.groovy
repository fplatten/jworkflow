// Step handlers registered with WorkflowEngineBuilder.stepHandler(action, handler) run each step's action.
workflow("invoice-processing") {
    version "1.0.0"
    correlateBy "invoiceId"
    start at: "calculateTotals"

    step("calculateTotals") {
        action "invoice.calculate"
        onSuccess goTo: "checkCredit"
        onFailure goTo: "rejected"
    }

    step("checkCredit") {
        action "credit.check"
        onSuccess goTo: "approved"
        onFailure goTo: "rejected"
    }

    end("approved")
    end("rejected")
}
