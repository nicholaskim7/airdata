package org.example.airdata.api;

import org.example.airdata.Config;
import org.example.airdata.Json;
import org.example.airdata.model.DayRecord;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.TreeMap;
import java.util.stream.Stream;

/** Local cache of synced days: one JSON file per date under ~/.airdata/days. */
public final class DayStore implements DayRepository {

    private final Path dir;

    public DayStore() {
        this(Config.HOME.resolve("days"));
    }

    public DayStore(Path dir) {
        this.dir = dir;
    }

    @Override
    public DayRecord load(LocalDate date) throws IOException {
        Path f = file(date);
        return Files.exists(f) ? Json.MAPPER.readValue(f.toFile(), DayRecord.class) : null;
    }

    @Override
    public void save(DayRecord day) throws IOException {
        Files.createDirectories(dir);
        Path tmp = dir.resolve(day.date + ".json.tmp");
        Json.MAPPER.writeValue(tmp.toFile(), day);
        Files.move(tmp, file(day.date), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
    }

    /** Every cached day, oldest first. */
    @Override
    public TreeMap<LocalDate, DayRecord> all() throws IOException {
        TreeMap<LocalDate, DayRecord> out = new TreeMap<>();
        if (!Files.isDirectory(dir)) return out;
        try (Stream<Path> files = Files.list(dir)) {
            for (Path f : (Iterable<Path>) files.filter(p -> p.toString().endsWith(".json"))::iterator) {
                DayRecord d = Json.MAPPER.readValue(f.toFile(), DayRecord.class);
                out.put(d.date, d);
            }
        }
        return out;
    }

    private Path file(LocalDate date) {
        return dir.resolve(date + ".json");
    }
}
