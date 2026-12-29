// Events are routed to the instance that waits for them, by instance id or by correlation id.
workflow("shipment-tracking") {
    version "1.0.0"
    correlateBy "trackingNumber"
    start at: "awaitCollection"

    waitFor("awaitCollection") {
        event "parcel.collected"
        correlateBy "trackingNumber"
        then goTo: "awaitDelivery"
    }

    waitFor("awaitDelivery") {
        event "parcel.delivered"
        correlateBy "trackingNumber"
        then goTo: "delivered"
    }

    end("delivered")
}
