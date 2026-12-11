package org.example.airdata.metrics;

import org.example.airdata.model.DayRecord;
import org.example.airdata.model.SleepSession;
import org.example.airdata.model.Workout;

import java.time.Duration;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.function.Function;

/**
 * Whoop-style recovery, strain and sleep, computed from Google Health data.
 * <p>
 * These are approximations of published ideas (HRV-guided readiness, Banister TRIMP, sleep need),
 * not Whoop's proprietary formulas. Every constant lives at the top of this class.
 */
public final class MetricsEngine {

    /** Days of history used for personal baselines. */
    static final int BASELINE_DAYS = 30;
    /** Minimum baseline nights before recovery is scored. */
    static final int MIN_BASELINE = 4;

    /** Recovery weights for the HRV, resting-HR and sleep z-scores. Missing parts are dropped and the rest re-weighted. */
    static final double W_HRV = 0.55, W_RHR = 0.25, W_SLEEP = 0.20;
    /** Shift so a perfectly average night lands near 60%, as typical Whoop users see. */
    static final double RECOVERY_OFFSET = 0.25;

    /** Minutes at or above this fraction of heart-rate reserve count toward strain (filters resting heart rate out). */
    static final double TRIMP_HRR_FLOOR = 0.30;
    /** TRIMP that maps to a strain of 21. */
    static final double TRIMP_AT_21 = 600;

    private static final DateTimeFormatter HM = DateTimeFormatter.ofPattern("HH:mm");

    private final Profile profile;

    public MetricsEngine(Profile profile) {
        this.profile = profile;
    }

    public List<DayMetrics> compute(NavigableMap<LocalDate, DayRecord> days) {
        List<DayMetrics> out = new ArrayList<>();
        Map<LocalDate, Double> strainByDay = new LinkedHashMap<>();
        Map<LocalDate, Double> sleepByDay = new LinkedHashMap<>();
        for (DayRecord day : days.values()) {
            DayMetrics m = computeDay(day, days, strainByDay, sleepByDay);
            strainByDay.put(day.date, m.strain());
            sleepByDay.put(day.date, m.sleepHours());
            out.add(m);
        }
        return out;
    }

    private DayMetrics computeDay(DayRecord day, NavigableMap<LocalDate, DayRecord> days,
                                  Map<LocalDate, Double> strainByDay, Map<LocalDate, Double> sleepByDay) {
        NavigableMap<LocalDate, DayRecord> history = days.subMap(day.date.minusDays(BASELINE_DAYS), true, day.date, false);
        int maxHr = profile.effectiveMaxHeartRate();
        Baseline rhrBase = Baseline.of(history, d -> d.restingHeartRate);
        double rhr = day.restingHeartRate != null ? day.restingHeartRate
                : rhrBase.n() > 0 ? rhrBase.mean() : 60;

        // ---- strain
        Strain.Result strain = Strain.compute(day.hrByMinute, day.hrMaxByMinute, 0, 1440, rhr, maxHr, female());
        List<DayMetrics.WorkoutStrain> workouts = new ArrayList<>();
        for (Workout w : day.workouts) {
            int from = w.start().getHour() * 60 + w.start().getMinute();
            int to = w.end().toLocalDate().equals(day.date) ? w.end().getHour() * 60 + w.end().getMinute() + 1 : 1440;
            Strain.Result ws = Strain.compute(day.hrByMinute, day.hrMaxByMinute, from, to, rhr, maxHr, female());
            workouts.add(new DayMetrics.WorkoutStrain(
                    w.displayName() != null ? w.displayName() : pretty(w.exerciseType()),
                    w.start().format(HM), (int) Duration.between(w.start(), w.end()).toMinutes(),
                    w.averageHeartRate(), ws.peakHr() > 0 ? ws.peakHr() : null, w.calories(), round1(ws.strain())));
        }
        boolean hasHr = day.heartRateMinutes() > 0;

        // ---- sleep
        SleepSession main = day.sleep.stream().filter(s -> !s.nap() && s.mainSleep()).findFirst()
                .orElse(day.sleep.stream().filter(s -> !s.nap()).max((x, y) -> x.minutesAsleep() - y.minutesAsleep()).orElse(null));
        int napMinutes = day.sleep.stream().filter(s -> s != null && s != main).mapToInt(SleepSession::minutesAsleep).sum();
        Double sleepHours = main == null ? null : (main.minutesAsleep() + napMinutes) / 60.0;
        double need = sleepNeed(day.date, strainByDay, sleepByDay);
        Integer sleepPerf = sleepHours == null ? null : (int) Math.round(Math.min(1.0, sleepHours / need) * 100);

        // ---- recovery
        Baseline hrvBase = Baseline.of(history, d -> d.hrvMs == null || d.hrvMs <= 0 ? null : Math.log(d.hrvMs));
        Baseline respBase = Baseline.of(history, d -> d.respiratoryRate);
        List<String> flags = new ArrayList<>();
        Integer recovery = null;
        String zone = "CALIBRATING";
        if (day.hrvMs != null && day.hrvMs > 0 && hrvBase.n() >= MIN_BASELINE) {
            double zHrv = clamp((Math.log(day.hrvMs) - hrvBase.mean()) / Math.max(hrvBase.sd(), 0.08), -3, 3);
            Double zRhr = day.restingHeartRate == null || rhrBase.n() < MIN_BASELINE ? null
                    : clamp(-(day.restingHeartRate - rhrBase.mean()) / Math.max(rhrBase.sd(), 1.5), -3, 3);
            Double zSleep = sleepPerf == null ? null : clamp((sleepPerf / 100.0 - 0.85) / 0.10, -3, 1.5);
            double score = W_HRV * zHrv, weight = W_HRV;
            if (zRhr != null) { score += W_RHR * zRhr; weight += W_RHR; }
            if (zSleep != null) { score += W_SLEEP * zSleep; weight += W_SLEEP; }
            double composite = score / weight + RECOVERY_OFFSET;

            if (day.respiratoryRate != null && respBase.n() >= MIN_BASELINE
                    && day.respiratoryRate - respBase.mean() > Math.max(2 * respBase.sd(), 1.0)) {
                flags.add("Respiratory rate elevated");
                composite -= 0.3;
            }
            Double tempDev = tempDeviation(day);
            if (tempDev != null && tempDev > 0.5) {
                flags.add("Skin temperature elevated");
                composite -= 0.3;
            }
            recovery = (int) Math.round(clamp(100 * normalCdf(composite), 1, 99));
            zone = recovery >= 67 ? "GREEN" : recovery >= 34 ? "YELLOW" : "RED";
        } else if (day.hrvMs == null) {
            zone = "NO_DATA";
        }

        return new DayMetrics(day.date,
                recovery, zone, day.hrvMs, hrvBase.n() > 0 ? Math.exp(hrvBase.mean()) : null,
                day.restingHeartRate, rhrBase.n() > 0 ? round1(rhrBase.mean()) : null,
                day.respiratoryRate, respBase.n() > 0 ? round1(respBase.mean()) : null,
                tempDeviation(day), day.spo2Average, flags,
                hasHr ? round1(strain.strain()) : null, hasHr ? round1(strain.trimp()) : null, strain.zoneMinutes(),
                day.heartRateMinutes(), strain.peakHr() > 0 ? strain.peakHr() : null, workouts,
                sleepHours == null ? null : round2(sleepHours), round2(need), sleepPerf,
                main == null ? null : (int) Math.round(main.efficiency() * 100),
                main == null ? Map.of() : main.stageMinutes(),
                main == null ? null : main.start().format(HM), main == null ? null : main.end().format(HM),
                napMinutes, day.steps);
    }

