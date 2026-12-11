package org.example.airdata.server;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.javalin.Javalin;
import io.javalin.http.Context;
import io.javalin.http.HttpStatus;
import org.example.airdata.Json;
import org.example.airdata.metrics.DayMetrics;
import org.example.airdata.metrics.MetricsEngine;
import org.example.airdata.metrics.Profile;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The hosted, multi-user airdata: Google sign-in, per-user background sync, and the dashboard.
 * Every /api route answers only for the signed-in user.
 */
public final class WebServer {

    private static final String SESSION_COOKIE = "airdata_sid";
    private static final Duration SESSION_TTL = Duration.ofDays(30);
    private static final String STATE_COOKIE = "airdata_oauth";

    private final ServerConfig config;
    private final Database db;
    private final Crypto crypto;
    private final GoogleAuth google;
    private final SyncService sync;
    private final Map<String, byte[]> staticCache = new ConcurrentHashMap<>();

    public WebServer(ServerConfig config) throws Exception {
        this.config = config;
        this.db = config.databaseUrl.isEmpty() ? new Database(config.dataDir) : new Database(config.databaseUrl);
        this.crypto = new Crypto(config.encryptionKey);
        this.google = new GoogleAuth(config);
        this.sync = new SyncService(db, google, crypto);
    }

    public static void main(String[] args) throws Exception {
        new WebServer(ServerConfig.fromEnv()).start();
    }

    public void start() {
        Javalin app = Javalin.create(cfg -> {
            cfg.showJavalinBanner = false;
            cfg.http.maxRequestSize = 64 * 1024L;
        });

        app.before(ctx -> {
            ctx.header("X-Content-Type-Options", "nosniff");
            ctx.header("Referrer-Policy", "same-origin");
            ctx.header("X-Frame-Options", "DENY");
            ctx.header("Permissions-Policy", "camera=(), microphone=(), geolocation=()");
            if (config.secureCookies()) ctx.header("Strict-Transport-Security", "max-age=31536000");
            // Requests that change state must come from our own page (custom header can't be sent cross-site without CORS).
            String m = ctx.method().name();
            if (ctx.path().startsWith("/api/") && !m.equals("GET") && !"1".equals(ctx.header("X-Airdata"))) {
                ctx.status(HttpStatus.FORBIDDEN).result("Missing X-Airdata header");
                ctx.skipRemainingHandlers();
            }
        });

        app.get("/healthz", ctx -> ctx.result("ok"));
        app.get("/", ctx -> page(ctx, userId(ctx) == null ? "/web/landing.html" : "/web/index.html"));
        app.get("/privacy", ctx -> page(ctx, "/web/privacy.html"));
        app.get("/manifest.webmanifest", ctx -> resource(ctx, "/web/manifest.webmanifest", "application/manifest+json"));
        app.get("/icon.svg", ctx -> ctx.contentType("image/svg+xml").result(Icons.SVG));
        app.get("/icon-{size}.png", ctx -> {
            int size = switch (ctx.pathParam("size")) {
                case "180" -> 180;
                case "512" -> 512;
                default -> 192;
            };
            ctx.contentType("image/png").header("Cache-Control", "public, max-age=86400")
                    .result(staticCache.computeIfAbsent("icon" + size, k -> Icons.png(size)));
        });

        app.get("/auth/login", this::login);
        app.get("/auth/callback", this::callback);
        app.post("/auth/logout", this::logout);

        app.get("/api/me", this::me);
        app.get("/api/metrics", this::metrics);
        app.put("/api/profile", this::updateProfile);
        app.post("/api/sync", ctx -> {
            long uid = requireUser(ctx);
            sync.requestSync(uid);
            ctx.status(HttpStatus.ACCEPTED).result("{}").contentType("application/json");
        });
        app.delete("/api/account", this::deleteAccount);
        app.post("/internal/sync-all", ctx -> {
            String auth = ctx.header("Authorization");
            if (config.cronSecret.isEmpty() || auth == null || !java.security.MessageDigest.isEqual(
                    auth.getBytes(StandardCharsets.UTF_8), ("Bearer " + config.cronSecret).getBytes(StandardCharsets.UTF_8))) {
                ctx.status(HttpStatus.UNAUTHORIZED).result("unauthorized");
                return;
            }
            ctx.contentType("application/json").result("{\"queued\":" + sync.syncAllStale() + "}");
        });

        app.exception(Unauthorized.class, (e, ctx) -> ctx.status(HttpStatus.UNAUTHORIZED).result("Not signed in"));
        app.exception(IllegalArgumentException.class, (e, ctx) -> ctx.status(HttpStatus.BAD_REQUEST).result(e.getMessage()));
        app.exception(Exception.class, (e, ctx) -> {
            System.err.println("Request " + ctx.path() + " failed: " + e);
            ctx.status(HttpStatus.INTERNAL_SERVER_ERROR).result("Something went wrong");
        });

        sync.start(config.syncIntervalMinutes);
        app.start(config.port);
        System.out.println("airdata web on port " + config.port + ", public URL " + config.baseUrl
                + ", storage " + (config.databaseUrl.isEmpty() ? "SQLite" : "Postgres")
                + ", sync " + (config.syncIntervalMinutes > 0 ? "every " + config.syncIntervalMinutes + " min" : "on request")
                + (config.cronSecret.isEmpty() ? "" : " + /internal/sync-all")
                + (config.allowedEmails.isEmpty() ? " (open sign-up)" : " (allowed: " + config.allowedEmails.size() + " email(s))"));
    }

