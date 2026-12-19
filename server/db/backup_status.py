"""
The backup status file the owner's app reads through GET /a/backup-status (account_routes.py).

    python3 -I backup_status.py success [--file NAME] [--warning TEXT]   # backup.sh, after a backup
    python3 -I backup_status.py failure TEXT [--unless-recent SECONDS]   # backup.sh, or the
                                                                          # dedoom-backup-alert@ unit

File: DEDOOM_BACKUP_STATUS_FILE, default /var/lib/dedoom-accounts/backup-status.json, readable by
all (the API runs as a dynamic user): only times (ms since 1970), a dump's file name and a short error
text, never data. --unless-recent skips a failure when one was recorded that recently (backup.sh
already wrote the more specific reason before its unit's alert runs). Standard library only.
"""
import argparse
import json
import os
import sys
import time

PATH = os.environ.get("DEDOOM_BACKUP_STATUS_FILE", "/var/lib/dedoom-accounts/backup-status.json")
FIELDS = ("last_success_at", "last_failure_at", "last_error", "last_file", "last_warning")
MAX_TEXT = 200


def short(text):
    text = "".join(c if c.isprintable() else " " for c in str(text)).strip()
    return text[:MAX_TEXT] or None


def read(path=PATH):
    """The status, every field present (None when unknown). A missing or broken file reads as empty."""
    try:
        with open(path, encoding="utf-8") as f:
            data = json.load(f)
    except (OSError, ValueError):
        data = {}
    if not isinstance(data, dict):
        data = {}
    return {k: data.get(k) for k in FIELDS}


def write(status, path=PATH):
    d = os.path.dirname(path) or "."
    if not os.path.isdir(d):
        os.makedirs(d, mode=0o755, exist_ok=True)
    tmp = f"{path}.{os.getpid()}.part"
    with open(tmp, "w", encoding="utf-8", newline="\n") as f:
        json.dump(status, f, indent=1, sort_keys=True)
        f.write("\n")
    os.chmod(tmp, 0o644)  # backup.sh runs with umask 077; the API (another user) must read it
    os.replace(tmp, path)


def main(argv=None):
    ap = argparse.ArgumentParser()
    sub = ap.add_subparsers(dest="what", required=True)
    ok = sub.add_parser("success")
    ok.add_argument("--file")
    ok.add_argument("--warning")
    bad = sub.add_parser("failure")
    bad.add_argument("text")
    bad.add_argument("--unless-recent", type=int, default=0)
    args = ap.parse_args(argv)
    now = int(time.time() * 1000)
    status = read()
    if args.what == "success":
        status.update(last_success_at=now, last_file=short(args.file) if args.file else None,
                      last_warning=short(args.warning) if args.warning else None)
    else:
        last = status["last_failure_at"]
        if args.unless_recent and isinstance(last, int) and now - last < args.unless_recent * 1000:
            print("failure already recorded", file=sys.stderr)
            return
        status.update(last_failure_at=now, last_error=short(args.text))
        print(f"backup status: failure recorded: {status['last_error']}", file=sys.stderr)
    write(status)


if __name__ == "__main__":
    main()
