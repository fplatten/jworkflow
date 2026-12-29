// An exclusive gateway: the first matching route wins, otherwise is the fallback.
workflow("claim-routing") {
    version "1.0.0"
    correlateBy "claimId"
    start at: "assess"

    step("assess") {
        action "claim.assess"
        onSuccess goTo: "route"
    }

    gateway("route", type: "exclusive") {
        when variable: "suspectedFraud", eq: true, goTo: "fraudInvestigation"
        // contains matches an element of a list (or a substring of a string).
        when variable: "flags", contains: "legal", goTo: "legalReview"
        // A predicate is a Java function registered with WorkflowEngineBuilder.branchPredicate(...).
        when predicate: "isLongStandingCustomer", arguments: [minimumYears: 5], goTo: "fastTrack"
        when variable: "amount", gt: 10000, goTo: "seniorAdjuster"
        when variable: "region", ne: "domestic", goTo: "internationalDesk"
        otherwise goTo: "standardHandling"
    }

    end("fraudInvestigation")
    end("legalReview")
    end("fastTrack")
    end("seniorAdjuster")
    end("internationalDesk")
    end("standardHandling")
}
