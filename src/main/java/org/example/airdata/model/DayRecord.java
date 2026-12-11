package org.example.airdata.model;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * Everything synced for one local calendar day. Stored as ~/.airdata/days/YYYY-MM-DD.json so metrics
 * can be recomputed without hitting the API again.
 */
public class DayRecord {
    public LocalDate date;
    public Instant syncedAt;

    /** Average heart rate for each minute of the day (index = minute after local midnight); 0 = no reading. */
    public int[] hrByMinute = new int[1440];
    /** Highest single heart-rate reading in each minute; 0 = no reading. Null in days synced before this field existed. */
    public int[] hrMaxByMinute;

    public Double restingHeartRate;
    /** Nightly average RMSSD, ms. */
    public Double hrvMs;
    public Double deepSleepHrvMs;
    public Double respiratoryRate;
    public Double spo2Average;
    public Double nightlyTempC;
    public Double baselineTempC;
    public Long steps;

    /** Sleep sessions that ended on this day (last night's sleep, plus naps). */
    public List<SleepSession> sleep = new ArrayList<>();
    public List<Workout> workouts = new ArrayList<>();

    public DayRecord() {}

    public DayRecord(LocalDate date) {
        this.date = date;
    }

    public int heartRateMinutes() {
        int n = 0;
        for (int v : hrByMinute) if (v > 0) n++;
        return n;
    }
}
