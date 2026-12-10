# Account service: operations

The account service handles sign-in and phone-encrypted backups: the latest backup per account plus the 3 before it. It runs as its own systemd service, next to the partner relay, and stores data in its own PostgreSQL database. The relay and its data are not touched.

```
phone ──HTTPS──▶ Caddy ── /dedoom/a/* ──▶ dedoom-accounts (127.0.0.1:8771) ──▶ PostgreSQL db dedoom_accounts
                        └─ /dedoom/*   ──▶ dedoom-relay    (127.0.0.1:8770)    (local only)
```

- The phone never talks to the database, and never sends its password. See `accounts.py` for the crypto.
- The server stores:
  - a scrypt hash of each proof;
  - wrapped keys and backups that only the phone can decrypt;
  - session tokens as SHA-256 hashes;
  - per session, the phone's model name and when it was last used (updated at most hourly);
  - a log of security events (sign-ins, failed tries, lockouts, resets, sign-outs, deletions). The log holds no secrets and no usernames; addresses are cut to /24 (IPv4) or /48 (IPv6), and events are kept 90 days.

## Pieces

| File | What it is |
|---|---|
| `relay.py` | HTTP front. The service runs it with `DEDOOM_RELAY=off`, so only the account routes are served. The in-memory store is refused unless `DEDOOM_TEST=1`, so real data only ever lives in PostgreSQL. |
| `accounts.py` | The rules: limits, lockouts, sessions, revisions. Also `MemoryStore` for tests. |
| `accounts_pg.py` | PostgreSQL store. Uses a pool of at most 4 connections, one transaction per change, row locks. Also the cleanup job (`accounts_pg.py cleanup`). |
| `db/migrations/NNN_*.sql` | Versioned schema. Never edit an applied file; add the next number. |
| `db/migrate.py` | Applies migrations as `dedoom_migrate`. Supports `--status` and `--dry-run`. Refuses edited files. |
| `db/provision.sh` | Creates the database, both roles and the root-only secret files. Idempotent. |
| `db/backup.sh`, `db/restore_check.sh` | Daily dump, and a restore test into a throwaway database. |
| `dedoom-accounts.service`, `dedoom-accounts-backup.{service,timer}`, `dedoom-accounts-cleanup.{service,timer}` | systemd units. The backup runs daily at 03:17 and the cleanup daily at 03:47. |
| `requirements-accounts.txt` | Pinned, hashed, pure-Python driver (psycopg 3 + pool). Unpacked into `vendor/`, because the server has no pip. |

## Roles and limits

- **`dedoom_migrate`**: owns schema `dedoom`. Used only by `migrate.py` and `pg_dump`. At most 2 connections.
- **`dedoom_app`**: the service.
  - Can read and write rows. Updates are limited to specific columns. It can't delete backups or credentials directly; those only go when the whole account is deleted.
  - Can't change the schema or the migration history.
  - At most 6 connections. Timeouts: 5 s per statement, 3 s per lock, 15 s idle in a transaction.
- **Database access:** no other role can connect to the database. PostgreSQL itself listens only on localhost.
- **Secrets:** stored in `/etc/dedoom-accounts/` (root, 0700). The service receives its password through systemd `LoadCredential`, and it is never logged.
- **Service limits** (systemd):
  - MemoryMax 160M, TasksMax 48, CPUQuota 60%.
  - Network: localhost only (`IPAddressAllow=localhost`).
  - Full sandbox: `systemd-analyze security` rates it 1.8.
- **Request limits:**
  - At most 24 requests at once (`DEDOOM_MAX_REQUESTS`); more get a quick 503.
  - At most 2 password checks at once (`DEDOOM_KDF_CONCURRENCY`, about 16 MB each); more get 503 "busy".
  - Per IP: 30 sign-in tries per 10 minutes and 5 new accounts per hour.
  - Per account: 4 free wrong tries, then waits from 1 minute, doubling, up to 1 hour.

## Install (as root, on the server)

1. Copy `relay.py`, `accounts.py`, `accounts_pg.py` and `db/` to `/opt/dedoom-accounts/`. Unpack the three pinned wheels into `/opt/dedoom-accounts/vendor/`.
2. `sh /opt/dedoom-accounts/db/provision.sh`
3. Run migrations:
   ```
   export DEDOOM_PG_MIGRATE="host=127.0.0.1 port=5432 dbname=dedoom_accounts user=dedoom_migrate" PGPASSFILE=/etc/dedoom-accounts/migrate.pgpass
   python3 -I /opt/dedoom-accounts/db/migrate.py --dry-run
   python3 -I /opt/dedoom-accounts/db/migrate.py
   ```
4. Install the five units, then:
   ```
   systemctl daemon-reload
   systemctl enable --now dedoom-accounts dedoom-accounts-backup.timer dedoom-accounts-cleanup.timer
   ```
   Check with `curl -s http://127.0.0.1:8771/a/health`.
5. Caddy. Back up the Caddyfile first. Then, inside the existing site and **before** `handle_path /dedoom/* {`, add:
   ```
   handle /dedoom/a/* {
       uri strip_prefix /dedoom
       reverse_proxy 127.0.0.1:8771
   }
   ```
   Then `caddy validate --config /etc/caddy/Caddyfile`, then `systemctl reload caddy` (a graceful reload, not a restart).
   Check that `…/dedoom/health` (the relay) and `…/dedoom/a/health` (the account service) both answer 200.

## Operate

- **Health:** `GET /dedoom/a/health` returns `{"ok": true, "store": "postgres"}`. It answers 503 if the database or the schema version is wrong.
- **New schema:**
  1. Add `db/migrations/00N_name.sql`, and bump `SCHEMA_VERSION` in `accounts_pg.py`.
  2. Run `--dry-run`, then apply.
  3. Then deploy the code.
- **Cleanup** (daily timer), as the runtime role:
  - deletes expired sessions, and revoked ones after 7 days;
  - deletes security events after 90 days;
  - deletes any backup versions beyond the 3 kept.
- **Deleted accounts:** they disappear from the live database at once, but stay in the daily dump files for up to 14 days, until those age out.
- **Backups:** a daily timer writes `/var/backups/dedoom-accounts/*.dump` (root only, newest 14 kept).
  - To test one: `db/restore_check.sh <file>`. It restores into `dedoom_accounts_restorecheck`, compares counts and checksums with the live database, and drops the copy.
  - Keep a copy off the server too. If the database is lost, every user loses their backup.
- **Rollback:**
  1. Put the saved Caddyfile back, then `systemctl reload caddy`.
  2. `systemctl disable --now dedoom-accounts dedoom-accounts-backup.timer`.
  3. The relay doesn't depend on any of this.
- **Tests on the real database** (as the runtime role). Test accounts get a random prefix, and only those accounts are deleted afterwards:
  ```
  DEDOOM_TEST_STORE=postgres DEDOOM_PG="host=127.0.0.1 port=5432 dbname=dedoom_accounts user=dedoom_app sslmode=disable" \
    DEDOOM_PG_PASSWORD_FILE=/etc/dedoom-accounts/db-app.password python3 -I test_accounts.py
  ```
