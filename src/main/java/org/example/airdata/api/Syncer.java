package org.example.airdata.api;

import com.fasterxml.jackson.databind.JsonNode;
import org.example.airdata.Json;
import org.example.airdata.model.DayRecord;
import org.example.airdata.model.SleepSession;
import org.example.airdata.model.Workout;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.BiConsumer;

/**
 * Pulls a date range from the Google Health API and turns it into {@link DayRecord}s.
 * <p>
 * Filter expressions use the snake_case data type name ({@code heart_rate}, {@code daily_heart_rate_variability}),
 * while URL paths use the kebab-case id ({@code heart-rate}).
 */
public final class Syncer {

    private final HealthApiClient api;
    private final DayRepository store;
    private final java.util.function.Consumer<String> log;

    public Syncer(HealthApiClient api, DayRepository store) {
        this(api, store, System.out::println);
    }

    public Syncer(HealthApiClient api, DayRepository store, java.util.function.Consumer<String> log) {
        this.api = api;
        this.store = store;
        this.log = log;
    }

    /**
     * Syncs everything since the last stored day (re-fetching it and the day before, which may still be
     * filling in) up to {@code today}, so gaps fill themselves. With no history, fetches {@code initialDays}.
     */
    public void syncSinceLast(LocalDate today, int initialDays) throws IOException, InterruptedException {
        LocalDate latest = store.latest();
        LocalDate from = latest == null ? today.minusDays(initialDays - 1) : latest.minusDays(1);
        if (from.isBefore(today.minusDays(89))) from = today.minusDays(89);
        sync(from, today, false, today);
    }

    /** Syncs {@code from..to} inclusive, with the local clock's today. */
    public void sync(LocalDate from, LocalDate to, boolean force) throws IOException, InterruptedException {
        sync(from, to, force, LocalDate.now());
    }

    /** Days per chunk: each chunk is saved before the next starts, so an interrupted sync resumes where it stopped. */
    static final int CHUNK_DAYS = 3;

    /** Optional progress callback: (days done, days total). */
    private java.util.function.BiConsumer<Integer, Integer> progress = (done, total) -> {};

    public Syncer onProgress(java.util.function.BiConsumer<Integer, Integer> progress) {
        this.progress = progress;
        return this;
    }

    /**
     * Syncs {@code from..to} inclusive, oldest first, in chunks of {@link #CHUNK_DAYS} that are each saved
     * as soon as they finish. Days already cached are skipped unless {@code force} or recent.
     */
    public synchronized void sync(LocalDate from, LocalDate to, boolean force, LocalDate today) throws IOException, InterruptedException {
        int total = (int) java.time.temporal.ChronoUnit.DAYS.between(from, to) + 1;
        int done = 0;
        progress.accept(0, total);
        for (LocalDate start = from; !start.isAfter(to); start = start.plusDays(CHUNK_DAYS)) {
            LocalDate end = start.plusDays(CHUNK_DAYS - 1).isAfter(to) ? to : start.plusDays(CHUNK_DAYS - 1);
            syncChunk(start, end, force, today);
            done += (int) java.time.temporal.ChronoUnit.DAYS.between(start, end) + 1;
            progress.accept(done, total);
        }
        log.accept("Done.");
    }

    private void syncChunk(LocalDate from, LocalDate to, boolean force, LocalDate today) throws IOException, InterruptedException {
        LocalDate refreshFrom = today.minusDays(2); // recent days are still filling in
        TreeMap<LocalDate, DayRecord> days = new TreeMap<>();
        for (LocalDate d = from; !d.isAfter(to); d = d.plusDays(1)) {
            DayRecord cached = store.load(d);
            if (cached != null && !force && d.isBefore(refreshFrom)) continue;
            days.put(d, new DayRecord(d));
        }
        if (days.isEmpty()) {
            log.accept("  " + from + " .. " + to + " already cached (use --force to re-download)");
            return;
        }
        attempts = 0;
        failures = 0;
        LocalDate a = days.firstKey(), b = days.lastKey();
        log.accept("Syncing %d day(s), %s .. %s".formatted(days.size(), a, b));

        step("resting heart rate", () -> daily("daily-resting-heart-rate", a, b, days,
                (day, p) -> day.restingHeartRate = Json.num(p, "beatsPerMinute")));
        step("heart rate variability", () -> daily("daily-heart-rate-variability", a, b, days, (day, p) -> {
            day.hrvMs = Json.num(p, "averageHeartRateVariabilityMilliseconds");
            day.deepSleepHrvMs = Json.num(p, "deepSleepRootMeanSquareOfSuccessiveDifferencesMilliseconds");
        }));
        step("respiratory rate", () -> daily("daily-respiratory-rate", a, b, days,
                (day, p) -> day.respiratoryRate = Json.num(p, "breathsPerMinute")));
        step("blood oxygen", () -> daily("daily-oxygen-saturation", a, b, days,
                (day, p) -> day.spo2Average = Json.num(p, "averagePercentage")));
        step("skin temperature", () -> daily("daily-sleep-temperature-derivations", a, b, days, (day, p) -> {
            day.nightlyTempC = Json.num(p, "nightlyTemperatureCelsius");
            day.baselineTempC = Json.num(p, "baselineTemperatureCelsius");
        }));
        step("sleep", () -> sleep(a, b, days));
        step("workouts", () -> workouts(a, b, days));
        step("steps", () -> steps(a, b, days));
        for (DayRecord day : days.values()) {
            step("heart rate " + day.date, () -> heartRate(day));
        }

        if (failures > 0 && failures >= attempts) {
            throw new IOException("Every request failed; nothing was saved. Last error: " + lastError);
        }
        Instant now = Instant.now();
        for (DayRecord day : days.values()) {
            day.syncedAt = now;
            store.save(day);
        }
    }

