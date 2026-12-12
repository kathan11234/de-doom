-- 007: Firebase push tokens and private tasks (plan docs/2026-12-12-postgres-firebase-plan.md).

-- One Firebase Cloud Messaging token per signed-in session. Signing out revokes the session, and
-- pushes only go to live sessions (push.py); deleting the session or the account removes the token.
-- A token moves to the newest session that registers it (the same phone signing in again): the old
-- row is deleted, never re-owned.
CREATE TABLE dedoom.push_tokens (
    session_id bigint      PRIMARY KEY REFERENCES dedoom.sessions (id) ON DELETE CASCADE,
    account_id bigint      NOT NULL REFERENCES dedoom.accounts (id) ON DELETE CASCADE,
    -- (PostgreSQL patterns allow at most 255 repeats, so the length is checked apart.)
    token      text        NOT NULL CONSTRAINT push_tokens_token_format CHECK (token ~ '^[A-Za-z0-9_:.-]+$'
                               AND char_length(token) BETWEEN 20 AND 4096),
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX push_tokens_one_session_per_token ON dedoom.push_tokens (token);
CREATE INDEX push_tokens_by_account ON dedoom.push_tokens (account_id);

-- "My Tasks": the person's own checklist. Never shown to the partner, never read by the rules.
-- Title and note are encrypted like every other free text (crypto_box.py).
CREATE TABLE dedoom.private_tasks (
    account_id bigint      NOT NULL REFERENCES dedoom.accounts (id) ON DELETE CASCADE,
    id         text        NOT NULL CONSTRAINT private_tasks_id_format CHECK (id ~ '^[A-Za-z0-9_.:-]{1,64}$'),
    title      bytea       NOT NULL,
    note       bytea,
    day        date        NOT NULL,
    done       boolean     NOT NULL DEFAULT false,
    done_at    timestamptz,
    client_at  timestamptz,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    rev        bigint      NOT NULL DEFAULT nextval('dedoom.rev_seq'),
    imported   boolean     NOT NULL DEFAULT false,
    PRIMARY KEY (account_id, id)
);
CREATE INDEX private_tasks_by_rev ON dedoom.private_tasks (account_id, rev);

GRANT SELECT, INSERT, DELETE ON dedoom.push_tokens TO dedoom_app;
GRANT UPDATE (token, updated_at) ON dedoom.push_tokens TO dedoom_app;
GRANT SELECT, INSERT, DELETE ON dedoom.private_tasks TO dedoom_app;
GRANT UPDATE (title, note, day, done, done_at, client_at, updated_at, rev) ON dedoom.private_tasks TO dedoom_app;
