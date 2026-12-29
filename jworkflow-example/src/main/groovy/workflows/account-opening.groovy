// Started by an event, with steps that call registered listener objects instead of step handlers.
workflow("account-opening") {
    version "1.0.0"
    correlateBy "customerId"
    start when: "account.requested"

    step("verifyIdentity") {
        on "account.requested"
        // The listener does the work and publishes kyc.verified, which completes this step.
        run { event, context ->
            context.listener("identityListener").verify(event)
        }
        then waitFor "kyc.verified", goTo: "openAccount"
    }

    step("openAccount") {
        on "kyc.verified"
        run { event, context ->
            context.listener("accountListener").open(event)
        }
        then waitFor "account.opened", goTo: "opened"
    }

    end("opened")
}