    /**
     * Sleep need for the night ending on {@code date}: baseline need, plus extra for yesterday's strain,
     * plus half of the average shortfall over the three nights before.
     */
    double sleepNeed(LocalDate date, Map<LocalDate, Double> strainByDay, Map<LocalDate, Double> sleepByDay) {
        double base = profile.sleepNeedHours();
        Double yStrain = strainByDay.get(date.minusDays(1));
        double strainExtra = yStrain == null ? 0 : Math.max(0, yStrain - 10) * 4 / 60.0; // 4 min per strain point over 10
        double shortfall = 0;
        int n = 0;
        for (int i = 1; i <= 3; i++) {
            Double h = sleepByDay.get(date.minusDays(i));
            if (h != null) {
                shortfall += Math.max(0, base - h);
                n++;
            }
        }
        double debt = n == 0 ? 0 : 0.5 * shortfall / n;
        return base + strainExtra + debt;
    }

    private boolean female() {
        return profile.female();
    }

    private static Double tempDeviation(DayRecord d) {
        return d.nightlyTempC == null || d.baselineTempC == null ? null : round2(d.nightlyTempC - d.baselineTempC);
    }

    /** Standard normal CDF (Abramowitz-Stegun 7.1.26 erf). */
    static double normalCdf(double z) {
        double x = Math.abs(z) / Math.sqrt(2);
        double t = 1 / (1 + 0.3275911 * x);
        double erf = 1 - (((((1.061405429 * t - 1.453152027) * t) + 1.421413741) * t - 0.284496736) * t + 0.254829592) * t * Math.exp(-x * x);
        return z >= 0 ? 0.5 * (1 + erf) : 0.5 * (1 - erf);
    }

    static double clamp(double v, double lo, double hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    private static double round1(double v) {
        return Math.round(v * 10) / 10.0;
    }

    private static double round2(double v) {
        return Math.round(v * 100) / 100.0;
    }

    private static String pretty(String enumName) {
        String s = enumName.replace('_', ' ').toLowerCase();
        return s.isEmpty() ? "Workout" : Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    /** Mean and sample standard deviation of a metric over the baseline window. */
    record Baseline(int n, double mean, double sd) {
        static Baseline of(NavigableMap<LocalDate, DayRecord> history, Function<DayRecord, Double> f) {
            double sum = 0, sq = 0;
            int n = 0;
            for (DayRecord d : history.values()) {
                Double v = f.apply(d);
                if (v == null) continue;
                sum += v;
                sq += v * v;
                n++;
            }
            if (n == 0) return new Baseline(0, 0, 0);
            double mean = sum / n;
            double var = n > 1 ? Math.max(0, (sq - n * mean * mean) / (n - 1)) : 0;
            return new Baseline(n, mean, Math.sqrt(var));
        }
    }
}
