package org.example.airdata;

import org.example.airdata.api.DayStore;
import org.example.airdata.api.HealthApiClient;
import org.example.airdata.api.Syncer;
import org.example.airdata.auth.OAuth;
import org.example.airdata.metrics.DayMetrics;
import org.example.airdata.metrics.MetricsEngine;
import org.example.airdata.web.DashboardServer;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public final class Main {

    private static final String USAGE = """
            airdata - recovery, strain and sleep from your Fitbit Air (Google Health API)

            Usage: airdata <command> [options]

              login                 Connect your Google Health account (opens a browser)
              sync [--days N]       Download the last N days (default 30) into ~/.airdata/days
                   [--force]        Re-download days already cached
              today [YYYY-MM-DD]    Recovery, strain and sleep for one day (default: today)
              report [--days N]     Table of the last N days (default 14)
              export [--days N]     Metrics as JSON on stdout
              serve [--port P]      Dashboard at http://localhost:P (default 8080)
                    [--sync]        Sync the last 2 days before serving and every 15 minutes

              web                   Hosted multi-user app (configured by environment variables, see README)

            Add --demo to today/report/export/serve to use generated sample data (no account needed).
            Settings: ~/.airdata/config.properties (client.id, client.secret, age, sex, max.heart.rate, sleep.need.hours)
            """;

    public static void main(String[] args) {
        try {
            run(args);
        } catch (IllegalStateException | IllegalArgumentException e) {
            System.err.println(e.getMessage());
            System.exit(1);
        } catch (Exception e) {
            System.err.println("Error: " + e.getMessage());
            System.exit(1);
        }
    }

    private static void run(String[] args) throws Exception {
        if (args.length == 0 || has(args, "--help") || has(args, "-h")) {
            System.out.print(USAGE);
            return;
        }
        if (args[0].equals("web")) {
            org.example.airdata.server.WebServer.main(new String[0]);
            return;
        }
        Config config = Config.load();
        boolean demo = has(args, "--demo");
        DayStore store = demo ? DemoData.store() : new DayStore();
        MetricsEngine engine = new MetricsEngine(config.profile());

        switch (args[0]) {
            case "login" -> new OAuth(config).login();
            case "sync" -> {
                int days = intOpt(args, "--days", 30);
                LocalDate today = LocalDate.now();
                syncer(config, store).sync(today.minusDays(days - 1), today, has(args, "--force"));
            }
            case "today" -> {
                LocalDate date = args.length > 1 && !args[1].startsWith("--") ? LocalDate.parse(args[1]) : LocalDate.now();
                List<DayMetrics> all = engine.compute(store.all());
                DayMetrics m = all.stream().filter(x -> x.date().equals(date)).findFirst()
                        .orElseThrow(() -> new IllegalStateException("No data for " + date + ". Run: airdata sync"));
                Report.printDay(m);
            }
            case "report" -> Report.printTable(last(engine.compute(store.all()), intOpt(args, "--days", 14)));
            case "export" -> System.out.println(Json.MAPPER.writeValueAsString(last(engine.compute(store.all()), intOpt(args, "--days", 30))));
            case "serve" -> {
                Syncer syncer = has(args, "--sync") && !demo ? syncer(config, store) : null;
                new DashboardServer(store, engine, syncer, demo).start(intOpt(args, "--port", 8080));
            }
            default -> throw new IllegalArgumentException("Unknown command: " + args[0] + "\n\n" + USAGE);
        }
    }

    private static Syncer syncer(Config config, DayStore store) {
        return new Syncer(new HealthApiClient(new OAuth(config)), store);
    }

    static <T> List<T> last(List<T> list, int n) {
        return new ArrayList<>(list.subList(Math.max(0, list.size() - n), list.size()));
    }

    private static boolean has(String[] args, String flag) {
        return Arrays.asList(args).contains(flag);
    }

    private static int intOpt(String[] args, String flag, int def) {
        for (int i = 0; i < args.length - 1; i++) if (args[i].equals(flag)) return Integer.parseInt(args[i + 1]);
        return def;
    }
}
