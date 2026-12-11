package org.example.airdata.server;

import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.sql.DriverManager;
import java.sql.Statement;

/** Same tests on Postgres. Runs only when AIRDATA_TEST_DATABASE_URL points at a scratch database. */
@EnabledIfEnvironmentVariable(named = "AIRDATA_TEST_DATABASE_URL", matches = ".+")
class PostgresStorageTest extends ServerStorageTest {

    @Override
    Database open() throws Exception {
        Database db = new Database(System.getenv("AIRDATA_TEST_DATABASE_URL"));
        db.close();
        // start each test from empty tables
        String url = System.getenv("AIRDATA_TEST_DATABASE_URL");
        java.net.URI u = java.net.URI.create(url.replaceFirst("^postgres(ql)?://", "http://"));
        String[] ui = u.getUserInfo().split(":", 2);
        try (var c = DriverManager.getConnection("jdbc:postgresql://" + u.getHost() + ":" + u.getPort() + u.getPath() + "?" + u.getQuery(),
                ui[0], ui.length > 1 ? ui[1] : "");
             Statement s = c.createStatement()) {
            s.execute("TRUNCATE days, sessions, users RESTART IDENTITY CASCADE");
        }
        return new Database(url);
    }
}
