// Version 2.0.0: a tiered discount. Version 1.0.0 stays registered alongside it.
workflow("discount-policy") {
    version "2.0.0"
    correlateBy "orderId"
    start at: "applyDiscount"

    step("applyDiscount") {
        action "ApplyTieredDiscount"
        onSuccess goTo: "priced"
    }

    end("priced")
}
