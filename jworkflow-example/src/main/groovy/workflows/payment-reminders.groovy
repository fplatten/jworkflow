// A bounded loop: send reminders while the invoice is unpaid, at most three times.
workflow("payment-reminders") {
    version "1.0.0"
    correlateBy "invoiceId"
    start at: "remind"

    loop("remind") {
        whileCondition variable: "paid", eq: false
        maxIterations 3
        doStep "sendReminder"
        then goTo: "closeOut"
    }

    step("sendReminder") {
        action "reminder.send"
        // Back to the loop, which decides whether to go round again.
        onSuccess goTo: "remind"
    }

    gateway("closeOut", type: "exclusive") {
        when variable: "paid", eq: true, goTo: "settled"
        otherwise goTo: "sentToCollections"
    }

    end("settled")
    end("sentToCollections")
}
