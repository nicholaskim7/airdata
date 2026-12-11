package org.example.airdata.metrics;

/**
 * Strain from minute heart rate: Banister TRIMP summed over minutes above a heart-rate-reserve floor,
 * mapped onto Whoop's logarithmic 0-21 scale.
 */
public final class Strain {

    public record Result(double trimp, double strain, int[] zoneMinutes, int peakHr) {}

    private Strain() {}

    /**
     * @param hrByMinute    average heart rate per minute (drives TRIMP and zones); 0 = no reading
     * @param hrMaxByMinute highest single reading per minute (drives peak HR); null = use the averages
     * @param from       first minute (inclusive)
     * @param to         last minute (exclusive)
     */
    public static Result compute(int[] hrByMinute, int[] hrMaxByMinute, int from, int to, double restingHr, int maxHr, boolean female) {
        double a = female ? 0.86 : 0.64, b = female ? 1.67 : 1.92;
        double reserve = Math.max(1, maxHr - restingHr);
        double trimp = 0;
        int[] zones = new int[5];
        int peak = 0;
        for (int i = Math.max(0, from); i < Math.min(hrByMinute.length, to); i++) {
            int hr = hrByMinute[i];
            if (hr <= 0) continue;
            peak = Math.max(peak, hrMaxByMinute != null && hrMaxByMinute[i] > 0 ? hrMaxByMinute[i] : hr);
            double pctMax = (double) hr / maxHr;
            if (pctMax >= 0.5) zones[Math.min(4, (int) ((pctMax - 0.5) * 10))]++;
            double hrr = Math.min(1.0, (hr - restingHr) / reserve);
            if (hrr >= MetricsEngine.TRIMP_HRR_FLOOR) trimp += hrr * a * Math.exp(b * hrr);
        }
        return new Result(trimp, toStrain(trimp), zones, peak);
    }

    /** 21 * ln(1 + TRIMP) / ln(1 + TRIMP_AT_21), capped at 21. */
    public static double toStrain(double trimp) {
        return Math.min(21.0, 21.0 * Math.log1p(trimp) / Math.log1p(MetricsEngine.TRIMP_AT_21));
    }
}
