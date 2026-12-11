package org.example.airdata;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;

/** Shared Jackson mapper plus helpers for the Google Health API's JSON conventions. */
public final class Json {

    public static final ObjectMapper MAPPER = new ObjectMapper()
            .registerModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .enable(SerializationFeature.INDENT_OUTPUT);

    private Json() {}

    /** int64 fields arrive as JSON strings ("72"); doubles as numbers. Both parse here. */
    public static Double num(JsonNode n, String field) {
        JsonNode v = n == null ? null : n.get(field);
        if (v == null || v.isNull() || v.isMissingNode()) return null;
        if (v.isNumber()) return v.asDouble();
        try {
            return Double.parseDouble(v.asText());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** Parses a protobuf Duration string such as "-14400s" or "1800.5s". */
    public static Duration duration(String s) {
        if (s == null || s.isBlank()) return Duration.ZERO;
        String t = s.endsWith("s") ? s.substring(0, s.length() - 1) : s;
        return Duration.ofMillis(Math.round(Double.parseDouble(t) * 1000));
    }

    /** A {"year":2026,"month":3,"day":10} Date object. */
    public static LocalDate date(JsonNode d) {
        if (d == null || !d.has("year")) return null;
        return LocalDate.of(d.get("year").asInt(), d.path("month").asInt(1), d.path("day").asInt(1));
    }

    /** Local wall-clock time for an instant plus its UTC offset string. */
    public static LocalDateTime local(String instant, String utcOffset) {
        Instant i = Instant.parse(instant);
        int secs = (int) duration(utcOffset).toSeconds();
        return LocalDateTime.ofInstant(i, ZoneOffset.ofTotalSeconds(secs));
    }
}
