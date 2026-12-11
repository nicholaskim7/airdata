package org.example.airdata;

import org.example.airdata.metrics.Profile;

import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

/**
 * Settings, read from {@code ~/.airdata/config.properties} and overridable by environment
 * variables (AIRDATA_CLIENT_ID, AIRDATA_CLIENT_SECRET, ...).
 */
public final class Config {

    public static final Path HOME = Path.of(System.getProperty("user.home"), ".airdata");

    public final String clientId;
    public final String clientSecret;
    public final int redirectPort;
    /** Age in years: used to estimate max heart rate when max.heart.rate is not set. */
    public final int age;
    /** Optional measured max heart rate; 0 means estimate it from age. */
    public final int maxHeartRate;
    /** "male" or "female": picks the Banister TRIMP coefficients. */
    public final String sex;
    /** Baseline nightly sleep need, in hours. */
    public final double sleepNeedHours;

    private Config(Properties p) {
        clientId = get(p, "client.id", "AIRDATA_CLIENT_ID", "");
        clientSecret = get(p, "client.secret", "AIRDATA_CLIENT_SECRET", "");
        redirectPort = Integer.parseInt(get(p, "redirect.port", "AIRDATA_REDIRECT_PORT", "8765"));
        age = Integer.parseInt(get(p, "age", "AIRDATA_AGE", "30"));
        maxHeartRate = Integer.parseInt(get(p, "max.heart.rate", "AIRDATA_MAX_HR", "0"));
        sex = get(p, "sex", "AIRDATA_SEX", "male").toLowerCase();
        sleepNeedHours = Double.parseDouble(get(p, "sleep.need.hours", "AIRDATA_SLEEP_NEED", "8.0"));
    }

    public static Config load() throws IOException {
        Properties p = new Properties();
        Path file = HOME.resolve("config.properties");
        if (Files.exists(file)) {
            try (Reader r = Files.newBufferedReader(file)) {
                p.load(r);
            }
        }
        return new Config(p);
    }

    public Profile profile() {
        return new Profile(age, maxHeartRate, sex, sleepNeedHours);
    }

    public void requireCredentials() {
        if (clientId.isBlank() || clientSecret.isBlank()) {
            throw new IllegalStateException("""
                    Missing OAuth client credentials.
                    Put client.id and client.secret in %s
                    (or set AIRDATA_CLIENT_ID / AIRDATA_CLIENT_SECRET). See README.md for setup."""
                    .formatted(HOME.resolve("config.properties")));
        }
    }

    private static String get(Properties p, String key, String env, String def) {
        String v = System.getenv(env);
        if (v != null && !v.isBlank()) return v.trim();
        return p.getProperty(key, def).trim();
    }
}
