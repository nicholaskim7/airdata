package org.example.airdata.auth;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpServer;
import org.example.airdata.Config;
import org.example.airdata.Json;
import org.example.airdata.api.TokenProvider;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

/**
 * Google OAuth 2.0 for an installed app: loopback redirect + PKCE, refresh tokens stored in
 * {@code ~/.airdata/tokens.json} (owner-only permissions).
 */
public final class OAuth implements TokenProvider {

    private static final String AUTH_URL = "https://accounts.google.com/o/oauth2/v2/auth";
    private static final String TOKEN_URL = "https://oauth2.googleapis.com/token";
    private static final String PREFIX = "https://www.googleapis.com/auth/googlehealth.";

    /** Read-only access to what recovery, strain and sleep need. */
    public static final String SCOPES = String.join(" ",
            PREFIX + "activity_and_fitness.readonly",
            PREFIX + "health_metrics_and_measurements.readonly",
            PREFIX + "sleep.readonly");

    private static final Path TOKEN_FILE = Config.HOME.resolve("tokens.json");

    private final Config config;
    private final HttpClient http = HttpClient.newHttpClient();
    private String accessToken;
    private Instant accessExpiry = Instant.EPOCH;

    public OAuth(Config config) {
        this.config = config;
    }

    /** Opens the consent page, waits for the redirect, and stores the tokens. */
    public void login() throws Exception {
        config.requireCredentials();
        String redirect = "http://127.0.0.1:" + config.redirectPort + "/callback";
        String verifier = randomUrlSafe(64);
        String challenge = Base64.getUrlEncoder().withoutPadding().encodeToString(
                MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII)));
        String state = randomUrlSafe(24);

        Map<String, String> q = new LinkedHashMap<>();
        q.put("client_id", config.clientId);
        q.put("redirect_uri", redirect);
        q.put("response_type", "code");
        q.put("scope", SCOPES);
        q.put("access_type", "offline");
        q.put("prompt", "consent");
        q.put("state", state);
        q.put("code_challenge", challenge);
        q.put("code_challenge_method", "S256");
        String url = AUTH_URL + "?" + form(q);

        CompletableFuture<Map<String, String>> result = new CompletableFuture<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", config.redirectPort), 0);
        server.createContext("/callback", ex -> {
            Map<String, String> params = parseQuery(ex.getRequestURI().getRawQuery());
            boolean ok = params.containsKey("code") && state.equals(params.get("state"));
            byte[] body = (ok
                    ? "<h2>airdata is connected.</h2><p>You can close this tab.</p>"
                    : "<h2>Authorization failed</h2><p>" + escape(params.getOrDefault("error", "state mismatch")) + "</p>")
                    .getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().set("Content-Type", "text/html; charset=utf-8");
            ex.sendResponseHeaders(ok ? 200 : 400, body.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(body);
            }
            result.complete(params);
        });
        server.start();
        try {
            System.out.println("Open this URL in your browser to connect your Google Health account:\n\n  " + url + "\n");
            tryOpenBrowser(url);
            Map<String, String> params = result.get(5, TimeUnit.MINUTES);
            if (!state.equals(params.get("state")) || !params.containsKey("code")) {
                throw new IllegalStateException("Authorization failed: " + params.getOrDefault("error", "state mismatch"));
            }
            Map<String, String> tokenReq = new LinkedHashMap<>();
            tokenReq.put("code", params.get("code"));
            tokenReq.put("client_id", config.clientId);
            tokenReq.put("client_secret", config.clientSecret);
            tokenReq.put("redirect_uri", redirect);
            tokenReq.put("grant_type", "authorization_code");
            tokenReq.put("code_verifier", verifier);
            JsonNode tokens = postToken(tokenReq);
            if (!tokens.hasNonNull("refresh_token")) {
                throw new IllegalStateException("Google returned no refresh token; revoke airdata's access in your Google account and log in again.");
            }
            saveTokens((ObjectNode) tokens);
            System.out.println("Logged in. Tokens saved to " + TOKEN_FILE);
        } finally {
            server.stop(0);
        }
    }

    /** A valid access token, refreshing it with the stored refresh token when needed. */
    @Override
    public synchronized String accessToken() throws IOException, InterruptedException {
        if (accessToken != null && Instant.now().isBefore(accessExpiry.minusSeconds(60))) return accessToken;
        config.requireCredentials();
        if (!Files.exists(TOKEN_FILE)) throw new IllegalStateException("Not logged in. Run: airdata login");
        JsonNode stored = Json.MAPPER.readTree(TOKEN_FILE.toFile());
        Map<String, String> req = new LinkedHashMap<>();
        req.put("client_id", config.clientId);
        req.put("client_secret", config.clientSecret);
        req.put("refresh_token", stored.path("refresh_token").asText());
        req.put("grant_type", "refresh_token");
        JsonNode fresh = postToken(req);
        accessToken = fresh.path("access_token").asText();
        accessExpiry = Instant.now().plusSeconds(fresh.path("expires_in").asLong(3600));
        if (fresh.hasNonNull("refresh_token")) { // rotated
            ObjectNode merged = ((ObjectNode) stored).put("refresh_token", fresh.get("refresh_token").asText());
            saveTokens(merged);
        }
        return accessToken;
    }

    private JsonNode postToken(Map<String, String> fields) throws IOException, InterruptedException {
        HttpRequest req = HttpRequest.newBuilder(URI.create(TOKEN_URL))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form(fields)))
                .build();
        HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
        if (resp.statusCode() != 200) {
            String hint = resp.body().contains("invalid_grant")
                    ? "\nYour refresh token expired or was revoked (tokens of apps in \"Testing\" mode expire after 7 days). Run: airdata login"
                    : "";
            if (!hint.isEmpty()) throw new org.example.airdata.api.AuthException("Token request failed (" + resp.statusCode() + "): " + resp.body() + hint);
            throw new IOException("Token request failed (" + resp.statusCode() + "): " + resp.body());
        }
        return Json.MAPPER.readTree(resp.body());
    }

    private static void saveTokens(ObjectNode tokens) throws IOException {
        Files.createDirectories(Config.HOME);
        ObjectNode keep = Json.MAPPER.createObjectNode();
        keep.put("refresh_token", tokens.path("refresh_token").asText());
        keep.put("scope", tokens.path("scope").asText(SCOPES));
        keep.put("saved_at", Instant.now().toString());
        Path tmp = TOKEN_FILE.resolveSibling("tokens.json.tmp");
        Files.writeString(tmp, Json.MAPPER.writeValueAsString(keep));
        try {
            Files.setPosixFilePermissions(tmp, PosixFilePermissions.fromString("rw-------"));
        } catch (UnsupportedOperationException ignored) {
            // non-POSIX filesystem
        }
        Files.move(tmp, TOKEN_FILE, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
    }

    private static void tryOpenBrowser(String url) {
        try {
            if (java.awt.Desktop.isDesktopSupported() && java.awt.Desktop.getDesktop().isSupported(java.awt.Desktop.Action.BROWSE)) {
                java.awt.Desktop.getDesktop().browse(URI.create(url));
                return;
            }
        } catch (Exception | Error ignored) {
            // headless
        }
        try {
            new ProcessBuilder("xdg-open", url).redirectErrorStream(true).start();
        } catch (IOException ignored) {
            // the URL is printed; the user can open it by hand
        }
    }

    static String form(Map<String, String> fields) {
        return fields.entrySet().stream()
                .map(e -> URLEncoder.encode(e.getKey(), StandardCharsets.UTF_8) + "=" + URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8))
                .collect(Collectors.joining("&"));
    }

    private static Map<String, String> parseQuery(String raw) {
        Map<String, String> m = new HashMap<>();
        if (raw == null) return m;
        for (String part : raw.split("&")) {
            int i = part.indexOf('=');
            if (i > 0) m.put(URLDecoder.decode(part.substring(0, i), StandardCharsets.UTF_8),
                    URLDecoder.decode(part.substring(i + 1), StandardCharsets.UTF_8));
        }
        return m;
    }

    private static String randomUrlSafe(int bytes) {
        byte[] b = new byte[bytes];
        new SecureRandom().nextBytes(b);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }

    private static String escape(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
