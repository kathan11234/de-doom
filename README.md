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

Python 3.11, data in SQLite (relay) and PostgreSQL (accounts). The server only ever sees
encrypted data: the phones encrypt with keys the server never gets.

**Relay** (links the two phones):

```
sudo mkdir -p /opt/dedoom && sudo cp server/relay.py server/accounts.py /opt/dedoom/
sudo cp server/dedoom-relay.service /etc/systemd/system/ && sudo systemctl enable --now dedoom-relay
```

Caddy: `handle_path /dedoom/* { reverse_proxy 127.0.0.1:8770 }`.

**Accounts** (optional; its own service on 127.0.0.1:8771, the relay doesn't need it):

1. Copy `relay.py`, `accounts.py`, `accounts_pg.py` and `db/` to `/opt/dedoom-accounts/`.
   Unpack the wheels pinned in `requirements-accounts.txt` into `/opt/dedoom-accounts/vendor/`.
2. `sh /opt/dedoom-accounts/db/provision.sh` (database, roles, secrets in `/etc/dedoom-accounts/`).
3. `python3 -I /opt/dedoom-accounts/db/migrate.py --dry-run`, then without `--dry-run`
   (as `dedoom_migrate`: set `DEDOOM_PG_MIGRATE` and `PGPASSFILE=/etc/dedoom-accounts/migrate.pgpass`).
4. Install the `dedoom-accounts*` units from `server/`, then
   `systemctl enable --now dedoom-accounts dedoom-accounts-backup.timer dedoom-accounts-cleanup.timer`.
5. Caddy, before the relay block:
   ```
   handle /dedoom/a/* {
       uri strip_prefix /dedoom
       reverse_proxy 127.0.0.1:8771
   }
   ```

Check: `curl -s http://127.0.0.1:8770/health` and `curl -s http://127.0.0.1:8771/a/health`.
New schema: add the next `db/migrations/00N_*.sql` and bump `SCHEMA_VERSION` in `accounts_pg.py`.

Tests: `python3 server/test_relay.py` and `python3 server/test_accounts.py`.
