package org.example.airdata;

import org.example.airdata.metrics.DayMetrics;

import java.util.List;
import java.util.Map;

/** Terminal output. */
final class Report {

    private Report() {}

    static void printDay(DayMetrics m) {
        System.out.println("\n  " + m.date() + "\n");
        System.out.printf("  RECOVERY  %s%n", m.recovery() == null ? label(m.recoveryZone()) : m.recovery() + "%  " + m.recoveryZone());
        System.out.printf("    HRV            %s   (baseline %s)%n", fmt(m.hrvMs(), "%.0f ms"), fmt(m.hrvBaselineMs(), "%.0f ms"));
        System.out.printf("    Resting HR     %s   (baseline %s)%n", fmt(m.restingHr(), "%.0f bpm"), fmt(m.restingHrBaseline(), "%.0f bpm"));
        System.out.printf("    Respiratory    %s   (baseline %s)%n", fmt(m.respiratoryRate(), "%.1f /min"), fmt(m.respiratoryRateBaseline(), "%.1f /min"));
        System.out.printf("    Skin temp      %s%n", fmt(m.skinTempDeviationC(), "%+.1f °C vs baseline"));
        System.out.printf("    SpO2           %s%n", fmt(m.spo2(), "%.0f %%"));
        m.flags().forEach(f -> System.out.println("    ! " + f));

        System.out.printf("%n  STRAIN    %s / 21%n", fmt(m.strain(), "%.1f"));
        int[] z = m.zoneMinutes();
        System.out.printf("    Zones 1-5      %d / %d / %d / %d / %d min%n", z[0], z[1], z[2], z[3], z[4]);
        System.out.printf("    Peak HR        %s     Steps %s%n", m.maxHr() == null ? "-" : m.maxHr() + " bpm", m.steps() == null ? "-" : "%,d".formatted(m.steps()));
        System.out.printf("    HR coverage    %d of 1440 min%n", m.heartRateMinutes());
        for (DayMetrics.WorkoutStrain w : m.workouts()) {
            System.out.printf("    • %s %s, %d min, strain %.1f%s%n", w.start(), w.name(), w.minutes(), w.strain(),
                    (w.avgHr() == null ? "" : ", avg " + w.avgHr() + " bpm") + (w.peakHr() == null ? "" : ", peak " + w.peakHr() + " bpm"));
        }

        System.out.printf("%n  SLEEP     %s of %s needed  (%s)%n", hours(m.sleepHours()), hours(m.sleepNeedHours()),
                m.sleepPerformance() == null ? "-" : m.sleepPerformance() + "% performance");
        if (m.bedtime() != null) System.out.printf("    %s → %s, efficiency %d%%%n", m.bedtime(), m.wakeTime(), m.sleepEfficiency());
        for (Map.Entry<String, Integer> e : m.sleepStages().entrySet()) {
            System.out.printf("    %-14s %s%n", cap(e.getKey()), hours(e.getValue() / 60.0));
        }
        if (m.napMinutes() != null && m.napMinutes() > 0) System.out.printf("    Naps           %d min%n", m.napMinutes());
        System.out.println();
    }

    static void printTable(List<DayMetrics> rows) {
        System.out.printf("%n  %-10s  %8s  %6s  %6s  %6s  %7s  %6s  %7s%n", "Date", "Recovery", "HRV", "RHR", "Strain", "Sleep", "Perf", "Steps");
        System.out.println("  " + "-".repeat(70));
        for (DayMetrics m : rows) {
            System.out.printf("  %-10s  %8s  %6s  %6s  %6s  %7s  %6s  %7s%n", m.date(),
                    m.recovery() == null ? "-" : m.recovery() + "% " + m.recoveryZone().charAt(0),
                    fmt(m.hrvMs(), "%.0f"), fmt(m.restingHr(), "%.0f"), fmt(m.strain(), "%.1f"),
                    hours(m.sleepHours()), m.sleepPerformance() == null ? "-" : m.sleepPerformance() + "%",
                    m.steps() == null ? "-" : "%,d".formatted(m.steps()));
        }
        System.out.println();
    }

    private static String label(String zone) {
        return switch (zone) {
            case "CALIBRATING" -> "calibrating (needs a few more nights of HRV)";
            case "NO_DATA" -> "no HRV for this night";
            default -> zone;
        };
    }

    private static String fmt(Double v, String f) {
        return v == null ? "-" : f.formatted(v);
    }

    private static String hours(Double h) {
        if (h == null) return "-";
        int mins = (int) Math.round(h * 60);
        return "%d:%02d".formatted(mins / 60, mins % 60);
    }

    private static String cap(String s) {
        return s.equals("REM") || s.isEmpty() ? s : s.charAt(0) + s.substring(1).toLowerCase();
    }
}
