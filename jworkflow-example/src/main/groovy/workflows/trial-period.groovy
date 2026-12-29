// A workflow that waits for up to two weeks. Its state, wait and timer live in the database, not in memory.
workflow("trial-period") {
    version "1.0.0"
    correlateBy "accountId"
    start at: "awaitConversion"

    waitFor("awaitConversion") {
        event "trial.converted"
        correlateBy "accountId"
        then goTo: "converted"
        timeout "P14D", goTo: "expired"
    }

    end("converted")
    end("expired")
}