    // ---------------------------------------------------------------- data types

    private void daily(String type, LocalDate a, LocalDate b, Map<LocalDate, DayRecord> days,
                       BiConsumer<DayRecord, JsonNode> apply) throws IOException, InterruptedException {
        String field = camel(type), snake = type.replace('-', '_');
        String filter = "%s.date >= \"%s\" AND %s.date < \"%s\"".formatted(snake, a, snake, b.plusDays(1));
        int n = 0;
        for (JsonNode dp : api.listAll(type, filter, 1000)) {
            JsonNode v = dp.path(field);
            LocalDate date = Json.date(v.path("date"));
            DayRecord day = date == null ? null : days.get(date);
            if (day != null) {
                apply.accept(day, v);
                n++;
            }
        }
        log.accept("  %-24s %d day(s)".formatted(type, n));
    }

    private void sleep(LocalDate a, LocalDate b, Map<LocalDate, DayRecord> days) throws IOException, InterruptedException {
        // Sleep can only be filtered on its end time. A night belongs to the day you wake up.
        String filter = "sleep.interval.civil_end_time >= \"%sT00:00:00\" AND sleep.interval.civil_end_time < \"%sT00:00:00\""
                .formatted(a, b.plusDays(1));
        int n = 0;
        for (JsonNode dp : api.listAll("sleep", filter, 25)) {
            JsonNode s = dp.path("sleep");
            JsonNode iv = s.path("interval");
            LocalDateTime start = localStart(iv), end = localEnd(iv);
            DayRecord day = days.get(end.toLocalDate());
            if (day == null) continue;
            JsonNode sum = s.path("summary");
            JsonNode meta = s.path("metadata");
            Map<String, Integer> stages = new LinkedHashMap<>();
            if (sum.path("stagesSummary").isArray()) {
                for (JsonNode st : sum.path("stagesSummary")) {
                    stages.merge(st.path("type").asText(), intOf(st, "minutes"), Integer::sum);
                }
            } else {
                for (JsonNode st : s.path("stages")) {
                    long mins = Duration.between(Instant.parse(st.path("startTime").asText()),
                            Instant.parse(st.path("endTime").asText())).toMinutes();
                    stages.merge(st.path("type").asText(), (int) mins, Integer::sum);
                }
            }
            int inPeriod = intOf(sum, "minutesInSleepPeriod");
            if (inPeriod == 0) inPeriod = (int) Duration.between(start, end).toMinutes();
            boolean nap = meta.path("nap").asBoolean(s.path("nap").asBoolean(false));
            boolean main = meta.path("mainSleep").asBoolean(s.path("mainSleep").asBoolean(!nap));
            day.sleep.add(new SleepSession(start, end, main, nap, inPeriod,
                    intOf(sum, "minutesAsleep"), intOf(sum, "minutesAwake"), intOf(sum, "minutesToFallAsleep"), stages));
            n++;
        }
        days.values().forEach(d -> d.sleep.sort(Comparator.comparing(SleepSession::start)));
        log.accept("  %-24s %d session(s)".formatted("sleep", n));
    }

    private void workouts(LocalDate a, LocalDate b, Map<LocalDate, DayRecord> days) throws IOException, InterruptedException {
        String filter = "exercise.interval.civil_start_time >= \"%s\" AND exercise.interval.civil_start_time < \"%s\""
                .formatted(a, b.plusDays(1));
        int n = 0;
        for (JsonNode dp : api.listAll("exercise", filter, 25)) {
            JsonNode e = dp.path("exercise");
            JsonNode iv = e.path("interval");
            LocalDateTime start = localStart(iv), end = localEnd(iv);
            DayRecord day = days.get(start.toLocalDate());
            if (day == null) continue;
            JsonNode m = e.path("metricsSummary");
            Double hr = Json.num(m, "averageHeartRateBeatsPerMinute");
            Double mm = Json.num(m, "distanceMillimeters");
            Double active = e.hasNonNull("activeDuration") ? Json.duration(e.get("activeDuration").asText()).toSeconds() / 60.0 : null;
            day.workouts.add(new Workout(start, end, e.path("exerciseType").asText("OTHER"),
                    e.path("displayName").asText(null), hr == null ? null : (int) Math.round(hr),
                    Json.num(m, "caloriesKcal"), mm == null ? null : mm / 1000.0, active));
            n++;
        }
        days.values().forEach(d -> d.workouts.sort(Comparator.comparing(Workout::start)));
        log.accept("  %-24s %d workout(s)".formatted("exercise", n));
    }

