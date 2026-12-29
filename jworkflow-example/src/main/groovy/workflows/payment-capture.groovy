// Automatic retries with backoff, a failure route, and a step left FAILED for an operator to retry.
workflow("payment-capture") {
    version "1.0.0"
    correlateBy "paymentId"
    start at: "capturePayment"

    step("capturePayment") {
        action "payment.capture"
        // Up to three attempts, 30 seconds apart. With no onFailure route, the workflow is FAILED afterwards.
        retry maxAttempts: 3, backoff: "PT30S"
        onSuccess goTo: "sendReceipt"
    }

    step("sendReceipt") {
        action "receipt.send"
        onSuccess goTo: "completed"
        // A failure here is not fatal: the workflow takes this route instead.
        onFailure goTo: "completedWithoutReceipt"
    }

    end("completed")
    end("completedWithoutReceipt")
}
