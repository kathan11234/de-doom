-- 003: older backup versions, a security event log, and the phone and last use per session.

-- Older backups: when a phone saves a new backup, the one it replaces moves here. The service
-- keeps the newest 3 per account (and the daily cleanup re-checks that).
CREATE TABLE dedoom.backup_versions (
    account_id  bigint      NOT NULL REFERENCES dedoom.accounts (id) ON DELETE CASCADE,
    rev         bigint      NOT NULL CONSTRAINT backup_versions_rev_positive CHECK (rev >= 1),
    blob        text        NOT NULL CONSTRAINT backup_versions_blob_format
                            CHECK (octet_length(blob) BETWEEN 1 AND 716800 AND blob ~ '^[A-Za-z0-9_-]+$'),
    saved_at    timestamptz NOT NULL,
    replaced_at timestamptz NOT NULL,
    PRIMARY KEY (account_id, rev),
    CONSTRAINT backup_versions_replaced_after_saved CHECK (replaced_at >= saved_at)
);
ALTER TABLE dedoom.backup_versions ALTER COLUMN blob SET STORAGE EXTERNAL;

-- Security events. No secrets, no usernames; addresses cut to /24 (IPv4) or /48 (IPv6).
-- When an account is deleted its events stay for their 90 days, no longer linked to anyone.
CREATE TABLE dedoom.auth_events (
    id         bigint      GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    account_id bigint      REFERENCES dedoom.accounts (id) ON DELETE SET NULL,
    at         timestamptz NOT NULL,
    kind       text        NOT NULL CONSTRAINT auth_events_kind CHECK (kind IN (
                   'signup', 'login', 'login_failed', 'recover', 'recover_failed', 'locked', 'verify_failed',
                   'password_changed', 'recovery_changed', 'logout', 'signed_out_others', 'deleted')),
    ip_prefix  cidr        CONSTRAINT auth_events_ip_coarse CHECK (ip_prefix IS NULL
                   OR (family(ip_prefix) = 4 AND masklen(ip_prefix) <= 24)
                   OR (family(ip_prefix) = 6 AND masklen(ip_prefix) <= 48))
);
CREATE INDEX auth_events_by_account ON dedoom.auth_events (account_id, at);
CREATE INDEX auth_events_by_time ON dedoom.auth_events (at);

-- Sessions: which phone (model name the app sends) and when it was last used (updated at most
-- hourly), so the app can show "signed in on" and sign out other phones.
ALTER TABLE dedoom.sessions
    ADD COLUMN device text CONSTRAINT sessions_device_format CHECK (device ~ '^[A-Za-z0-9 ._()+-]{1,40}$'),
    ADD COLUMN last_used_at timestamptz;
UPDATE dedoom.sessions SET last_used_at = created_at;
ALTER TABLE dedoom.sessions
    ALTER COLUMN last_used_at SET NOT NULL,
    ADD CONSTRAINT sessions_used_after_start CHECK (last_used_at >= created_at);
CREATE INDEX sessions_by_expiry ON dedoom.sessions (expires_at);

GRANT SELECT, INSERT, DELETE ON dedoom.backup_versions TO dedoom_app;
GRANT SELECT, INSERT, DELETE ON dedoom.auth_events TO dedoom_app;
GRANT UPDATE (last_used_at) ON dedoom.sessions TO dedoom_app;
