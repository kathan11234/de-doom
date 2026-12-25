# de-doom

An Android app that gets you off your phone at night and out of bed in the morning.
Two partners keep each other accountable.

- **Night:** after your bedtime, chosen apps and sites lock.
- **Morning:** a quiet alarm, then walk 60 steps to unlock.
- **By itself:** sleep from when the phone was last used and first unlocked, and steps and jog minutes all day.
- **Partner:** see each other's day, appeal broken rules, pick each other's penalties.
- **Account:** optional. Without one everything on the phone works; with one, an encrypted backup.

## Build

```
./gradlew assembleDebug
```

The APK is in `app/build/outputs/apk/debug/`. The app ID is `com.dedoom.app.spaceqa`
(`-Pdedoom.appIdSuffix=` builds plain `com.dedoom.app`). For partner sync and accounts, first add
`dedoom.server=https://your-server/dedoom` to `local.properties`.

On the phone, open **Setup** and finish every step.

Tests: `PYTHON=python3 ./gradlew testDebugUnitTest`. `AccountCoreTest` starts `server/test_server.py`
(the account routes on an in-memory store), so that Python needs fastapi and uvicorn.

What the app does, screen by screen: `docs/APP_DESCRIPTION.md`.

## Server

Python 3.12, data in JSON files (relay, being retired) and PostgreSQL (accounts and app data).
The relay only sees data the phones encrypted. The API stores app data so it can apply the rules;
free text (notes, details, reasons) is encrypted in the database with the server's `data.key`.

**Relay** (links the two phones). What runs is `server/relay_deployed.py`, installed as `/opt/dedoom/relay.py`
with `server/dedoom-relay.deployed.service`; it keeps one JSON file per link in `/var/lib/private/dedoom/`.
`server/relay.py` and `server/dedoom-relay.service` are a later SQLite version that was never deployed: don't
put it on the server in place of the running one. Only for a new server:

```
sudo mkdir -p /opt/dedoom && sudo cp server/relay_deployed.py /opt/dedoom/relay.py
sudo cp server/dedoom-relay.deployed.service /etc/systemd/system/dedoom-relay.service
sudo systemctl enable --now dedoom-relay
```

Caddy: `handle_path /dedoom/* { reverse_proxy 127.0.0.1:8770 }`.

**API** (accounts `/a/*` and app data `/v1/*`; one service on 127.0.0.1:8771, PostgreSQL behind it).
`dedoom-api.service` replaces `dedoom-accounts.service`. Plan for moving the app's data onto it:
`docs/2026-12-12-postgres-firebase-plan.md`. Partner controls stay between the phones: the server's
`/v1/partner-controls*` routes exist only with `DEDOOM_PARTNER_CONTROLS=1` (off by default).

Owner first, off the server:
- Make the backup key pair: `age-keygen -o dedoom-backup.key` (keep that file off the server) and put
  the public line (`age-keygen -y dedoom-backup.key`) in `/etc/dedoom-accounts/backup.age.pub`.
- Choose an off-server copy: `DEDOOM_BACKUP_COPY=<rsync destination>` in `/etc/dedoom-accounts/backup.env`.
- After step 2, copy `/etc/dedoom-accounts/data.key` somewhere safe off the server. Without it the
  encrypted text columns are unreadable, in the database and in every dump.

Deploy, the first time in this order (later updates: step 4 only). Everything runs on the server, as
root, from a copy of this repository's `server/` folder:
1. Backups need `age` 1.3 or newer (the backup key is post-quantum, `age1pq1…`; Ubuntu's `age` 1.1 can't
   use it): the official release binary in `/usr/local/bin/age`. Each backup checks this first.
2. `sh server/db/provision.sh` (database, roles, `data.key`; secrets in `/etc/dedoom-accounts/`).
3. Unpack the wheels pinned in `requirements-api.txt` into `/opt/dedoom-accounts/vendor/` (no pip on the
   server: `pip download --require-hashes --only-binary=:all: --python-version 3.12
   --platform manylinux2014_x86_64 -r requirements-api.txt -d wheels/` elsewhere, then
   `python3 -m zipfile -e <wheel> vendor/` for each).
4. `DRY_RUN=1 sh server/deploy.sh` (prints what it would do), then `sh server/deploy.sh`
   (target: `/opt/dedoom-accounts`, or give another as its argument). It installs exactly the files
   listed in `server/deploy-files.txt` plus `db/`, with carriage returns removed (a Windows checkout can
   have CRLF line ends, and migration checksums depend on the exact bytes); runs `db/migrate.py
   --dry-run`, then for real, as `dedoom_migrate` (`DEDOOM_PG_MIGRATE`,
   `PGPASSFILE=/etc/dedoom-accounts/migrate.pgpass`); checks the schema version is `SCHEMA_VERSION`;
   installs the systemd units; restarts `dedoom-api` (and `dedoom-push` if enabled) and checks
   `/a/health` says `"ok": true`. It stops at the first failure; nothing in `/opt/dedoom-accounts`
   changes before the migrations succeeded. A new server module goes into `deploy-files.txt`
   (`test_deploy_files.py` fails otherwise).
   The owner's backup warning: put the owner's username (one line) in `/etc/dedoom-accounts/owner`
   (root, mode 600; deploy.sh makes it empty if missing, which means nobody) and restart `dedoom-api`.
   Only that account can read `GET /a/backup-status`; for everyone else it doesn't exist (404).
