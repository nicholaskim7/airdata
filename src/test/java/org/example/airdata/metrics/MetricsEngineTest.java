package org.example.airdata.metrics;

import org.example.airdata.model.DayRecord;
import org.example.airdata.model.SleepSession;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.*;

class MetricsEngineTest {

    private final MetricsEngine engine = new MetricsEngine(Profile.DEFAULT);

    private static DayRecord day(LocalDate d, double hrv, double rhr, int asleepMin) {
        DayRecord r = new DayRecord(d);
        r.hrvMs = hrv;
        r.restingHeartRate = rhr;
        r.sleep.add(new SleepSession(d.minusDays(1).atTime(23, 0), d.atTime(7, 0), true, false, 480, asleepMin, 480 - asleepMin, 10,
                Map.of("LIGHT", asleepMin / 2, "DEEP", asleepMin / 4, "REM", asleepMin / 4)));
        return r;
    }

    private TreeMap<LocalDate, DayRecord> history(double lastHrv, double lastRhr, int lastSleep) {
        TreeMap<LocalDate, DayRecord> m = new TreeMap<>();
        LocalDate start = LocalDate.of(2026, 11, 1);
        double[] hrv = {45, 50, 48, 52, 47, 49, 51, 46, 50, 48};
        for (int i = 0; i < hrv.length; i++) m.put(start.plusDays(i), day(start.plusDays(i), hrv[i], 55 + (i % 3), 450));
        LocalDate last = start.plusDays(hrv.length);
        m.put(last, day(last, lastHrv, lastRhr, lastSleep));
        return m;
    }

    @Test
    void calibratesUntilEnoughNights() {
        List<DayMetrics> out = engine.compute(history(50, 56, 450));
        assertEquals("CALIBRATING", out.get(0).recoveryZone());
        assertNull(out.get(0).recovery());
        assertNotNull(out.get(MetricsEngine.MIN_BASELINE).recovery());
    }

    @Test
    void highHrvAndLowRhrIsGreen() {
        DayMetrics m = last(engine.compute(history(70, 50, 480)));
        assertEquals("GREEN", m.recoveryZone(), "recovery " + m.recovery());
    }

    @Test
    void lowHrvHighRhrShortSleepIsRed() {
        DayMetrics m = last(engine.compute(history(30, 64, 300)));
        assertEquals("RED", m.recoveryZone(), "recovery " + m.recovery());
    }

    @Test
    void averageNightIsYellowish() {
        DayMetrics m = last(engine.compute(history(48.5, 56, 450)));
        assertTrue(m.recovery() > 40 && m.recovery() < 75, "recovery " + m.recovery());
    }

    @Test
    void sleepNeedGrowsWithStrainAndDebt() {
        LocalDate d = LocalDate.of(2026, 12, 10);
        double base = engine.sleepNeed(d, Map.of(), Map.of());
        double afterHardDay = engine.sleepNeed(d, Map.of(d.minusDays(1), 18.0), Map.of());
        double afterShortNights = engine.sleepNeed(d, Map.of(), Map.of(d.minusDays(1), 5.0, d.minusDays(2), 5.0, d.minusDays(3), 5.0));
        assertTrue(afterHardDay > base);
        assertTrue(afterShortNights > base);
    }

    @Test
    void normalCdfIsSane() {
        assertEquals(0.5, MetricsEngine.normalCdf(0), 1e-6);
        assertEquals(0.8413, MetricsEngine.normalCdf(1), 1e-3);
        assertEquals(0.0228, MetricsEngine.normalCdf(-2), 1e-3);
    }

    private static DayMetrics last(List<DayMetrics> l) {
        return l.get(l.size() - 1);
    }
}
