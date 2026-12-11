package org.example.airdata.server;

import com.fasterxml.jackson.databind.JsonNode;
import org.example.airdata.api.AuthException;
import org.example.airdata.api.HealthApiClient;
import org.example.airdata.api.Syncer;
import org.example.airdata.api.TokenProvider;

import java.io.IOException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/** Background sync for every signed-in user: on sign-in, on demand, and every 15 minutes. */
public final class SyncService {

    static final int INITIAL_DAYS = 30;
    /** Automatic syncs skip users synced more recently than this; the ↻ button always syncs. */
    static final java.time.Duration MIN_AUTO_INTERVAL = java.time.Duration.ofMinutes(10);

    private final Database db;
    private final GoogleAuth google;
    private final Crypto crypto;
    private final ExecutorService workers = Executors.newFixedThreadPool(2);
    private final ScheduledExecutorService ticker = Executors.newSingleThreadScheduledExecutor();
    private final Set<Long> running = ConcurrentHashMap.newKeySet();
    private final Map<Long, CachedToken> tokens = new ConcurrentHashMap<>();
    private final Map<Long, int[]> progress = new ConcurrentHashMap<>();

    /** {done, total} days of the sync in progress, or null. */
    public int[] progress(long userId) {
        return isSyncing(userId) ? progress.get(userId) : null;
    }

    private record CachedToken(String token, Instant expires) {}

    public SyncService(Database db, GoogleAuth google, Crypto crypto) {
        this.db = db;
        this.google = google;
        this.crypto = crypto;
    }

    /** Starts the built-in timer; with {@code intervalMinutes <= 0} syncs only happen when asked. */
    public void start(int intervalMinutes) {
        if (intervalMinutes <= 0) {
            // Hosts that sleep when idle: whatever woke us (the scheduler's ping or a visit) gets a fresh sync.
            ticker.schedule(this::syncAllStale, 5, TimeUnit.SECONDS);
            return;
        }
        ticker.scheduleWithFixedDelay(this::syncAllStale, 1, intervalMinutes, TimeUnit.MINUTES);
    }

    /** Syncs every user who hasn't synced in the last few minutes. Returns how many were queued. */
    public int syncAllStale() {
        int n = 0;
        try {
            for (long id : db.userIdsToSync()) {
                if (requestSyncIfStale(id)) n++;
            }
        } catch (Exception e) {
            System.err.println("Sync tick failed: " + e.getMessage());
        }
        return n;
    }

    public boolean requestSyncIfStale(long userId) {
        try {
            Database.User u = db.user(userId);
            if (u == null || u.needsReauth()) return false;
            if (u.lastSyncAt() != null && u.lastSyncAt().isAfter(Instant.now().minus(MIN_AUTO_INTERVAL))) return false;
        } catch (Exception e) {
            return false;
        }
        requestSync(userId);
        return true;
    }

    public boolean isSyncing(long userId) {
        return running.contains(userId);
    }

    /** Queues a sync unless one is already running for this user. */
    public void requestSync(long userId) {
        if (!running.add(userId)) return;
        workers.submit(() -> {
            try {
                syncNow(userId);
            } finally {
                running.remove(userId);
                progress.remove(userId);
            }
        });
    }

    public void forgetUser(long userId) {
        tokens.remove(userId);
    }

    private void syncNow(long userId) {
        try {
            Database.User u = db.user(userId);
            if (u == null) return;
            LocalDate today = LocalDate.now(zone(u.timezone()));
            Syncer syncer = new Syncer(new HealthApiClient(tokenProvider(userId)), db.days(userId),
                    line -> System.out.println("[user " + userId + "] " + line))
                    .onProgress((done, total) -> progress.put(userId, new int[]{done, total}));
            syncer.syncSinceLast(today, INITIAL_DAYS);
            db.recordSync(userId, null, false);
        } catch (AuthException e) {
            tokens.remove(userId);
            record(userId, "Google access expired or was revoked. Sign in again.", true);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            System.err.println("[user " + userId + "] sync failed: " + e.getMessage());
            record(userId, "Last sync failed: " + e.getMessage(), false);
        }
    }

    private void record(long userId, String error, boolean reauth) {
        try {
            db.recordSync(userId, error, reauth);
        } catch (Exception ignored) {
            // nothing more to do
        }
    }

    private TokenProvider tokenProvider(long userId) {
        return () -> {
            CachedToken c = tokens.get(userId);
            if (c != null && Instant.now().isBefore(c.expires().minusSeconds(60))) return c.token();
            byte[] enc;
            try {
                enc = db.refreshToken(userId);
            } catch (Exception e) {
                throw new IOException(e);
            }
            if (enc == null) throw new AuthException("No refresh token stored");
            String refreshToken;
            try {
                refreshToken = crypto.decrypt(enc);
            } catch (IllegalStateException e) {
                throw new AuthException("Stored token unreadable (encryption key changed?)");
            }
            JsonNode fresh = google.refresh(refreshToken);
            if (fresh.hasNonNull("refresh_token")) {
                try {
                    db.updateRefreshToken(userId, crypto.encrypt(fresh.get("refresh_token").asText()));
                } catch (Exception e) {
                    throw new IOException(e);
                }
            }
            CachedToken t = new CachedToken(fresh.path("access_token").asText(),
                    Instant.now().plusSeconds(fresh.path("expires_in").asLong(3600)));
            tokens.put(userId, t);
            return t.token();
        };
    }

    static ZoneId zone(String tz) {
        try {
            return ZoneId.of(tz);
        } catch (Exception e) {
            return ZoneId.of("UTC");
        }
    }
}