    // ---------------------------------------------------------------- auth

    private void login(Context ctx) {
        String state = Crypto.randomToken(24);
        String verifier = Crypto.randomToken(48);
        // The browser's time zone rides along so the very first sync knows what "today" is.
        String tz = ctx.queryParam("tz");
        String tzPart = tz != null && validZone(tz)
                ? java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(tz.getBytes(StandardCharsets.UTF_8)) : "";
        setCookie(ctx, STATE_COOKIE, state + "." + verifier + "." + tzPart, "/auth", Duration.ofMinutes(10));
        ctx.redirect(google.authorizationUrl(state, Crypto.pkceChallenge(verifier)));
    }

    private void callback(Context ctx) throws Exception {
        String saved = ctx.cookie(STATE_COOKIE);
        clearCookie(ctx, STATE_COOKIE, "/auth");
        String state = ctx.queryParam("state"), code = ctx.queryParam("code");
        if (ctx.queryParam("error") != null) {
            message(ctx, 400, "Sign-in was cancelled", "Google said: " + ctx.queryParam("error"));
            return;
        }
        if (saved == null || state == null || code == null || !saved.startsWith(state + ".")) {
            message(ctx, 400, "Sign-in expired", "Please try again.");
            return;
        }
        String[] parts = saved.substring(state.length() + 1).split("\\.", -1);
        String verifier = parts[0];
        String tz = null;
        if (parts.length > 1 && !parts[1].isEmpty()) {
            try {
                tz = new String(java.util.Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8);
            } catch (IllegalArgumentException ignored) {
                // malformed: fall back to the stored zone
            }
        }
        JsonNode tokens = google.exchangeCode(code, verifier);
        GoogleAuth.Identity id = GoogleAuth.identity(tokens.path("id_token").asText());
        if (!id.emailVerified() || !config.emailAllowed(id.email())) {
            String refresh = tokens.path("refresh_token").asText(null);
            if (refresh != null) google.revoke(refresh);
            message(ctx, 403, "Not invited yet", "airdata is invite-only for now. " + escape(id.email()) + " isn't on the list.");
            return;
        }
        String scopes = tokens.path("scope").asText("");
        if (!scopes.contains("googlehealth.")) {
            message(ctx, 400, "Health access not granted",
                    "airdata needs read access to your Google Health data. Sign in again and tick all the boxes.");
            return;
        }
        String refresh = tokens.path("refresh_token").asText(null);
        Database.User user = db.upsertUser(id.sub(), id.email(), refresh == null ? null : crypto.encrypt(refresh));
        sync.forgetUser(user.id());

        String session = Crypto.randomToken(32);
        db.createSession(Crypto.sha256(session), user.id(), Instant.now().plus(SESSION_TTL));
        setCookie(ctx, SESSION_COOKIE, session, "/", SESSION_TTL);
        if (tz != null && validZone(tz) && !tz.equals(user.timezone())) db.updateTimezone(user.id(), tz);
        sync.requestSync(user.id());
        ctx.redirect("/");
    }

    private void logout(Context ctx) throws Exception {
        String sid = ctx.cookie(SESSION_COOKIE);
        if (sid != null) db.deleteSession(Crypto.sha256(sid));
        clearCookie(ctx, SESSION_COOKIE, "/");
        ctx.redirect("/");
    }

    // ---------------------------------------------------------------- api

    private void me(Context ctx) throws Exception {
        Database.User u = db.user(requireUser(ctx));
        ObjectNode o = Json.MAPPER.createObjectNode();
        o.put("email", u.email());
        o.put("timezone", u.timezone());
        o.set("profile", Json.MAPPER.valueToTree(u.profile()));
        o.put("estimatedMaxHeartRate", (int) Math.round(208 - 0.7 * u.profile().age()));
        o.put("lastSyncAt", u.lastSyncAt() == null ? null : u.lastSyncAt().toString());
        o.put("lastSyncError", u.lastSyncError());
        o.put("needsReauth", u.needsReauth());
        o.put("syncing", sync.isSyncing(u.id()));
        int[] p = sync.progress(u.id());
        if (p != null) o.putObject("syncProgress").put("done", p[0]).put("total", p[1]);
        json(ctx, o);
    }

