package org.example.airdata.api;

import org.example.airdata.model.DayRecord;

import java.io.IOException;
import java.time.LocalDate;
import java.util.TreeMap;

/** Where synced days live: JSON files for the CLI, the database for the web app. */
public interface DayRepository {
    DayRecord load(LocalDate date) throws IOException;

    void save(DayRecord day) throws IOException;

    /** Every stored day, oldest first. */
    TreeMap<LocalDate, DayRecord> all() throws IOException;

    /** The most recent stored day, or null. */
    default LocalDate latest() throws IOException {
        TreeMap<LocalDate, DayRecord> all = all();
        return all.isEmpty() ? null : all.lastKey();
    }
}
