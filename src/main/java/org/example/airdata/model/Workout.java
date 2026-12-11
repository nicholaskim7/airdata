package org.example.airdata.model;

import java.time.LocalDateTime;

/** One exercise session, in local time. Fields the API left out are null. */
public record Workout(
        LocalDateTime start,
        LocalDateTime end,
        String exerciseType,
        String displayName,
        Integer averageHeartRate,
        Double calories,
        Double distanceMeters,
        Double activeMinutes) {
}
