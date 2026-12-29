// The parent workflow calls credit-check as a sub-workflow. The child runs to completion inside the call:
// only a COMPLETED child takes onSuccess; a failed child, or one that would have to wait, takes onFailure.
workflow("loan-application") {
    version "1.0.0"
    correlateBy "applicationId"
    start at: "collectApplication"

    step("collectApplication") {
        action "application.collect"
        onSuccess goTo: "checkCredit"
    }

    subWorkflow("checkCredit") {
        workflow "credit-check", version: "1"
        // The child sees only the mapped variables: the parent's creditScore as score.
        input variable: "creditScore", as: "score"
        onSuccess emit: "credit.approved", goTo: "approved"
        onFailure emit: "credit.rejected", goTo: "referred"
    }

    end("approved")
    end("referred")
}
