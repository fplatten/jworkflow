// Child workflow called by loan-application.
workflow("credit-check") {
    version "1"
    start at: "recordInquiry"

    step("recordInquiry") {
        action "credit.inquire"
        onSuccess goTo: "decide"
    }

    gateway("decide", type: "exclusive") {
        when variable: "score", gte: 600, goTo: "creditApproved"
        when variable: "score", lt: 300, goTo: "fraudCheck"
        otherwise goTo: "declineCredit"
    }

    // Its handler always fails and there is no onFailure route, so the child ends FAILED.
    step("declineCredit") {
        action "credit.decline"
        onSuccess goTo: "creditApproved"
    }

    // A child cannot wait: reaching this node cancels the child and fails the call.
    waitFor("fraudCheck") {
        event "fraud.cleared"
        then goTo: "creditApproved"
    }

    end("creditApproved")
}
