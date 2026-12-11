# airdata

Pulls your Fitbit Air data from the **Google Health API** and turns it into Whoop-style
**Recovery**, **Strain** and **Sleep** numbers.

There are two ways to run it:
- **Hosted web app** (`airdata web`): sign in with Google from any device, background sync, add to your
  phone's home screen. Multi-user, currently invite-only. See [Hosting](#hosting-the-web-app).
- **Local CLI** (`airdata login/sync/today/serve`): everything on your own machine. See sections 1–2.

> The old Fitbit Web API was shut down on Nov 2, 2026. This app uses its replacement,
> `https://health.googleapis.com/v4`.

> [!IMPORTANT]
> **Recovery, Strain and Sleep are calculated by airdata. They are estimates, not validated scores.**
> Fitbit Air's own scores (**Daily Readiness, Sleep Score and Cardio Load**) aren't available through the
> Google Health API yet. They only exist inside the Fitbit app. So airdata builds Whoop-style scores itself
> from the raw data the API does provide (HRV, resting heart rate, heart rate, sleep stages and so on).
> The methods are established ones, but the weights and constants are our own choices. The numbers have not been
> checked against Whoop or Fitbit and won't match either exactly. Use them to compare against your own trends, not
> as medical or clinical measurements. See [How the metrics are computed](#how-the-metrics-are-computed).

## 1. Google Cloud setup (one time)

1. Open the Fitbit/Google Health app on your phone and make sure your Fitbit Air is linked to Google Health.
2. In the [Google Cloud Console](https://console.cloud.google.com/), create a project.
3. **APIs & Services → Library**: enable the **Google Health API**.
4. **OAuth consent screen**: choose *External*, fill in the app name, and add your Google account as a **test user**.
   Add these scopes:
   - `https://www.googleapis.com/auth/googlehealth.activity_and_fitness.readonly`
   - `https://www.googleapis.com/auth/googlehealth.health_metrics_and_measurements.readonly`
   - `https://www.googleapis.com/auth/googlehealth.sleep.readonly`
5. **Credentials → Create credentials → OAuth client ID**, type **Desktop app**. Copy the client ID and secret.
6. `mkdir -p ~/.airdata && cp config.example.properties ~/.airdata/config.properties`, then fill in
   `client.id`, `client.secret`, `age` and `sex`.

While the consent screen is in *Testing* mode, Google expires refresh tokens after 7 days.
When the app tells you to, run `airdata login` again.

## 2. Build and run

```bash
mvn package                          # builds target/airdata.jar and runs the tests
alias airdata='java -jar target/airdata.jar'

airdata login                        # opens the browser, stores a refresh token in ~/.airdata/tokens.json
airdata sync --days 30               # 30 days gives recovery a baseline
airdata today                        # today's recovery, strain and sleep
airdata report --days 14             # table
airdata serve --sync                 # dashboard at http://localhost:8080, re-syncs every 15 min
airdata export --days 30 > out.json  # metrics as JSON
```

Try it without an account: `airdata serve --demo` (generated data, labeled "Demo data").

## How the metrics are computed

**Why calculate them at all?** Fitbit's own Readiness, Sleep Score and Cardio Load would be the ground truth,
but the Google Health API doesn't provide them. As of December 2026, requests for those data types are rejected
as invalid, and none of them appear in the API's documentation. When Google adds them, airdata should switch to
showing those instead.

So these scores follow the same ideas as Whoop, but they are **estimates, not Whoop's or Fitbit's formulas**:
- **Established methods:** HRV and resting HR compared against your own baseline (recovery), Banister TRIMP for
  training load (strain), and the standard definition of sleep efficiency.
- **Our own choices:** the recovery weights and curve, strain's 30% heart-rate-reserve floor and its point of
  21, and the sleep-need formula. They're reasonable starting points that haven't been calibrated against anything.
- **Accuracy:** trends (better or worse than *your* normal) are more meaningful than any single number. Recovery
  improves as history builds up. With only a few nights of baseline, it can swing to extremes.

All constants live at the top of `metrics/MetricsEngine.java`.

**Recovery (0–100%)**: how ready your body is, judged against *your own* last 30 days.
- HRV: last night's average RMSSD (`daily-heart-rate-variability`), compared with your baseline on a log scale. Weight 55%.
- Resting heart rate (`daily-resting-heart-rate`): lower than usual is better. Weight 25%.
- Sleep performance (below). Weight 20%.
- The weighted z-score goes through a normal CDF, so an average night lands near 60%.
  Green is 67–100, yellow 34–66, red 0–33.
- An elevated respiratory rate or skin temperature lowers the score and adds a warning.
- It needs at least 4 nights of HRV history. Until then it shows *Calibrating*.

**Strain (0–21)**: cardiovascular load for the calendar day.
- Heart-rate samples are averaged per minute. Each minute above 30% of heart-rate reserve adds
  Banister TRIMP: `HRR × 0.64 × e^(1.92 × HRR)` (women: `0.86 × e^(1.67 × HRR)`).
- `strain = 21 × ln(1 + TRIMP) / ln(601)`. Like Whoop's, it is logarithmic, so it gets harder to climb near 21.
- Each workout gets its own strain from the minutes it covers. Zones 1–5 are 50–60 … 90–100% of max HR.

**Sleep**: covers the night that ended this morning. Naps count toward hours slept.
- Need = your baseline (`sleep.need.hours`) + 4 min per strain point above 10 yesterday
  + half your average shortfall over the previous 3 nights.
- Performance = hours asleep ÷ need (capped at 100%). Efficiency = asleep ÷ time in bed. Stages come from the API.

## Hosting the web app

The hosted app uses the same metrics, plus:
- **Sign in with Google.** One consent covers both your identity and read access to Google Health.
- **Storage:** Postgres when `DATABASE_URL` is set, otherwise a SQLite file in `DATA_DIR`. Google refresh tokens are
  encrypted with AES-256-GCM.
- **Sync:** runs on sign-in, when you open the app (if the last sync is 10+ minutes old), from the ↻ button, and
  from an external scheduler. Each sync continues from the last stored day, so gaps fill themselves.
  A new user gets 30 days.
- **Per-user settings** (⚙): age, sex, max HR and sleep need. Your time zone comes from your browser.
- **Delete account** erases all of your data and revokes Google access. There is also a privacy page at `/privacy`.
- **`ALLOWED_EMAILS`** limits who can sign in. Keep it set until the Google app is verified.

### Free hosting: Render + Neon + cron-job.org ($0)

| Piece | Service (free plan) | Why |
|---|---|---|
| App | **Render** web service (Docker) | Runs the Java server. It sleeps after 15 min without traffic and takes ~1 min to wake |
| Database | **Neon** Postgres | Doesn't expire (Render's free Postgres is deleted after 30 days, and its free disk is wiped on restart) |
| Scheduler | **cron-job.org** | Calls `/internal/sync-all` every 30 min, which wakes the app and syncs |

Within the free limits: Render allows 750 instance-hours a month (this uses about half). Neon allows 100 compute-hours
a month, and this uses roughly 40–50, because the app closes idle database connections so Neon can sleep.
Vercel and Netlify don't fit: they have no Java runtime, and their functions are short-lived.

**1. Push this project to GitHub** (Render deploys from a repo). A private repo is fine.

**2. Neon:** sign up at neon.tech and create a project in region **AWS US West (Oregon)**, next to Render's
Oregon region. Copy the **connection string** (`postgresql://…?sslmode=require`).

**3. Google OAuth client for the web** (same Google Cloud project as before):
1. **Credentials → Create credentials → OAuth client ID**, type **Web application**.
   Under **Authorized redirect URIs** add `https://<service-name>.onrender.com/auth/callback`.
2. **OAuth consent screen → Data access**: add the `openid` and `email` scopes next to the three Google Health scopes.
3. **Audience → Publish app.** This ends the 7-day token expiry of *Testing* mode. While only you (or up to 100 people)
   use it, Google's verification isn't needed. Sign-in shows "Google hasn't verified this app"; choose
   *Advanced → Go to airdata*.

**4. Render:** **New → Blueprint**, then pick the repo. `render.yaml` creates a free Docker web service named `airdata`.
Fill in the variables it asks for:
- `GOOGLE_CLIENT_ID`, `GOOGLE_CLIENT_SECRET`: from step 3
- `BASE_URL`: `https://<service-name>.onrender.com` (shown on the service page)
- `DATABASE_URL`: Neon's connection string
- `ENCRYPTION_KEY`: output of `openssl rand -base64 32`
- `CRON_SECRET`: output of `openssl rand -hex 24`
- `ALLOWED_EMAILS`: your Gmail address

The first build takes a few minutes.

**5. cron-job.org:** create a free account, then a cron job:
- URL `https://<service-name>.onrender.com/internal/sync-all`, every **30 minutes**
- Advanced → Request method **POST**, header `Authorization: Bearer <CRON_SECRET>`
- A timed-out run is fine: the request still wakes the app, and the app syncs on its own as soon as it's up.

**6.** Open `https://<service-name>.onrender.com` and sign in. On iPhone, use Safari's **Share → Add to Home Screen**;
on Android, use Chrome's **⋮ → Add to Home screen**.

**Things to expect:**
- **Slow first open.** If the app is asleep, the first visit takes ~1 minute to load.
- **Data freshness.** Data is at most ~30 minutes old, plus however long your phone takes to upload to Google.
  Opening the app also starts a sync.
- **Keep `ENCRYPTION_KEY` safe.** If it changes, everyone has to sign in again; the synced data is kept.

### Adding friends

The app is multi-user, but only emails in `ALLOWED_EMAILS` can sign in. To invite someone:

1. **Render:** go to the airdata service → **Environment** and add their Gmail to `ALLOWED_EMAILS`, comma-separated
   with no spaces needed, e.g. `you@gmail.com,friend@gmail.com`. Saving redeploys the app.
2. **Google Cloud:** go to **OAuth consent screen → Audience** and check the publishing status:
   - **In production** (published): nothing more to do. Up to **100 users** can sign in without Google verifying
     the app. They'll see "Google hasn't verified this app"; tell them to choose *Advanced → Go to airdata*.
   - **Testing**: also add them under **Test users**. Their sign-in expires every 7 days, so publishing is better.
3. **What your friend needs:**
   - Their Fitbit linked to Google Health, and to sign in with *that* Google account.
   - To set their own age and sex in ⚙ Settings, since strain depends on them.
   - To keep the page open for 10–20 minutes during their first 30-day import.

**Free-plan capacity:** a handful of people is fine. Each user adds about 5 MB of storage a year, and each sync
takes 15–30 s. The limit to watch is Neon's 100 compute-hours a month. Each extra user keeps the database awake
a little longer every 30 minutes, so check **Usage** in the Neon console after adding people.

**Their data is your responsibility.** Friends' health data lives in your Render and Neon accounts. Tokens are
encrypted and each person only sees their own data, and anyone can erase everything with **Delete account** in ⚙ Settings.

**Beyond 100 users, or open sign-up:** Google has to verify the app's use of the health scopes (privacy policy,
homepage, possibly a security assessment). After that, clear `ALLOWED_EMAILS` so anyone can sign up.