    private void metrics(Context ctx) throws Exception {
        long uid = requireUser(ctx);
        Database.User u = db.user(uid);
        String tz = ctx.queryParam("tz");
        if (tz != null && !tz.equals(u.timezone()) && validZone(tz)) {
            db.updateTimezone(uid, tz);
            u = db.user(uid);
        }
        sync.requestSyncIfStale(uid); // opening the app pulls fresh data
        int days = 30;
        String d = ctx.queryParam("days");
        if (d != null) days = Math.max(1, Math.min(365, Integer.parseInt(d)));
        java.time.LocalDate today = java.time.LocalDate.now(SyncService.zone(u.timezone()));
        List<DayMetrics> all = new MetricsEngine(u.profile()).compute(db.days(uid).all()).stream()
                .filter(m -> !m.date().isAfter(today)) // never show "tomorrow" (e.g. a day created before the zone was known)
                .toList();
        ObjectNode body = Json.MAPPER.createObjectNode();
        body.put("demo", false);
        body.put("lastSync", u.lastSyncAt() == null ? null : u.lastSyncAt().toString());
        body.put("syncing", sync.isSyncing(uid));
        body.set("days", Json.MAPPER.valueToTree(all.subList(Math.max(0, all.size() - days), all.size())));
        json(ctx, body);
    }

    private void updateProfile(Context ctx) throws Exception {
        long uid = requireUser(ctx);
        JsonNode in = Json.MAPPER.readTree(ctx.body());
        int age = in.path("age").asInt(-1);
        int maxHr = in.path("maxHeartRate").asInt(0);
        String sex = in.path("sex").asText("");
        double need = in.path("sleepNeedHours").asDouble(-1);
        if (age < 10 || age > 100) throw new IllegalArgumentException("Age must be between 10 and 100");
        if (maxHr != 0 && (maxHr < 120 || maxHr > 230)) throw new IllegalArgumentException("Max heart rate must be 120-230, or empty");
        if (!sex.equals("male") && !sex.equals("female")) throw new IllegalArgumentException("Sex must be male or female");
        if (need < 5 || need > 11) throw new IllegalArgumentException("Sleep need must be 5-11 hours");
        db.updateProfile(uid, new Profile(age, maxHr, sex, need));
        me(ctx);
    }

    private void deleteAccount(Context ctx) throws Exception {
        long uid = requireUser(ctx);
        try {
            byte[] enc = db.refreshToken(uid);
            if (enc != null) google.revoke(crypto.decrypt(enc));
        } catch (Exception e) {
            // Revoking is best effort; deleting the data must always happen.
        }
        db.deleteUser(uid);
        sync.forgetUser(uid);
        clearCookie(ctx, SESSION_COOKIE, "/");
        ctx.status(HttpStatus.NO_CONTENT);
    }

    // ---------------------------------------------------------------- helpers

    private Long userId(Context ctx) throws Exception {
        String sid = ctx.cookie(SESSION_COOKIE);
        return sid == null ? null : db.sessionUser(Crypto.sha256(sid));
    }

    private long requireUser(Context ctx) throws Exception {
        Long id = userId(ctx);
        if (id == null) throw new Unauthorized();
        return id;
    }

    private static final class Unauthorized extends RuntimeException {}

    private void setCookie(Context ctx, String name, String value, String path, Duration ttl) {
        ctx.res().addHeader("Set-Cookie", name + "=" + value + "; Path=" + path + "; Max-Age=" + ttl.toSeconds()
                + "; HttpOnly; SameSite=Lax" + (config.secureCookies() ? "; Secure" : ""));
    }

    private void clearCookie(Context ctx, String name, String path) {
        ctx.res().addHeader("Set-Cookie", name + "=; Path=" + path + "; Max-Age=0; HttpOnly; SameSite=Lax"
                + (config.secureCookies() ? "; Secure" : ""));
    }

    private void page(Context ctx, String resource) throws IOException {
        ctx.header("Cache-Control", "no-store");
        resource(ctx, resource, "text/html; charset=utf-8");
    }

    private void resource(Context ctx, String path, String type) throws IOException {
        byte[] body = staticCache.get(path);
        if (body == null) {
            try (InputStream in = WebServer.class.getResourceAsStream(path)) {
                if (in == null) {
                    ctx.status(HttpStatus.NOT_FOUND);
                    return;
                }
                body = in.readAllBytes();
            }
            staticCache.put(path, body);
        }
        ctx.contentType(type).result(body);
    }

    private static void message(Context ctx, int status, String title, String detail) {
        ctx.status(status).contentType("text/html; charset=utf-8").result(("""
                <!DOCTYPE html><html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1">
                <title>airdata</title><style>body{font:15px/1.5 system-ui,sans-serif;max-width:440px;margin:15vh auto;padding:0 20px;color:#191919}
                a{color:#257de0}@media(prefers-color-scheme:dark){body{background:#101010;color:#efefef}a{color:#6aabf1}}</style></head>
                <body><h2>%s</h2><p>%s</p><p><a href="/">Back</a></p></body></html>""").formatted(escape(title), detail)
                .getBytes(StandardCharsets.UTF_8));
    }

    private static void json(Context ctx, Object o) throws IOException {
        ctx.header("Cache-Control", "no-store");
        ctx.contentType("application/json").result(Json.MAPPER.writeValueAsBytes(o));
    }

    private static boolean validZone(String tz) {
        try {
            ZoneId.of(tz);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private static String escape(String s) {
        return s == null ? "" : s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }
}
