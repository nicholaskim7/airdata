package org.example.airdata.metrics;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/** Derived, Whoop-style metrics for one day. Null means "not enough data". */
public record DayMetrics(
        LocalDate date,

        // Recovery: how ready you are, from last night's HRV, resting HR and sleep vs your own baseline.
        Integer recovery,
        String recoveryZone,          // GREEN (67-100), YELLOW (34-66), RED (0-33), CALIBRATING
        Double hrvMs,
        Double hrvBaselineMs,
        Double restingHr,
        Double restingHrBaseline,
        Double respiratoryRate,
        Double respiratoryRateBaseline,
        Double skinTempDeviationC,
        Double spo2,
        List<String> flags,

        // Strain: cardiovascular load for the day, 0-21, logarithmic.
        Double strain,
        Double trimp,
        int[] zoneMinutes,            // minutes in zones 1-5 (50-60, 60-70, 70-80, 80-90, 90-100 % of max HR)
        int heartRateMinutes,         // minutes of the day with a heart-rate reading
        Integer maxHr,
        List<WorkoutStrain> workouts,

        // Sleep: the night that ended this morning.
        Double sleepHours,
        Double sleepNeedHours,
        Integer sleepPerformance,     // % of need
        Integer sleepEfficiency,      // % of time in bed asleep
        Map<String, Integer> sleepStages,
        String bedtime,
        String wakeTime,
        Integer napMinutes,

        Long steps) {

    public record WorkoutStrain(String name, String start, int minutes, Integer avgHr, Integer peakHr, Double calories, double strain) {}
}
