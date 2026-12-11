package org.example.airdata.model;

import java.time.LocalDateTime;
import java.util.Map;

/** One sleep session, in the wearer's local time. Stage minutes keyed by LIGHT, DEEP, REM, AWAKE, ... */
public record SleepSession(
        LocalDateTime start,
        LocalDateTime end,
        boolean mainSleep,
        boolean nap,
        int minutesInSleepPeriod,
        int minutesAsleep,
        int minutesAwake,
        int minutesToFallAsleep,
        Map<String, Integer> stageMinutes) {

    /** Asleep / time in bed, 0..1. */
    public double efficiency() {
        return minutesInSleepPeriod <= 0 ? 0 : (double) minutesAsleep / minutesInSleepPeriod;
    }
}
