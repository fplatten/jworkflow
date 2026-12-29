// The same workflow is built with WorkflowDefinitionBuilder in DefinitionStylesExample.
workflow("expense-approval") {
    version "1.0.0"
    correlateBy "expenseId"
    start at: "submit"

    step("submit") {
        action "expense.submit"
        onSuccess goTo: "awaitApproval"
    }

    waitFor("awaitApproval") {
        event "expense.approved"
        correlateBy "expenseId"
        then goTo: "approved"
    }

    end("approved")
}
