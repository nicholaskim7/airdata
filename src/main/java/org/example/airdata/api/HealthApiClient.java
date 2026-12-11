package org.example.airdata.api;

import com.fasterxml.jackson.databind.JsonNode;
import org.example.airdata.Json;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * Thin client for {@code GET https://health.googleapis.com/v4/users/me/dataTypes/{type}/dataPoints}.
 * Follows nextPageToken and retries rate limits and server errors.
 */
public final class HealthApiClient {

    private static final String BASE = "https://health.googleapis.com/v4/users/me/dataTypes/";

    private final TokenProvider auth;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(20)).build();

    public HealthApiClient(TokenProvider auth) {
        this.auth = auth;
    }

    /**
     * Every data point of one type that matches an AIP-160 filter.
     *
     * @param dataType kebab-case type id, e.g. {@code heart-rate}
     * @param filter   e.g. {@code heart_rate.sample_time.civil_time >= "2026-12-01T00:00:00"} (snake_case type)
     * @param pageSize max 10000; sleep and exercise cap at 25
     */
    public List<JsonNode> listAll(String dataType, String filter, int pageSize) throws IOException, InterruptedException {
        List<JsonNode> out = new ArrayList<>();
        forEach(dataType, filter, pageSize, out::add);
        return out;
    }

    /** Like {@link #listAll} but hands over one data point at a time, so only one page is in memory. */
    public void forEach(String dataType, String filter, int pageSize, java.util.function.Consumer<JsonNode> each)
            throws IOException, InterruptedException {
        String pageToken = null;
        do {
            StringBuilder url = new StringBuilder(BASE).append(dataType).append("/dataPoints?pageSize=").append(pageSize);
            if (filter != null) url.append("&filter=").append(enc(filter));
            if (pageToken != null) url.append("&pageToken=").append(enc(pageToken));
            JsonNode page = get(url.toString());
            page.path("dataPoints").forEach(each);
            pageToken = page.path("nextPageToken").asText("");
            if (pageToken.isEmpty()) pageToken = null;
        } while (pageToken != null);
    }

    public JsonNode get(String url) throws IOException, InterruptedException {
        long backoffMs = 1000;
        for (int attempt = 1; ; attempt++) {
            HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                    .header("Authorization", "Bearer " + auth.accessToken())
                    .header("Accept", "application/json")
                    .timeout(Duration.ofSeconds(60))
                    .GET().build();
            HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
            int code = resp.statusCode();
            if (code == 200) return Json.MAPPER.readTree(resp.body());
            boolean retryable = code == 429 || code >= 500;
            if (!retryable || attempt >= 5) {
                throw new ApiException(code, url, resp.body());
            }
            Thread.sleep(backoffMs);
            backoffMs *= 2;
        }
    }

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8).replace("+", "%20");
    }

    public static final class ApiException extends IOException {
        public final int status;

        ApiException(int status, String url, String body) {
            super("Google Health API returned " + status + " for " + url.replaceAll("pageToken=[^&]+", "pageToken=…")
                    + "\n" + body + hint(status));
            this.status = status;
        }

        private static String hint(int status) {
            return switch (status) {
                case 401 -> "\nHint: token rejected. Run: airdata login";
                case 403 -> "\nHint: check that the Google Health API is enabled for your Cloud project and that you granted all scopes.";
                default -> "";
            };
        }
    }
}
