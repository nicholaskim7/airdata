package org.example.airdata.server;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.Base64;
import java.util.Set;
import java.util.stream.Collectors;

/** Hosted-app settings, all from environment variables. */
public final class ServerConfig {

    public final String clientId;
    public final String clientSecret;
    /** Public origin, e.g. https://airdata.onrender.com (no trailing slash). */
    public final String baseUrl;
    public final Path dataDir;
    public final byte[] encryptionKey;
    /** Lower-case emails allowed to sign in. Empty = anyone (only once the Google app is verified). */
    public final Set<String> allowedEmails;
    public final int port;
    /** Postgres URL (e.g. from Neon). Empty = SQLite file in dataDir. */
    public final String databaseUrl;
    /** Shared secret for POST /internal/sync-all, called by an external scheduler. Empty = endpoint disabled. */
    public final String cronSecret;
    /** Built-in background sync interval; 0 disables it (when an external scheduler wakes the app instead). */
    public final int syncIntervalMinutes;

    private ServerConfig() {
        clientId = require("GOOGLE_CLIENT_ID");
        clientSecret = require("GOOGLE_CLIENT_SECRET");
        baseUrl = require("BASE_URL").replaceAll("/+$", "");
        dataDir = Path.of(env("DATA_DIR", "./data"));
        encryptionKey = Base64.getDecoder().decode(require("ENCRYPTION_KEY"));
        if (encryptionKey.length != 32) {
            throw new IllegalStateException("ENCRYPTION_KEY must be 32 random bytes, base64-encoded (openssl rand -base64 32)");
        }
        allowedEmails = Arrays.stream(env("ALLOWED_EMAILS", "").split(","))
                .map(String::trim).map(String::toLowerCase).filter(s -> !s.isEmpty())
                .collect(Collectors.toUnmodifiableSet());
        port = Integer.parseInt(env("PORT", "8080"));
        databaseUrl = env("DATABASE_URL", "");
        cronSecret = env("CRON_SECRET", "");
        if (!cronSecret.isEmpty() && cronSecret.length() < 24) {
            throw new IllegalStateException("CRON_SECRET must be at least 24 characters (openssl rand -hex 24)");
        }
        syncIntervalMinutes = Integer.parseInt(env("SYNC_INTERVAL_MINUTES", "15"));
    }

    public static ServerConfig fromEnv() {
        return new ServerConfig();
    }

    public boolean secureCookies() {
        return baseUrl.startsWith("https://");
    }

    public String redirectUri() {
        return baseUrl + "/auth/callback";
    }

    public boolean emailAllowed(String email) {
        return allowedEmails.isEmpty() || (email != null && allowedEmails.contains(email.toLowerCase()));
    }

    private static String env(String k, String def) {
        String v = System.getenv(k);
        return v == null || v.isBlank() ? def : v.trim();
    }

    private static String require(String k) {
        String v = System.getenv(k);
        if (v == null || v.isBlank()) throw new IllegalStateException("Missing environment variable " + k + ". See README.md, \"Hosting\".");
        return v.trim();
    }
}
