package org.example.airdata;

import org.example.airdata.api.DayStore;
import org.example.airdata.model.DayRecord;
import org.example.airdata.model.SleepSession;
import org.example.airdata.model.Workout;

import java.io.IOException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Random;

/** Generated sample data, kept apart from real data in ~/.airdata/demo-days, so the app can be tried without an account. */
final class DemoData {

    private DemoData() {}

    static DayStore store() throws IOException {
        DayStore store = new DayStore(Config.HOME.resolve("demo-days"));
        LocalDate today = LocalDate.now();
        if (store.load(today) != null) return store;
        Random r = new Random(42);
        for (int i = 59; i >= 0; i--) {
            LocalDate d = today.minusDays(i);
            DayRecord day = new DayRecord(d);
            day.syncedAt = Instant.now();
            boolean hard = r.nextDouble() < 0.35;
            double fatigue = r.nextGaussian();
            day.restingHeartRate = (double) Math.round(56 + 2.5 * fatigue);
            day.hrvMs = (double) Math.round(Math.exp(Math.log(48) - 0.15 * fatigue + 0.05 * r.nextGaussian()));
            day.respiratoryRate = Math.round((14.5 + 0.4 * r.nextGaussian()) * 10) / 10.0;
            day.spo2Average = (double) Math.round(96 + r.nextGaussian());
            day.baselineTempC = 33.8;
            day.nightlyTempC = Math.round((33.8 + 0.2 * r.nextGaussian()) * 100) / 100.0;
            day.steps = (long) (6000 + r.nextInt(7000) + (hard ? 3000 : 0));

            int asleep = (int) (360 + r.nextInt(150));
            LocalDateTime bed = d.minusDays(1).atTime(22, 30).plusMinutes(r.nextInt(90));
            int awake = 20 + r.nextInt(30);
            Map<String, Integer> stages = new LinkedHashMap<>();
            stages.put("LIGHT", (int) (asleep * 0.52));
            stages.put("DEEP", (int) (asleep * 0.18));
            stages.put("REM", asleep - (int) (asleep * 0.52) - (int) (asleep * 0.18));
            stages.put("AWAKE", awake);
            day.sleep.add(new SleepSession(bed, bed.plusMinutes(asleep + awake), true, false, asleep + awake, asleep, awake, 12, stages));

            for (int m = 0; m < 1440; m++) {
                boolean sleeping = m < bed.plusMinutes(asleep + awake).getHour() * 60;
                int base = sleeping ? 52 : 70 + (m > 1380 ? -8 : 0);
                day.hrByMinute[m] = base + (int) Math.round(4 * r.nextGaussian());
            }
            if (hard || r.nextDouble() < 0.3) {
                int start = 17 * 60 + r.nextInt(90), len = 30 + r.nextInt(50);
                int target = hard ? 150 + r.nextInt(20) : 120 + r.nextInt(15);
                for (int m = start; m < start + len; m++) day.hrByMinute[m] = target + (int) Math.round(6 * r.nextGaussian());
                LocalDateTime s = d.atStartOfDay().plusMinutes(start);
                day.workouts.add(new Workout(s, s.plusMinutes(len), hard ? "RUNNING" : "WALKING", hard ? "Run" : "Walk",
                        target, hard ? 9.0 * len : 4.5 * len, hard ? len * 170.0 : len * 90.0, (double) len));
            }
            store.save(day);
        }
        return store;
    }
}
