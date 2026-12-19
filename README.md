# de-doom

An Android app that gets you off your phone at night and out of bed in the morning.
Two partners keep each other accountable.

- **Night:** after your bedtime, chosen apps and sites lock and the screen turns black & white.
- **Morning:** a quiet alarm, then walk 60 steps to unlock.
- **Partner:** see each other's day, appeal broken rules, pick each other's penalties.
- **Account:** optional sign-in with an encrypted backup of the app's data.

## Build

```
./gradlew assembleDebug
```

The APK is in `app/build/outputs/apk/debug/`. The app ID is `com.dedoom.app.spaceqa`
(`-Pdedoom.appIdSuffix=` builds plain `com.dedoom.app`). For partner sync and accounts, first add
`dedoom.server=https://your-server/dedoom` to `local.properties`.

On the phone, open **Setup** and finish every step. Black & white needs one `adb shell pm grant`
command over USB; Setup shows it with the right app ID.

Tests: `PYTHON=python3 ./gradlew testDebugUnitTest` (one test starts the real server).

## Server

Python 3.12, data in SQLite (relay, being retired) and PostgreSQL (accounts and app data).
The relay only sees data the phones encrypted. The API stores app data so it can apply the rules;
free text (notes, details, reasons) is encrypted in the database with the server's `data.key`.

**Relay** (links the two phones):

```
sudo mkdir -p /opt/dedoom && sudo cp server/relay.py /opt/dedoom/
sudo cp server/dedoom-relay.service /etc/systemd/system/ && sudo systemctl enable --now dedoom-relay
```

Caddy: `handle_path /dedoom/* { reverse_proxy 127.0.0.1:8770 }`.

**API** (accounts `/a/*` and app data `/v1/*`; one service on 127.0.0.1:8771, PostgreSQL behind it).
`dedoom-api.service` replaces `dedoom-accounts.service`. Design: `docs/2026-12-10-server-database-design.md`.

Owner first, off the server:
- Make the backup key pair: `age-keygen -o dedoom-backup.key` (keep that file off the server) and put
  the public line (`age-keygen -y dedoom-backup.key`) in `/etc/dedoom-accounts/backup.age.pub`.
- Choose an off-server copy: `DEDOOM_BACKUP_COPY=<rsync destination>` in `/etc/dedoom-accounts/backup.env`.
- After step 2, copy `/etc/dedoom-accounts/data.key` somewhere safe off the server. Without it the
  encrypted text columns are unreadable, in the database and in every dump.

Deploy, in this order:
1. Copy `api.py accounts.py accounts_pg.py crypto_box.py records.py rules.py links.py feed.py partner.py
   importer.py relay.py fcm.py push.py` and `db/` to `/opt/dedoom-accounts/`. Backups need `age` 1.3 or newer
   (the backup key is post-quantum, `age1pq1…`; Ubuntu's `age` 1.1 can't use it): the official release
   binary in `/usr/local/bin/age`.
2. `sh /opt/dedoom-accounts/db/provision.sh` (database, roles, `data.key`; secrets in `/etc/dedoom-accounts/`).
3. `python3 -I /opt/dedoom-accounts/db/migrate.py --dry-run`, then without `--dry-run`
   (as `dedoom_migrate`: set `DEDOOM_PG_MIGRATE` and `PGPASSFILE=/etc/dedoom-accounts/migrate.pgpass`).
4. Unpack the wheels pinned in `requirements-api.txt` into `/opt/dedoom-accounts/vendor/` (no pip on the
   server: `pip download --require-hashes --only-binary=:all: --python-version 3.12
   --platform manylinux2014_x86_64 -r requirements-api.txt -d wheels/` elsewhere, then
   `python3 -m zipfile -e <wheel> vendor/` for each).
5. Install `dedoom-api.service` and the `dedoom-accounts-backup`/`-cleanup` units from `server/`;
   `systemctl disable --now dedoom-accounts`, then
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
   install `dedoom-push.service`, `systemctl enable --now dedoom-push`, and check `journalctl -u dedoom-push`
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
cleanup run also starts `dedoom-backup-alert@.service`, which records it there.

**Download and app updates:** raise `versionCode` (and `versionName`) in `app/build.gradle.kts`, build
with `./gradlew assembleRelease`, then `sh tools/publish_apk.sh` (`DRY_RUN=1` first to check). It
uploads the APK to the server, which re-signs it with the de-doom release key, writes
`de-doom-update.json` and puts both in `/var/www/dedoom/`. It refuses a `versionCode` that isn't higher
than the one already published. Installed apps read that list from the server set in Partner link, a few
times a day in the background, and show "de-doom update ready"; the user taps install and Android asks to
confirm, then updates the app in place (same app, data kept). Any computer can build a release: the
signing key lives only on the server (`/etc/dedoom-signing`, see `server/apk-signing/dedoom-sign-apk`).
Since 0.2.5 every APK carries the rotation proof from the old debug key to the release key, so phones on
an old debug-signed build move to the release key with their next update. After that, a debug-signed
build can't be installed over it by hand (`adb install`): publish it instead. See docs/RELEASING.md.
To install by hand, share `https://<host>/dedoom/download/de-doom.apk` (always the newest).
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
`test_rules.py`, and with the local database `DEDOOM_TEST_STORE=postgres python3 server/test_accounts.py`
and `python3 server/test_api.py`.
