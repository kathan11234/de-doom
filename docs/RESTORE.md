# Restoring the de-doom server from a backup

For the owner. This guide brings the accounts database back after the server or its disk is lost, or to
check that a backup can be restored. Everything on the phones (settings, routines, logs, private tasks)
stays on the phones and is not part of this restore.

## What you need, kept off the server

Keep both of these somewhere other than the server, such as a password manager or an offline drive. **If
you lose either one, the backups are useless.**

| Item | What it is | Where it lives on the server |
|------|------------|------------------------------|
| **age identity** | The private key for `backup.age.pub`. Each backup is encrypted to that public key. | Never on the server. |
| **data.key** | The key that seals free text inside the database (`crypto_box.py`). Its format is `<key id> <base64url of 32 bytes>`. | `/etc/dedoom-accounts/data.key` |

Also note down the owner's username. It goes in `/etc/dedoom-accounts/owner` (`api.py` won't start
without that file).

## Where the backups are

- On the server, `backup.sh` runs every day at 03:17, give or take up to 20 minutes, through
  `dedoom-accounts-backup.timer`. It writes `/var/backups/dedoom-accounts/dedoom_accounts-<UTC time>.dump.age`,
  with a `.dump.age.sums` file next to each dump, and keeps the newest 14.
- An off-server copy is only made if `/etc/dedoom-accounts/backup.env` sets `DEDOOM_BACKUP_COPY`, an rsync
  destination. Without it, each run records a warning in `/var/lib/dedoom-accounts/backup-status.json`
  (`last_warning`), but the app shows only failed or missing backups. The planned copy to a private GitHub
  repository is not set up yet.
- The `.sums` file is not encrypted. It holds only row counts and checksums, no content.

## 1. Check a backup (any time, nothing changes)

Run this on the server as root. It restores the dump into a throwaway database, compares it with the
`.sums` file and then drops that database. The live database is not touched.

```sh
# Decrypt where the age identity is (copy it in only for this, then delete it):
age -d -i /path/to/identity -o /root/check.dump /var/backups/dedoom-accounts/<name>.dump.age
sh /opt/dedoom-accounts/db/restore_check.sh /root/check.dump /var/backups/dedoom-accounts/<name>.dump.age.sums
rm -f /root/check.dump
```

`RESTORE CHECK OK` means the counts and checksums match. You need age 1.3 or newer, because the backup
key is post-quantum (`age1pq1…`).

## 2. Restore onto a new server, in this order

1. **Install** PostgreSQL, Python 3, `age` 1.3 or newer (as `/usr/local/bin/age`), rsync and a checkout
   of this repository. Put the vendor wheels in `/opt/dedoom-accounts/vendor`, as in the README "Deploy"
   section.
2. **Put data.key back first**, before anything else creates a new one:
   ```sh
   install -d -m 700 /etc/dedoom-accounts
   install -m 600 /path/to/saved/data.key /etc/dedoom-accounts/data.key
   ```
   `provision.sh` makes a new key only when this file is missing. Rows sealed with the old key can't be
   read with a new one.
3. **Provision** the database and its two roles. This also writes new role passwords; the old ones
   aren't needed.
   ```sh
   sh server/db/provision.sh
   ```
4. **Put the owner's other files back** in `/etc/dedoom-accounts`:
   - `owner`: the owner's username.
   - `backup.age.pub`: the public key that matches your identity.
   - `backup.env`: optional, sets `DEDOOM_BACKUP_COPY`.
5. **Copy the newest backup** (`.dump.age` and its `.sums`) from wherever the off-server copy is. Then
   decrypt it and check it as in step 1.
6. **Restore it** into the real database, as postgres. The roles in the dump already exist after step 3:
   ```sh
   sudo -u postgres pg_restore --dbname=dedoom_accounts --clean --if-exists --exit-on-error /root/check.dump
   rm -f /root/check.dump
   ```
7. **Deploy.** This runs the migrations newer than the backup, checks the schema version, installs the
   units and starts the API:
   ```sh
   sudo sh server/deploy.sh
   ```
   It finishes once `/a/health` says `"ok": true`.
8. **Turn the backups back on**, run one now, and check the status:
   ```sh
   systemctl enable --now dedoom-accounts-backup.timer
   systemctl start dedoom-accounts-backup.service
   cat /var/lib/dedoom-accounts/backup-status.json
   ```

Phones stay signed in, because their sessions are in the restored database. Anything a phone saved
after the backup was made is on that phone, and its next automatic backup uploads it again.

## Don't

- Don't run `provision.sh` before data.key is back in place.
- Don't leave the age identity or a decrypted `.dump` on the server.
- Never put backups, data.key or the identity in the public de-doom repository.
