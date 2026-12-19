# de-doom on PostgreSQL, with Firebase push

Status: plan, 2026-12-12. Branch `postgres` (from `main` at 0.2.2).

**Status on 2026-12-20:** phase 1 is done on the server (migrations, push tokens, `fcm.py`, the backup
fix). Phase 2 continues once the 2026-12-19 review's fixes are released. Decisions since this plan:

- An account is optional again (the review, D5). Using de-doom alone works without one; the partner link,
  partner controls and backup would need one once they move here. Phase 2 must keep "Continue without
  account" working, and should not make sign-in required as the plan says above.
- Partner controls stay on the phones for now (2026-12-19). The server's `/v1/partner-controls*` routes exist
  only with `DEDOOM_PARTNER_CONTROLS=1`. Phase 3 moving them to the server reopens that decision: confirm
  with the owner first.
- With this plan, the server can read most of the app's data. Only free text is sealed with `data.key`.
  The docs must stop calling partner data end-to-end encrypted when phase 3 ships (today the relay still is).
- Before going live, add cleanup of the change feed (server review item 15).
- Offline changes on the phone wait in the outbox and are sent once it is back online.

## Goal

- **PostgreSQL on the server is the one real store** of every person's data. Deleting the app or moving to a new
  phone loses nothing: after signing in, the phone downloads everything again.
- **The phone keeps a cache**, only so alarms, the night lock, the wake check and the lock guard work with no
  internet. The cache is rebuilt from PostgreSQL; it is never the only copy of anything that matters.
- **No SQLite anywhere.** The partner relay (`relay.py`, `/c/…`) goes away; partners sync through PostgreSQL.
- **Firebase Cloud Messaging (FCM) wakes phones** when something changes. The push carries no data, only
  "something changed"; the phone then reads the change from our server. No user data passes through Google.

## What exists today (checked 2026-12-12)

| Part | State |
|---|---|
| PostgreSQL `dedoom_accounts`, migrations 001–006 | Deployed. **0 accounts, 0 rows.** |
| `api.py` `/v1/*` (records, sync, change feed, partner links and actions, import, WebSocket) | Deployed, same code as GitHub. **The app never calls it.** |
| `/a/*` accounts and encrypted daily backup | Deployed and used by the app (sign-in is optional). |
| Partner relay | Running from `/opt/dedoom/relay.py`, an **older version that stores JSON files** (`/var/lib/private/dedoom/*.json`). The SQLite relay in Git was never deployed. |
| Phone | All data in SharedPreferences (`dedoom`, `dedoom_db`). Partner sync = whole-state `Wire` over the relay, encrypted with the pairing code. |
| Server design doc | Referenced as `docs/2026-12-10-server-database-design.md`, **not in Git** (probably on the Mac). |

The server's rules (`rules.py`, `partner.py`) copy the phone's `Rules.kt` at `558d600`. Since then `main` changed
only UI wording, so server and phone rules still agree. `frostedglass` adds private My Tasks, which has no table yet.

## Phone data → PostgreSQL

