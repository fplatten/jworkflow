// A long-lived workflow used to show the command API: start, signal, cancel and resume.
workflow("subscription") {
    version "1.0.0"
    correlateBy "subscriptionId"
    start at: "awaitActivation"

    waitFor("awaitActivation") {
        event "subscription.activated"
        correlateBy "subscriptionId"
        then goTo: "active"
    }

    waitFor("active") {
        event "subscription.ended"
        correlateBy "subscriptionId"
        then goTo: "ended"
    }

    end("ended")
}