5. First time only: `systemctl disable --now dedoom-accounts`, then
   `systemctl enable --now dedoom-api dedoom-accounts-backup.timer dedoom-accounts-cleanup.timer`.
6. Caddy, before the relay block, then `systemctl reload caddy`:
   ```
   handle /dedoom/a/* {
       uri strip_prefix /dedoom
       reverse_proxy 127.0.0.1:8771
   }
   handle /dedoom/v1/* {
       uri strip_prefix /dedoom
       reverse_proxy 127.0.0.1:8771
   }
   ```
   Caddy must be the only proxy in front of the API and the relay: they take the client's address
   (rate limits, sign-in locks) from the LAST `X-Forwarded-For` entry, the one Caddy appends; earlier
   entries come from the client. Don't put a CDN or another proxy in front without changing
   `client_ip` in `account_routes.py` and `relay.py`.
7. Check: `curl -s https://<host>/dedoom/a/health` (`"ok": true`) and
   `curl -s -o /dev/null -w '%{http_code}' https://<host>/dedoom/v1/me` (`401`).
8. Push (Firebase): put the Firebase service-account key (Firebase console › Project settings › Service
   accounts › Generate new private key) in `/etc/dedoom-accounts/fcm-key.json` (root, mode 600; never in Git),
   `systemctl enable --now dedoom-push` (deploy.sh installed the unit), and check `journalctl -u dedoom-push`
   says `listening`. The API's database role needs `CONNECTION LIMIT 8` (4 API + 2 push, with room).

Backups: `db/backup.sh` writes only age-encrypted dumps (refuses without `backup.age.pub`) and warns when
no off-server copy is set. Before each dump it checks that `age` is 1.3 or newer and can encrypt a test
string to the key; if not, it stops. Next to each `<file>.dump.age` it writes `<file>.dump.age.sums`
(row counts and checksums per table, from the same snapshot as the dump; no row content). Dumps made
before this change were plain: once an encrypted one exists, delete them
(`rm /var/backups/dedoom-accounts/*.dump`). Restore test: `age -d -i dedoom-backup.key -o x.dump <file>.dump.age`,
then `sh db/restore_check.sh x.dump <file>.dump.age.sums` on the server (it compares the restored copy
with the sums recorded at dump time, not with the live database).
Each backup run records its result in `/var/lib/dedoom-accounts/backup-status.json`; a failed backup or
cleanup run also starts `dedoom-backup-alert@.service`, which records it there. The owner's app shows a
failed or missing backup in Settings. Restoring the whole server, and what to keep off it:
`docs/RESTORE.md`.

**Download and app updates** (the steps: `docs/RELEASING.md`): raise `versionCode` and `versionName` in
`app/build.gradle.kts`, build with `./gradlew assembleRelease`, then publish in two steps. First
`STAGE=1 sh tools/publish_apk.sh`: the server checks the APK (package, `versionCode`, not debuggable),
re-signs it with the de-doom release key into a private staging folder and sends the signed file back
with its SHA-256. Test that file on a phone. Then `PUBLISH_STAGED=<sha256> sh tools/publish_apk.sh`
publishes exactly that file and `de-doom-update.json` in `/var/www/dedoom/`. There is no one-step publish,
a `versionCode` that isn't higher than the published one is refused, and the APK it replaces stays
downloadable for 24 hours. Installed apps check the list when opened and in the background, and Android
updates the app in place (same app, data kept). Auto-update is on by default: it installs in the background
when de-doom isn't in use (on Android 12+ usually without a prompt), and the update screen covers the app
only if Android needs a confirmation or the update is stuck for 7 days. Once the user turns auto-update off
it stays off, and a newer version covers the app with the update screen until it is installed. Any computer can build a release: the signing key lives only on the server (`/etc/dedoom-signing`).
After changing `server/apk-signing/dedoom-sign-apk`, reinstall it there:
`install -m 755 server/apk-signing/dedoom-sign-apk /usr/local/sbin/`. Since 0.2.5 every APK carries the
rotation proof from the old debug key to the release key, so a debug-signed build can't be installed over
it by hand (`adb install`): stage it instead. To install by hand, share
`https://<host>/dedoom/download/de-doom.apk` (always the newest).
Caddy, before the relay block, once:
```
handle_path /dedoom/download/* {
    root * /var/www/dedoom
    @apk path *.apk
    header @apk Content-Type application/vnd.android.package-archive
    header Cache-Control no-cache
    file_server
}
```

New schema: add the next `db/migrations/00N_*.sql` and bump `SCHEMA_VERSION` in `accounts_pg.py`.
Local database for tests: `sh server/db/dev_db.sh`, then the `export` lines it prints. On Windows, without
installing PostgreSQL: see `server/db/dev_db_windows.py` (embedded PostgreSQL in a `.venv`), then
`eval "$(.venv/Scripts/python.exe server/db/dev_db_windows.py --env-only)"` and run the tests. `test_push.py`
needs no database.

Tests: `python3 server/test_relay.py`, `test_accounts.py`, `test_crypto_box.py`, `test_records.py`,
`test_rules.py`, `test_backups.py`, `test_deploy_files.py`, `test_sign_apk.py`, and with the local database
`DEDOOM_TEST_STORE=postgres python3 server/test_accounts.py` and `python3 server/test_api.py`.
`server/test_server.py` serves the account routes on an in-memory store for tests that need a running
server (needs fastapi and uvicorn; never deployed).
