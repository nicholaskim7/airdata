package org.example.airdata.metrics;

/** Per-person settings the metrics depend on. */
public record Profile(int age, int maxHeartRate, String sex, double sleepNeedHours) {

    public static final Profile DEFAULT = new Profile(30, 0, "male", 8.0);

    /** Max heart rate: the given value, else the Tanaka estimate 208 - 0.7 * age. */
    public int effectiveMaxHeartRate() {
        return maxHeartRate > 0 ? maxHeartRate : (int) Math.round(208 - 0.7 * age);
    }

    public boolean female() {
        return sex != null && sex.toLowerCase().startsWith("f");
    }
}
