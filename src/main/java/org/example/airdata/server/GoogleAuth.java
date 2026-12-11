package org.example.airdata.server;

import com.fasterxml.jackson.databind.JsonNode;
import org.example.airdata.Json;
import org.example.airdata.api.AuthException;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Collectors;

/** Google OAuth 2.0 web-server flow ("Sign in with Google" + Google Health read access in one consent). */
public final class GoogleAuth {

    private static final String AUTH_URL = "https://accounts.google.com/o/oauth2/v2/auth";
    private static final String TOKEN_URL = "https://oauth2.googleapis.com/token";
    private static final String REVOKE_URL = "https://oauth2.googleapis.com/revoke";
    private static final String HEALTH = "https://www.googleapis.com/auth/googlehealth.";

    public static final String SCOPES = String.join(" ",
            "openid", "email",
            HEALTH + "activity_and_fitness.readonly",
            HEALTH + "health_metrics_and_measurements.readonly",
            HEALTH + "sleep.readonly");

    /** Identity from the ID token. */
    public record Identity(String sub, String email, boolean emailVerified) {}

    private final ServerConfig config;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build();

    public GoogleAuth(ServerConfig config) {
        this.config = config;
    }

    public String authorizationUrl(String state, String codeChallenge) {
        Map<String, String> q = new LinkedHashMap<>();
        q.put("client_id", config.clientId);
        q.put("redirect_uri", config.redirectUri());
        q.put("response_type", "code");
        q.put("scope", SCOPES);
        q.put("access_type", "offline");
        q.put("prompt", "consent");
        q.put("include_granted_scopes", "true");
        q.put("state", state);
        q.put("code_challenge", codeChallenge);
        q.put("code_challenge_method", "S256");
        return AUTH_URL + "?" + form(q);
    }

    public JsonNode exchangeCode(String code, String verifier) throws IOException, InterruptedException {
        Map<String, String> f = new LinkedHashMap<>();
        f.put("code", code);
        f.put("client_id", config.clientId);
        f.put("client_secret", config.clientSecret);
        f.put("redirect_uri", config.redirectUri());
        f.put("grant_type", "authorization_code");
        f.put("code_verifier", verifier);
        return post(TOKEN_URL, f);
    }

    public JsonNode refresh(String refreshToken) throws IOException, InterruptedException {
        Map<String, String> f = new LinkedHashMap<>();
        f.put("client_id", config.clientId);
        f.put("client_secret", config.clientSecret);
        f.put("refresh_token", refreshToken);
        f.put("grant_type", "refresh_token");
        return post(TOKEN_URL, f);
    }

    /** Best effort: revokes the grant so Google forgets airdata's access. */
    public void revoke(String token) {
        try {
            HttpRequest req = HttpRequest.newBuilder(URI.create(REVOKE_URL))
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(HttpRequest.BodyPublishers.ofString(form(Map.of("token", token)))).build();
            http.send(req, HttpResponse.BodyHandlers.discarding());
        } catch (Exception ignored) {
            // the user's data is deleted either way
        }
    }

    /**
     * Reads the ID token's claims. Signature checking is skipped on purpose: the token came straight from
     * Google's token endpoint over TLS in exchange for our client secret, which Google documents as sufficient.
     */
    public static Identity identity(String idToken) throws IOException {
        String[] parts = idToken.split("\\.");
        if (parts.length < 2) throw new IOException("Malformed ID token");
        JsonNode claims = Json.MAPPER.readTree(Base64.getUrlDecoder().decode(parts[1]));
        return new Identity(claims.path("sub").asText(), claims.path("email").asText(null),
                claims.path("email_verified").asBoolean(false));
    }

    private JsonNode post(String url, Map<String, String> fields) throws IOException, InterruptedException {
        HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .timeout(Duration.ofSeconds(30))
                .POST(HttpRequest.BodyPublishers.ofString(form(fields))).build();
        HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
        if (resp.statusCode() != 200) {
            if (resp.body().contains("invalid_grant")) throw new AuthException("Google sign-in expired or was revoked");
            throw new IOException("Google token endpoint returned " + resp.statusCode());
        }
        return Json.MAPPER.readTree(resp.body());
    }

    private static String form(Map<String, String> fields) {
        return fields.entrySet().stream()
                .map(e -> URLEncoder.encode(e.getKey(), StandardCharsets.UTF_8) + "=" + URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8))
                .collect(Collectors.joining("&"));
    }
}
