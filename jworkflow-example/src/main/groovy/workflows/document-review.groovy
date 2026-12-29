// Documents in several states, for the query examples.
workflow("document-review") {
    version "1.0.0"
    correlateBy "documentId"
    start at: "scan"

    step("scan") {
        action "document.scan"
        // No onFailure route: a failed scan leaves the workflow FAILED.
        onSuccess goTo: "awaitReview"
    }

    waitFor("awaitReview") {
        event "review.completed"
        correlateBy "documentId"
        then goTo: "reviewed"
        timeout "P7D", goTo: "expired"
    }

    end("reviewed")
    end("expired")
}
