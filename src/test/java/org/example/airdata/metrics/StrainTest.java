package org.example.airdata.metrics;

import org.junit.jupiter.api.Test;

import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;

class StrainTest {

    @Test
    void restingDayHasNearZeroStrain() {
        int[] hr = new int[1440];
        Arrays.fill(hr, 62);
        Strain.Result r = Strain.compute(hr, null, 0, 1440, 58, 187, false);
        assertEquals(0, r.trimp(), 1e-9, "minutes below the HRR floor add nothing");
        assertEquals(0, r.strain(), 1e-9);
    }

    @Test
    void hardHourIsAroundFifteen() {
        int[] hr = new int[1440];
        Arrays.fill(hr, 60);
        // 60 minutes at 75% of heart-rate reserve
        int hard = (int) Math.round(60 + 0.75 * (190 - 60));
        Arrays.fill(hr, 600, 660, hard);
        Strain.Result r = Strain.compute(hr, null, 0, 1440, 60, 190, false);
        assertTrue(r.strain() > 14 && r.strain() < 17, "strain was " + r.strain());
        assertEquals(60, Arrays.stream(r.zoneMinutes()).sum());
        assertEquals(hard, r.peakHr());
    }

    @Test
    void strainIsCappedAt21AndMonotonic() {
        assertEquals(21.0, Strain.toStrain(10_000), 1e-9);
        assertTrue(Strain.toStrain(50) < Strain.toStrain(100));
        assertEquals(0, Strain.toStrain(0), 1e-9);
    }

    @Test
    void missingMinutesAreIgnored() {
        int[] hr = new int[1440]; // all zero = no readings
        Strain.Result r = Strain.compute(hr, null, 0, 1440, 60, 190, false);
        assertEquals(0, r.peakHr());
        assertEquals(0, r.strain(), 1e-9);
    }

    @Test
    void peakUsesHighestSingleReadingNotMinuteAverage() {
        int[] avg = new int[1440], max = new int[1440];
        avg[700] = 147;
        max[700] = 164; // a short spike inside the minute
        Strain.Result r = Strain.compute(avg, max, 0, 1440, 55, 187, false);
        assertEquals(164, r.peakHr());
    }
}
