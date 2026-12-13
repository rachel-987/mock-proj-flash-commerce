package fstr.mock.flash_commerce.shared;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;

public class MutableClock extends Clock {

    private final AtomicReference<Instant> currentTime;

    private final ZoneId zone;

    public MutableClock(
            Instant instant,
            ZoneId zone
    ) {
        this(
                new AtomicReference<>(
                        Objects.requireNonNull(instant)
                ),
                zone
        );
    }

    private MutableClock(
            AtomicReference<Instant> currentTime,
            ZoneId zone
    ) {
        this.currentTime = currentTime;
        this.zone = Objects.requireNonNull(zone);
    }

    public void setInstant(Instant instant) {
        currentTime.set(
                Objects.requireNonNull(instant)
        );
    }

    @Override
    public Instant instant() {
        return currentTime.get();
    }

    @Override
    public ZoneId getZone() {
        return zone;
    }

    @Override
    public Clock withZone(ZoneId zone) {
        return new MutableClock(
                currentTime,
                zone
        );
    }
}