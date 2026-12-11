package org.example.airdata.server;

import org.example.airdata.metrics.Profile;
import org.example.airdata.model.DayRecord;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.*;

class ServerStorageTest {

    @TempDir
    Path dir;

    /** SQLite here; {@link PostgresStorageTest} reruns everything against Postgres. */
    Database open() throws Exception {
        return new Database(dir);
    }

    @Test
    void tokensRoundTripAndAreNotStoredInPlaintext() {
        Crypto c = new Crypto(new byte[32]);
        byte[] blob = c.encrypt("1//refresh-token");
        assertFalse(new String(blob).contains("refresh-token"));
        assertEquals("1//refresh-token", c.decrypt(blob));
        assertThrows(IllegalStateException.class, () -> new Crypto(new byte[]{1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16,
                17, 18, 19, 20, 21, 22, 23, 24, 25, 26, 27, 28, 29, 30, 31, 32}).decrypt(blob), "wrong key must fail");
    }

    @Test
    void usersAreIsolatedAndDeletionCascades() throws Exception {
        try (Database db = open()) {
            var a = db.upsertUser("sub-a", "a@example.com", new byte[]{1});
            var b = db.upsertUser("sub-b", "b@example.com", new byte[]{2});
            db.days(a.id()).save(new DayRecord(LocalDate.of(2026, 12, 1)));
            db.days(a.id()).save(new DayRecord(LocalDate.of(2026, 12, 2)));
            db.days(b.id()).save(new DayRecord(LocalDate.of(2026, 12, 1)));
            assertEquals(2, db.days(a.id()).all().size());
            assertEquals(1, db.days(b.id()).all().size());
            assertEquals(LocalDate.of(2026, 12, 2), db.days(a.id()).latest());

            db.createSession("hash-a", a.id(), Instant.now().plusSeconds(60));
            assertEquals(a.id(), db.sessionUser("hash-a"));
            db.createSession("hash-old", a.id(), Instant.now().minusSeconds(1));
            assertNull(db.sessionUser("hash-old"), "expired sessions don't authenticate");

            db.deleteUser(a.id());
            assertNull(db.user(a.id()));
            assertNull(db.sessionUser("hash-a"));
            assertTrue(db.days(a.id()).all().isEmpty());
            assertEquals(1, db.days(b.id()).all().size(), "other users untouched");
        }
    }

    @Test
    void reSignInKeepsTokenWhenGoogleSendsNoneAndClearsReauth() throws Exception {
        try (Database db = open()) {
            var u = db.upsertUser("sub", "x@example.com", new byte[]{9});
            db.recordSync(u.id(), "expired", true);
            assertTrue(db.user(u.id()).needsReauth());
            db.upsertUser("sub", "x@example.com", null);
            assertArrayEquals(new byte[]{9}, db.refreshToken(u.id()));
            db.upsertUser("sub", "x@example.com", new byte[]{7});
            assertFalse(db.user(u.id()).needsReauth());
            db.updateProfile(u.id(), new Profile(23, 0, "male", 8.0));
            assertEquals(192, db.user(u.id()).profile().effectiveMaxHeartRate());
        }
    }
}