    private void steps(LocalDate a, LocalDate b, Map<LocalDate, DayRecord> days) throws IOException, InterruptedException {
        String filter = "steps.interval.civil_start_time >= \"%s\" AND steps.interval.civil_start_time < \"%s\""
                .formatted(a, b.plusDays(1));
        Map<LocalDate, Long> totals = new TreeMap<>();
        for (JsonNode dp : api.listAll("steps", filter, 10000)) {
            JsonNode s = dp.path("steps");
            Double c = Json.num(s, "count");
            if (c != null) totals.merge(localStart(s.path("interval")).toLocalDate(), c.longValue(), Long::sum);
        }
        totals.forEach((d, c) -> {
            DayRecord day = days.get(d);
            if (day != null) day.steps = c;
        });
        log.accept("  %-24s %d day(s)".formatted("steps", totals.size()));
    }

    /** Heart rate, one day at a time (samples are dense), averaged into 1-minute buckets. */
    private void heartRate(DayRecord day) throws IOException, InterruptedException {
        String filter = "heart_rate.sample_time.civil_time >= \"%sT00:00:00\" AND heart_rate.sample_time.civil_time < \"%sT00:00:00\""
                .formatted(day.date, day.date.plusDays(1));
        int[] sum = new int[1440], count = new int[1440], max = new int[1440];
        int samples = 0;
        int[] samplesSeen = {0};
        api.forEach("heart-rate", filter, 10000, dp -> {
            JsonNode h = dp.path("heartRate");
            Double bpm = Json.num(h, "beatsPerMinute");
            if (bpm == null) return;
            LocalDateTime t = localSample(h.path("sampleTime"));
            if (!t.toLocalDate().equals(day.date)) return;
            int minute = t.getHour() * 60 + t.getMinute();
            int b = (int) Math.round(bpm);
            sum[minute] += b;
            count[minute]++;
            max[minute] = Math.max(max[minute], b);
            samplesSeen[0]++;
        });
        samples = samplesSeen[0];
        for (int i = 0; i < 1440; i++) day.hrByMinute[i] = count[i] == 0 ? 0 : Math.round((float) sum[i] / count[i]);
        day.hrMaxByMinute = max;
        log.accept("  %-24s %d samples, %d minutes covered".formatted("heart-rate " + day.date, samples, day.heartRateMinutes()));
    }

    // ---------------------------------------------------------------- helpers

    private interface Step {
        void run() throws IOException, InterruptedException;
    }

    /** One data type failing (not granted, not supported by the device) must not sink the whole sync. */
    private int attempts, failures;
    private String lastError;

    private void step(String what, Step s) throws IOException, InterruptedException {
        attempts++;
        try {
            s.run();
        } catch (AuthException e) {
            throw e;
        } catch (HealthApiClient.ApiException e) {
            if (e.status == 401) throw new AuthException(firstLine(e.getMessage()));
            failures++;
            lastError = firstLine(e.getMessage());
            log.accept("  ! skipped " + what + ": " + firstLine(e.getMessage()) + " (HTTP " + e.status + ")");
        } catch (IOException e) {
            failures++;
            lastError = e.getMessage();
            log.accept("  ! skipped " + what + ": " + e.getMessage());
        }
    }

    private static String firstLine(String s) {
        int i = s.indexOf('\n');
        return i < 0 ? s : s.substring(0, i);
    }

    static String camel(String kebab) {
        StringBuilder sb = new StringBuilder();
        boolean up = false;
        for (char c : kebab.toCharArray()) {
            if (c == '-') up = true;
            else {
                sb.append(up ? Character.toUpperCase(c) : c);
                up = false;
            }
        }
        return sb.toString();
    }

    private static int intOf(JsonNode n, String f) {
        Double d = Json.num(n, f);
        return d == null ? 0 : (int) Math.round(d);
    }

    static LocalDateTime localStart(JsonNode iv) {
        LocalDateTime civil = civil(iv.path("civilStartTime"));
        return civil != null ? civil : Json.local(iv.path("startTime").asText(), iv.path("startUtcOffset").asText("0s"));
    }

    static LocalDateTime localEnd(JsonNode iv) {
        LocalDateTime civil = civil(iv.path("civilEndTime"));
        return civil != null ? civil : Json.local(iv.path("endTime").asText(), iv.path("endUtcOffset").asText("0s"));
    }

    static LocalDateTime localSample(JsonNode st) {
        LocalDateTime civil = civil(st.path("civilTime"));
        return civil != null ? civil : Json.local(st.path("physicalTime").asText(), st.path("utcOffset").asText("0s"));
    }

    /** CivilDateTime: {"date":{"year":..,"month":..,"day":..},"time":{"hours":..,"minutes":..,"seconds":..}}. */
    static LocalDateTime civil(JsonNode c) {
        LocalDate d = Json.date(c.path("date"));
        if (d == null) return null;
        JsonNode t = c.path("time");
        return d.atTime(t.path("hours").asInt(0), t.path("minutes").asInt(0), t.path("seconds").asInt(0));
    }
}
