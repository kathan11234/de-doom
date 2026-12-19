-- 008: partner controls (app ControlsCore.kt). Linking is enough: an area without a row is Change
-- directly (epoch 'link'), every change with a reason. Each person may set, per area, Off, Ask me
-- first or Change directly for their linked partner. Turning an area on again from Off gives it a new
-- epoch, so a change made under earlier access is refused.
-- Rows belong to one link: ending the link deletes them (links.end), and refuses open changes.

CREATE TABLE dedoom.partner_permissions (
    link_id    bigint      NOT NULL REFERENCES dedoom.links (id) ON DELETE CASCADE,
    owner_id   bigint      NOT NULL REFERENCES dedoom.accounts (id) ON DELETE CASCADE,
    area       text        NOT NULL CONSTRAINT partner_permissions_area CHECK (area IN
                               ('night', 'bedtime', 'alarms', 'workout', 'study', 'limits', 'exceptions', 'unlock')),
    level      text        NOT NULL CONSTRAINT partner_permissions_level CHECK (level IN ('off', 'ask', 'direct')),
    epoch      text        NOT NULL CONSTRAINT partner_permissions_epoch CHECK (epoch ~ '^[A-Za-z0-9]{4,24}$'),
    updated_at timestamptz NOT NULL DEFAULT now(),
    rev        bigint      NOT NULL DEFAULT nextval('dedoom.rev_seq'),
    PRIMARY KEY (link_id, owner_id, area)
);
CREATE INDEX partner_permissions_by_owner ON dedoom.partner_permissions (owner_id);

-- A partner's change to the owner's settings, with the access it was made under. The server checks
-- the owner's permission when it arrives and again when the owner approves it. Status: wait (Ask me
-- first), sent (Change directly: the owner's phone applies it), ok (applied), no (declined), rej
-- (refused, with why). Data and reason are encrypted like every other free text (crypto_box.py).
CREATE TABLE dedoom.partner_controls (
    id         text        PRIMARY KEY CONSTRAINT partner_controls_id_format CHECK (id ~ '^[A-Za-z0-9]{6,40}$'),
    link_id    bigint      REFERENCES dedoom.links (id) ON DELETE SET NULL,
    actor_id   bigint      NOT NULL REFERENCES dedoom.accounts (id) ON DELETE CASCADE,
    target_id  bigint      REFERENCES dedoom.accounts (id) ON DELETE CASCADE,
    area       text        NOT NULL CONSTRAINT partner_controls_area CHECK (area IN
                               ('night', 'bedtime', 'alarms', 'workout', 'study', 'limits', 'exceptions', 'unlock')),
    op         text        NOT NULL CONSTRAINT partner_controls_op CHECK (op ~ '^[a-z]{1,16}\.[a-z]{1,16}$'),
    epoch      text        NOT NULL CONSTRAINT partner_controls_epoch CHECK (epoch ~ '^[A-Za-z0-9]{4,24}$'),
    data       bytea,
    reason     bytea       NOT NULL,
    status     text        NOT NULL CONSTRAINT partner_controls_status CHECK (status IN ('wait', 'sent', 'ok', 'no', 'rej')),
    why        text        CONSTRAINT partner_controls_why CHECK (why ~ '^[a-z_]{1,32}$'),
    applies    bytea,
    client_at  timestamptz,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    rev        bigint      NOT NULL DEFAULT nextval('dedoom.rev_seq')
);
CREATE INDEX partner_controls_by_actor ON dedoom.partner_controls (actor_id, rev);
CREATE INDEX partner_controls_by_target ON dedoom.partner_controls (target_id, rev);

GRANT SELECT, INSERT, DELETE ON dedoom.partner_permissions TO dedoom_app;
GRANT UPDATE (level, epoch, updated_at, rev) ON dedoom.partner_permissions TO dedoom_app;
GRANT SELECT, INSERT ON dedoom.partner_controls TO dedoom_app;
GRANT UPDATE (status, why, applies, updated_at, rev, link_id, target_id) ON dedoom.partner_controls TO dedoom_app;
