package org.example.airdata.web;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.example.airdata.Json;
import org.example.airdata.api.DayStore;
import org.example.airdata.api.Syncer;
import org.example.airdata.metrics.DayMetrics;
import org.example.airdata.metrics.MetricsEngine;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/** Local-only dashboard: serves the page and the computed metrics as JSON. Binds to 127.0.0.1. */
public final class DashboardServer {

    private final DayStore store;
    private final MetricsEngine engine;
    private final Syncer syncer;
    private final boolean demo;
    private volatile Instant lastSync;

    public DashboardServer(DayStore store, MetricsEngine engine, Syncer syncer, boolean demo) {
        this.store = store;
        this.engine = engine;
        this.syncer = syncer;
        this.demo = demo;
    }

    public void start(int port) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
        server.createContext("/api/metrics", this::metrics);
        server.createContext("/", this::page);
        server.setExecutor(Executors.newFixedThreadPool(4));
        server.start();
        System.out.println("Dashboard: http://localhost:" + port + (demo ? "  (demo data)" : ""));

        if (syncer != null) {
            ScheduledExecutorService sched = Executors.newSingleThreadScheduledExecutor();
            sched.scheduleWithFixedDelay(() -> {
                try {
                    syncer.sync(LocalDate.now().minusDays(1), LocalDate.now(), true);
                    lastSync = Instant.now();
                } catch (Exception e) {
                    System.err.println("Background sync failed: " + e.getMessage());
                }
            }, 0, 15, TimeUnit.MINUTES);
        }
    }

    private void page(HttpExchange ex) throws IOException {
        if (!ex.getRequestURI().getPath().equals("/")) {
            send(ex, 404, "text/plain", "Not found".getBytes(StandardCharsets.UTF_8));
            return;
        }
        try (InputStream in = DashboardServer.class.getResourceAsStream("/web/index.html")) {
            send(ex, 200, "text/html; charset=utf-8", in.readAllBytes());
        }
    }

    private void metrics(HttpExchange ex) throws IOException {
        try {
            int days = 30;
            String q = ex.getRequestURI().getQuery();
            if (q != null && q.startsWith("days=")) days = Math.max(1, Math.min(365, Integer.parseInt(q.substring(5))));
            List<DayMetrics> all = engine.compute(store.all());
            List<DayMetrics> slice = all.subList(Math.max(0, all.size() - days), all.size());
            ObjectNode body = Json.MAPPER.createObjectNode();
            body.put("demo", demo);
            body.put("lastSync", lastSync == null ? null : lastSync.toString());
            body.set("days", Json.MAPPER.valueToTree(slice));
            send(ex, 200, "application/json", Json.MAPPER.writeValueAsBytes(body));
        } catch (Exception e) {
            send(ex, 500, "text/plain", String.valueOf(e.getMessage()).getBytes(StandardCharsets.UTF_8));
        }
    }

    private static void send(HttpExchange ex, int code, String type, byte[] body) throws IOException {
        ex.getResponseHeaders().set("Content-Type", type);
        ex.getResponseHeaders().set("Cache-Control", "no-store");
        ex.sendResponseHeaders(code, body.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(body);
        }
    }
}