| On the phone today | Server kind (`/v1/<kind>`) | Notes |
|---|---|---|
| `my_name`, `my_phone` | `profile` | Partner sees `display_name` only. |
| Schedule, alarm days, cutoff ramp, ramp start, install day, games lock, study goal, college time and place, workout plan, time zone | `settings` | College place stays encrypted in the database. |
| `soft_apps`, `hard_apps` | `app-rules` | One row per app. Off = row deleted. |
| `soft_sites`, `hard_sites` | `site-rules` | One row per domain. |
| Per-day keys (wake, alarm stop, passes, blocks, college check-in, study, workout, sick, exam) | `days` | Written only by the phone that judges the day (the "enforcer"). |
| `breaks` | `breaks` | Status changes checked by `rules.py`. |
| `requests` | `requests` | Sick day, emergency unlock / more time, exam night. |
| `options` (my penalty list) | `penalty-options` | |
| `penalties` (picked for me) | `penalties` | Created by the server when my partner picks. |
| `fitness` | `fitness-months` | |
| `overrides` | `call-overrides` | |
| Streak, rewards, skip passes, milestone, unlock / extra / pass / SOS times, guard on, live status | `state` | `live` is what my partner sees right now. |
| `events` (Log tab) | `events` | Append-only. |
| `decisions`, `picks`, `grants`, `end_early`, `flags` (what I did about my partner) | `POST /v1/partner/actions` | **The server applies them** to my partner's records. The phone's `Rules.applyPartner` retires. |
| `partner_wire` (my partner's whole state) | `GET /v1/partner/<kind>` + change feed | Only what the link allows, from the link's start. |
| Pairing code | `POST /v1/link/invite`, `/v1/link/accept` | Old pairs are re-linked automatically by the import. |
| Private My Tasks (`frostedglass`) | **new** `private-tasks` | Migration 007. Never shown to the partner. |

**Stays on the phone only** (device facts, not data): device id, PIN and discreet mode, the session token (sealed
in the Android Keystore), black & white bookkeeping, test tools, running timers, update-check state.

## How sync works on the phone

1. **Sign-in is required.** The existing account screens (`/a/signup`, `/a/login`) stay; signing in comes first.
2. **First load:** `GET /v1/me`, then every kind. The cache is filled from the server.
3. **Every change** is written to the cache and to an **outbox** (kept on the phone until sent), then sent in
   batches with `POST /v1/sync`. Offline changes wait in the outbox and go when the internet is back.
4. **Conflicts:** the server answers 409 with its current row. The server wins; the phone updates its cache.
5. **Pull:** `GET /v1/changes?since=N` returns every changed record for me and my partner. It runs when the app
   opens, on each FCM push, and every 15 minutes while the lock guard runs.
6. **One judging phone per account:** the phone that judges the day claims it with `POST /v1/enforcer`.
   A second phone signed in to the same account only reads.

## Firebase push

- **Server:** migration 007 adds `push_tokens` (one per signed-in session, removed on sign-out). New
  `PUT /v1/push-token`. A new `fcm.py` sends after each commit, from the place the WebSocket frames go out
  (`feed.Hub.publish`): data-only `{"t": "changes", "seq": N}`, or an alert kind (`break`, `sick_asked`,
  `decision`, …). High priority only for alerts. Sending runs in the background, so a slow Google never slows a
  write; a token Google reports as gone is deleted. Google sign-in for sending uses the service-account key,
  signed with the `cryptography` library the server already has: no new server libraries.
- **Phone:** `firebase-messaging` and the Google services Gradle plugin. A messaging service registers the token
  and, on each push, pulls changes and shows the alert as a local notification (with the discreet-mode wording).
- **Needs from the owner:** a Firebase project with the Android app `com.dedoom.app.spaceqa`, its
  `google-services.json` (into `app/`), and a service-account key (to the server as a root-only file, like
  `data.key`).

## Moving existing phones over

1. The new app version asks the person to sign in (or sign up).
2. If the server has no data for the account, the phone sends its local data once with `POST /v1/import`,
   including `SHA-256(pairing code)`. When **both** partners have imported, the server links them again
   automatically, from their old pairing time.
3. If the server already has data (a new phone), the phone downloads it and replaces its cache.
4. The relay keeps running until both phones run the new version, then it is switched off (phase 6).

## Phases (each ends tested; nothing is deployed untested)

1. **Server:** fix the nightly database backup first (see below). Then migration 007 (`push_tokens`,
   `private_tasks`), push-token route, `fcm.py`, tests in `test_api.py`. Deploy (only adds routes; the current app
   is not affected).
2. **Phone sync core:** `Cloud` layer (client, outbox, pull, first load, enforcer), the mapping above with
   pure-Kotlin round-trip tests for every kind (sign-in stays optional: see the status above).
3. **Partner over PostgreSQL:** link and invite, partner view, partner actions; retire `Rules.applyPartner`.
4. **Firebase on the phone:** messaging service, token registration, notifications.
5. **Move-over:** import of local data, tested with a copy of a real phone's data.
6. **Retire the old paths:** relay code out of the app; `dedoom-relay` stopped and removed with its Caddy route
   and JSON files; the separate daily backup (`/a/backup`) retired, since PostgreSQL now holds everything.

## Risks and how they are handled

| Risk | Handling |
|---|---|
| Phone offline at night | Cache + outbox: locks and alarms never wait for the server. |
| Same account on two phones | Only the enforcer writes judged data; the server refuses the other (403). |
| A partner action and an owner change at once | The server applies both in transactions; the 409 rule makes the phone take the server's row. |
| FCM delayed (Doze) or not delivered | Pull on app open and every 15 minutes; FCM only makes it faster. |
| Server down | The phone keeps working from the cache; the outbox sends later. |
| Data readable on the server | Free text (reasons, notes, names, phone numbers, college place) is encrypted with the server's data key; the rest is readable by the server. This replaces "end-to-end encrypted" in the app description. |
| Losing the server | Daily age-encrypted `pg_dump` (`db/backup.sh`), copied off the server; restore tested with `restore_check.sh`. **Broken today:** see below. |

## Found while checking: the database backup fails

Since 2026-12-11 the nightly `dedoom-accounts-backup` fails: the `age` recipient key is a post-quantum key and the
server has no `age-plugin-pq`. No encrypted dump exists; `/var/backups/dedoom-accounts/` holds only two plain
dumps from 2026-12-10, which should be deleted once an encrypted one exists. The database is empty, so nothing is
lost yet, but **phase 1 fixes this before any real data goes in**: install the plugin (or use a plain X25519 age
key), run the backup by hand, run `restore_check.sh`, and set up the off-server copy.
