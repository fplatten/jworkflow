// Version 1.0.0: a flat discount.
workflow("discount-policy") {
    version "1.0.0"
    correlateBy "orderId"
    start at: "applyDiscount"

    step("applyDiscount") {
        action "ApplyFlatDiscount"
        onSuccess goTo: "priced"
    }

    end("priced")
}