### Run the web app locally

```bash
mvn package
GOOGLE_CLIENT_ID=... GOOGLE_CLIENT_SECRET=... BASE_URL=http://localhost:8080 \
ENCRYPTION_KEY="$(openssl rand -base64 32)" ALLOWED_EMAILS=you@gmail.com DATA_DIR=./data \
java -jar target/airdata.jar web
```
(Add `http://localhost:8080/auth/callback` to the OAuth client's redirect URIs.)

| Variable | Required | Meaning |
|---|---|---|
| `GOOGLE_CLIENT_ID`, `GOOGLE_CLIENT_SECRET` | yes | The *Web application* OAuth client |
| `BASE_URL` | yes | Public origin, used for the OAuth redirect and secure cookies |
| `ENCRYPTION_KEY` | yes | 32 random bytes, base64 (`openssl rand -base64 32`) |
| `ALLOWED_EMAILS` | recommended | Comma-separated. Empty means anyone can sign in |
| `DATABASE_URL` | no | Postgres connection string. Without it, SQLite in `DATA_DIR` |
| `CRON_SECRET` | no | Enables `POST /internal/sync-all` with `Authorization: Bearer <secret>` |
| `SYNC_INTERVAL_MINUTES` | no | Built-in sync timer, default 15. Use `0` on hosts that sleep |
| `DATA_DIR` | no | SQLite folder (default `./data`) |
| `PORT` | no | Default 8080 (Render sets it) |

To run the storage tests against Postgres as well: `AIRDATA_TEST_DATABASE_URL=postgresql://… mvn test`.

## Data and privacy

**CLI:** everything stays on your machine. Tokens are kept in `~/.airdata/tokens.json` (owner-only) and per-day data in
`~/.airdata/days/`. The dashboard listens only on `127.0.0.1`. The app requests read-only scopes.

**Web app:** data is stored in your database (Neon, or a SQLite file). Refresh tokens are encrypted, and sessions are random tokens
stored only as hashes, in HttpOnly, SameSite cookies. Requests that change data need a same-origin header.

## Layout

```
src/main/java/org/example/airdata/
  Main.java              CLI
  auth/OAuth.java        loopback + PKCE login, token refresh
  api/HealthApiClient    list dataPoints with paging and retries
  api/Syncer             builds one DayRecord per day from each data type
  api/DayStore           ~/.airdata/days/*.json cache (CLI)
  metrics/               MetricsEngine (recovery, sleep), Strain
  web/DashboardServer    local dashboard for `airdata serve`
  server/                hosted app: WebServer (Javalin routes), GoogleAuth, Database (SQLite),
                         SyncService (background sync), Crypto, ServerConfig
src/main/resources/web/  index.html (dashboard, shared), landing.html, privacy.html, manifest
Dockerfile, render.yaml  deployment
```
