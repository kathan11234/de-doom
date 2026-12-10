-- 005: partner links, what partners do about each other's records, the change feed, the
-- enforcing device, sliding sessions and the one-time import (design doc sections 6, 7, 10, 12).

-- A link lets two people see each other's partner-visible records from started_at until
-- ended_at. History stays with each person; the link only grants a view of it.
CREATE TABLE dedoom.links (
    id         bigint      GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    started_at timestamptz NOT NULL,
    ended_at   timestamptz,
    ended_by   bigint      REFERENCES dedoom.accounts (id) ON DELETE SET NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT links_end_after_start CHECK (ended_at IS NULL OR ended_at >= started_at)
);

CREATE TABLE dedoom.link_members (
    link_id    bigint  NOT NULL REFERENCES dedoom.links (id) ON DELETE CASCADE,
    account_id bigint  NOT NULL REFERENCES dedoom.accounts (id) ON DELETE CASCADE,
    active     boolean NOT NULL,
    PRIMARY KEY (link_id, account_id)
);
-- One active link per person.
CREATE UNIQUE INDEX one_active_link ON dedoom.link_members (account_id) WHERE active;

-- Invite codes, stored as SHA-256 only.
CREATE TABLE dedoom.link_invites (
    code_hash    bytea       PRIMARY KEY CONSTRAINT link_invites_hash_len CHECK (octet_length(code_hash) = 32),
    from_account bigint      NOT NULL REFERENCES dedoom.accounts (id) ON DELETE CASCADE,
    created_at   timestamptz NOT NULL DEFAULT now(),
    expires_at   timestamptz NOT NULL,
    used_at      timestamptz,
    CONSTRAINT link_invites_expiry_after_start CHECK (expires_at > created_at)
);
CREATE INDEX link_invites_by_account ON dedoom.link_invites (from_account);

-- What a partner did about the other's records. The server applies each one to the target's
-- rows in the same transaction (partner.py). Ids come from the actor's phone, so a retried
-- send is recognised. Gone with either account.
CREATE TABLE dedoom.partner_actions (
    id            text        PRIMARY KEY CONSTRAINT partner_actions_id_format CHECK (id ~ '^[A-Za-z0-9_.:-]{1,64}$'),
    link_id       bigint      REFERENCES dedoom.links (id) ON DELETE SET NULL,
    actor_id      bigint      NOT NULL REFERENCES dedoom.accounts (id) ON DELETE CASCADE,
    target_id     bigint      REFERENCES dedoom.accounts (id) ON DELETE CASCADE,
    kind          text        NOT NULL CONSTRAINT partner_actions_kind CHECK (kind IN ('decision', 'pick', 'end_early', 'grant', 'flag')),
    target_record text        CONSTRAINT partner_actions_target_format CHECK (target_record ~ '^[A-Za-z0-9_.:-]{1,64}$'),
    approve       boolean,
    option_ids    text[]      CONSTRAINT partner_actions_option_ids CHECK (cardinality(option_ids) <= 10),
    minutes       integer     CONSTRAINT partner_actions_minutes CHECK (minutes BETWEEN 0 AND 1440),
    cutoff_min    integer     CONSTRAINT partner_actions_cutoff_min CHECK (cutoff_min BETWEEN -1 AND 1439),
    day           date,
    rule          text        CONSTRAINT partner_actions_rule CHECK (rule IN ('wake', 'college', 'workout', 'study', 'cutoff', 'app_off')),
    note          bytea,
    client_at     timestamptz,
    created_at    timestamptz NOT NULL DEFAULT now(),
    updated_at    timestamptz NOT NULL DEFAULT now(),
    rev           bigint      NOT NULL DEFAULT nextval('dedoom.rev_seq'),
    imported      boolean     NOT NULL DEFAULT false
);
CREATE INDEX partner_actions_by_actor ON dedoom.partner_actions (actor_id, rev);
CREATE INDEX partner_actions_by_target ON dedoom.partner_actions (target_id, rev);

-- The change feed: one row per write per audience (the owner, and the active partner for
-- partner-visible records). Phones read "everything after seq N" and fetch current rows.
CREATE TABLE dedoom.changes (
    seq         bigint      GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    audience_id bigint      NOT NULL REFERENCES dedoom.accounts (id) ON DELETE CASCADE,
    owner_id    bigint      NOT NULL REFERENCES dedoom.accounts (id) ON DELETE CASCADE,
    tbl         text        NOT NULL CONSTRAINT changes_tbl_format CHECK (tbl ~ '^[a-z_]{1,32}$'),
    record_key  text        NOT NULL CONSTRAINT changes_key_len CHECK (char_length(record_key) <= 200),
    at          timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX changes_by_audience ON dedoom.changes (audience_id, seq);

-- The one session whose phone judges the day and writes judged data.
ALTER TABLE dedoom.accounts
    ADD COLUMN enforcer_session bigint REFERENCES dedoom.sessions (id) ON DELETE SET NULL,
    ADD COLUMN import_pair_hash bytea CONSTRAINT accounts_import_pair_hash_len CHECK (octet_length(import_pair_hash) = 32),
    ADD COLUMN import_paired_at timestamptz,
    ADD COLUMN imported_at      timestamptz;
CREATE INDEX accounts_by_import_pair ON dedoom.accounts (import_pair_hash) WHERE import_pair_hash IS NOT NULL;

GRANT UPDATE (enforcer_session, import_pair_hash, import_paired_at, imported_at) ON dedoom.accounts TO dedoom_app;
-- Sessions now slide: each use pushes expires_at forward (capped at a year from sign-in).
GRANT UPDATE (expires_at) ON dedoom.sessions TO dedoom_app;
GRANT SELECT, INSERT ON dedoom.links, dedoom.link_members, dedoom.partner_actions, dedoom.changes TO dedoom_app;
GRANT UPDATE (ended_at, ended_by) ON dedoom.links TO dedoom_app;
GRANT UPDATE (active) ON dedoom.link_members TO dedoom_app;
GRANT SELECT, INSERT, DELETE ON dedoom.link_invites TO dedoom_app;
GRANT UPDATE (used_at) ON dedoom.link_invites TO dedoom_app;
GRANT UPDATE (link_id, target_id) ON dedoom.partner_actions TO dedoom_app;
