-- 001: accounts, password and recovery credentials, revocable sessions, encrypted backups.
--
-- Runs as the migration role, which owns schema "dedoom". The runtime role (dedoom_app) gets
-- only the row access the service needs, column by column where it updates.
-- Nothing here is readable as plain text: hashes are scrypt of a proof the phone derives,
-- wrapped keys and backups are encrypted on the phone, tokens are stored as SHA-256.

CREATE TABLE dedoom.accounts (
    id           bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    username     text        NOT NULL,
    created_at   timestamptz NOT NULL,
    fails        integer     NOT NULL DEFAULT 0,
    locked_until timestamptz,
    CONSTRAINT accounts_username_key UNIQUE (username),
    CONSTRAINT accounts_username_format CHECK (username ~ '^[a-z0-9][a-z0-9_.-]{2,31}$'),
    CONSTRAINT accounts_fails_range CHECK (fails BETWEEN 0 AND 1000000)
);

-- The password: scrypt(salt, proof) and the backup key wrapped by the phone.
CREATE TABLE dedoom.credentials (
    account_id  bigint      PRIMARY KEY REFERENCES dedoom.accounts (id) ON DELETE CASCADE,
    kdf         text        NOT NULL DEFAULT 'scrypt:n=16384,r=8,p=1',
    salt        bytea       NOT NULL CONSTRAINT credentials_salt_len CHECK (octet_length(salt) = 16),
    hash        bytea       NOT NULL CONSTRAINT credentials_hash_len CHECK (octet_length(hash) = 32),
    wrapped_key text        NOT NULL CONSTRAINT credentials_wrapped_format CHECK (wrapped_key ~ '^[A-Za-z0-9_-]{16,256}$'),
    changed_at  timestamptz NOT NULL
);

-- The recovery code works like a second password, with its own wrapped copy of the key.
CREATE TABLE dedoom.recovery (
    account_id  bigint      PRIMARY KEY REFERENCES dedoom.accounts (id) ON DELETE CASCADE,
    kdf         text        NOT NULL DEFAULT 'scrypt:n=16384,r=8,p=1',
    salt        bytea       NOT NULL CONSTRAINT recovery_salt_len CHECK (octet_length(salt) = 16),
    hash        bytea       NOT NULL CONSTRAINT recovery_hash_len CHECK (octet_length(hash) = 32),
    wrapped_key text        NOT NULL CONSTRAINT recovery_wrapped_format CHECK (wrapped_key ~ '^[A-Za-z0-9_-]{16,256}$'),
    changed_at  timestamptz NOT NULL
);

CREATE TABLE dedoom.sessions (
    id         bigint      GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    account_id bigint      NOT NULL REFERENCES dedoom.accounts (id) ON DELETE CASCADE,
    token_hash bytea       NOT NULL CONSTRAINT sessions_token_hash_len CHECK (octet_length(token_hash) = 32),
    kind       text        NOT NULL CONSTRAINT sessions_kind CHECK (kind IN ('password', 'recovery')),
    created_at timestamptz NOT NULL,
    expires_at timestamptz NOT NULL,
    revoked_at timestamptz,
    CONSTRAINT sessions_token_hash_key UNIQUE (token_hash),
    CONSTRAINT sessions_expiry_after_start CHECK (expires_at > created_at),
    CONSTRAINT sessions_revoked_after_start CHECK (revoked_at IS NULL OR revoked_at >= created_at)
);
-- Session list per account (pruning, "sign out everywhere", cascade on delete).
CREATE INDEX sessions_by_account ON dedoom.sessions (account_id, created_at);

-- One client-encrypted backup per account. rev only moves forward, one step per save.
CREATE TABLE dedoom.backups (
    account_id bigint      PRIMARY KEY REFERENCES dedoom.accounts (id) ON DELETE CASCADE,
    rev        bigint      NOT NULL CONSTRAINT backups_rev_positive CHECK (rev >= 1),
    blob       text        NOT NULL CONSTRAINT backups_blob_format
                           CHECK (octet_length(blob) BETWEEN 1 AND 716800 AND blob ~ '^[A-Za-z0-9_-]+$'),
    updated_at timestamptz NOT NULL
);
-- Ciphertext doesn't compress; store it out of line without trying.
ALTER TABLE dedoom.backups ALTER COLUMN blob SET STORAGE EXTERNAL;

-- Runtime role: rows only, no schema changes, no access to migration history beyond reading it.
GRANT USAGE ON SCHEMA dedoom TO dedoom_app;
GRANT SELECT ON dedoom.schema_migrations TO dedoom_app;
GRANT SELECT, INSERT, DELETE ON dedoom.accounts TO dedoom_app;
GRANT UPDATE (fails, locked_until) ON dedoom.accounts TO dedoom_app;
GRANT SELECT, INSERT ON dedoom.credentials, dedoom.recovery TO dedoom_app;
GRANT UPDATE (salt, hash, wrapped_key, changed_at) ON dedoom.credentials, dedoom.recovery TO dedoom_app;
GRANT SELECT, INSERT, DELETE ON dedoom.sessions TO dedoom_app;
GRANT UPDATE (revoked_at) ON dedoom.sessions TO dedoom_app;
GRANT SELECT, INSERT ON dedoom.backups TO dedoom_app;
GRANT UPDATE (rev, blob, updated_at) ON dedoom.backups TO dedoom_app;
