// No start event of its own: WorkflowEngineBuilder.startWorkflowOn("account.opened", "welcome-pack") starts it.
workflow("welcome-pack") {
    version "1.0.0"
    correlateBy "customerId"
    start at: "sendPack"

    step("sendPack") {
        action "SendWelcomePack"
        onSuccess goTo: "sent"
    }

    end("sent")
}
