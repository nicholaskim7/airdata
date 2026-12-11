package org.example.airdata.api;

import com.fasterxml.jackson.databind.JsonNode;
import org.example.airdata.Json;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.*;

class SyncerParsingTest {

    @Test
    void intervalFallsBackToInstantPlusOffset() throws Exception {
        JsonNode iv = Json.MAPPER.readTree("""
                {"startTime":"2026-04-20T22:30:00Z","startUtcOffset":"-14400s","endTime":"2026-04-21T06:30:00Z","endUtcOffset":"-14400s"}""");
        assertEquals(LocalDateTime.of(2026, 4, 20, 18, 30), Syncer.localStart(iv));
        assertEquals(LocalDateTime.of(2026, 4, 21, 2, 30), Syncer.localEnd(iv));
    }

    @Test
    void civilTimeWinsWhenPresent() throws Exception {
        JsonNode st = Json.MAPPER.readTree("""
                {"physicalTime":"2026-04-20T08:00:00Z","utcOffset":"0s","civilTime":{"date":{"year":2026,"month":4,"day":20},"time":{"hours":9,"minutes":15}}}""");
        assertEquals(LocalDateTime.of(2026, 4, 20, 9, 15), Syncer.localSample(st));
    }

    @Test
    void int64StringsParse() throws Exception {
        JsonNode hr = Json.MAPPER.readTree("{\"beatsPerMinute\":\"72\",\"x\":3.5}");
        assertEquals(72.0, Json.num(hr, "beatsPerMinute"));
        assertEquals(3.5, Json.num(hr, "x"));
        assertNull(Json.num(hr, "missing"));
    }

    @Test
    void camelCaseFieldNames() {
        assertEquals("dailyHeartRateVariability", Syncer.camel("daily-heart-rate-variability"));
        assertEquals("heartRate", Syncer.camel("heart-rate"));
    }
}
