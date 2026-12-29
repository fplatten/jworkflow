package org.jworkflow.example.capabilities;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicReference;

/**
 * A clock that only moves when told to. Durable engines read time from the clock given to
 * {@code WorkflowEngineBuilder.clock(...)}, so advancing it makes a two-day timeout fire straight away.
 */
public final class ExampleClock extends Clock {
    private final AtomicReference<Instant> now;

    /**
     * Creates a clock stopped at the given instant.
     * @param start the instant the clock starts at
     */
    public ExampleClock(Instant start) {
        this.now = new AtomicReference<>(start);
    }

    /**
     * Moves the clock forward.
     * @param amount how far to move it
     */
    public void advance(Duration amount) {
        now.updateAndGet(current -> current.plus(amount));
    }

    @Override
    public ZoneId getZone() {
        return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
        if (ZoneOffset.UTC.equals(zone)) {
            return this;
        }
        throw new UnsupportedOperationException("ExampleClock is always UTC");
    }

    @Override
    public Instant instant() {
        return now.get();
    }
}
