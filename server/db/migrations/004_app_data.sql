-- 004: the app's own data, one table per record type (design doc section 7).
--
-- Every row belongs to one account and goes with it (ON DELETE CASCADE). Ids are made on the
-- phone. rev comes from one sequence for all tables: the API sets it on every write, and phones
-- ask for "everything newer than rev N" and send it back as base_rev to detect stale edits.
-- client_at is the phone's own clock, kept as history only; created_at/updated_at are the
-- server's. bytea columns hold free text encrypted by the API (crypto_box.py); the database
-- never sees the key. Enums are lowercase text with CHECK lists matching the Kotlin enums.

CREATE SEQUENCE dedoom.rev_seq AS bigint;

CREATE TABLE dedoom.profiles (
    account_id   bigint      PRIMARY KEY REFERENCES dedoom.accounts (id) ON DELETE CASCADE,
    display_name bytea,
    phone        bytea,
    client_at    timestamptz,
    created_at   timestamptz NOT NULL DEFAULT now(),
    updated_at   timestamptz NOT NULL DEFAULT now(),
    rev          bigint      NOT NULL DEFAULT nextval('dedoom.rev_seq'),
    imported     boolean     NOT NULL DEFAULT false
);

-- Minutes are minutes after midnight (0..1439); alarm_days are ISO weekdays 1..7.
CREATE TABLE dedoom.settings (
    account_id         bigint      PRIMARY KEY REFERENCES dedoom.accounts (id) ON DELETE CASCADE,
    tz                 text        CONSTRAINT settings_tz_format CHECK (tz ~ '^[A-Za-z0-9_+/-]{1,64}$'),
    wake_min           integer     CONSTRAINT settings_wake_min CHECK (wake_min BETWEEN 0 AND 1439),
    leave_min          integer     CONSTRAINT settings_leave_min CHECK (leave_min BETWEEN 0 AND 1439),
    noalarm_unlock_min integer     CONSTRAINT settings_noalarm_min CHECK (noalarm_unlock_min BETWEEN 0 AND 1439),
    alarm_days         integer[]   CONSTRAINT settings_alarm_days CHECK (cardinality(alarm_days) <= 7
                                       AND alarm_days <@ ARRAY[1, 2, 3, 4, 5, 6, 7]),
    cutoff_ramp        integer[]   CONSTRAINT settings_cutoff_ramp CHECK (cardinality(cutoff_ramp) <= 16
                                       AND 0 <= ALL (cutoff_ramp) AND 1439 >= ALL (cutoff_ramp)),
    ramp_start         date,
    install_day        date,
    lock_games         boolean,
    study_goal_min     integer     CONSTRAINT settings_study_goal CHECK (study_goal_min BETWEEN 0 AND 1440),
    college_min        integer     CONSTRAINT settings_college_min CHECK (college_min BETWEEN 0 AND 1439),
    college_lat        bytea,
    college_lng        bytea,
    college_since      date,
    workout_plan       jsonb       CONSTRAINT settings_workout_plan_size CHECK (octet_length(workout_plan::text) <= 8192),
    client_at          timestamptz,
    created_at         timestamptz NOT NULL DEFAULT now(),
    updated_at         timestamptz NOT NULL DEFAULT now(),
    rev                bigint      NOT NULL DEFAULT nextval('dedoom.rev_seq'),
    imported           boolean     NOT NULL DEFAULT false
);

CREATE TABLE dedoom.app_rules (
    account_id bigint      NOT NULL REFERENCES dedoom.accounts (id) ON DELETE CASCADE,
    package    text        NOT NULL CONSTRAINT app_rules_package_format CHECK (package ~ '^[A-Za-z0-9_.]{1,255}$'),
    mode       text        NOT NULL CONSTRAINT app_rules_mode CHECK (mode IN ('soft', 'hard')),
    client_at  timestamptz,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    rev        bigint      NOT NULL DEFAULT nextval('dedoom.rev_seq'),
    imported   boolean     NOT NULL DEFAULT false,
    PRIMARY KEY (account_id, package)
);

CREATE TABLE dedoom.site_rules (
    account_id bigint      NOT NULL REFERENCES dedoom.accounts (id) ON DELETE CASCADE,
    domain     text        NOT NULL CONSTRAINT site_rules_domain_format CHECK (domain ~ '^[a-z0-9.-]{1,253}$'),
    mode       text        NOT NULL CONSTRAINT site_rules_mode CHECK (mode IN ('soft', 'hard')),
    client_at  timestamptz,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    rev        bigint      NOT NULL DEFAULT nextval('dedoom.rev_seq'),
    imported   boolean     NOT NULL DEFAULT false,
    PRIMARY KEY (account_id, domain)
);

-- One row per activity day, judged on the phone.
CREATE TABLE dedoom.days (
    account_id    bigint      NOT NULL REFERENCES dedoom.accounts (id) ON DELETE CASCADE,
    day           date        NOT NULL,
    wake_done_at  timestamptz,
    wake_on_time  boolean,
    alarm_stop_at timestamptz,
    college_in_at timestamptz,
    college_off   boolean,
    study_min     integer     CONSTRAINT days_study_min CHECK (study_min BETWEEN 0 AND 1440),
    study_pomos   integer     CONSTRAINT days_study_pomos CHECK (study_pomos BETWEEN 0 AND 200),
    passes_used   integer     CONSTRAINT days_passes_used CHECK (passes_used BETWEEN 0 AND 1000),
    blocks        integer     CONSTRAINT days_blocks CHECK (blocks BETWEEN 0 AND 100000),
    sick          boolean,
    exam          boolean,
    workout       jsonb       CONSTRAINT days_workout_size CHECK (octet_length(workout::text) <= 4096),
    night_logged  boolean,
    missed_logged boolean,
    client_at     timestamptz,
    created_at    timestamptz NOT NULL DEFAULT now(),
    updated_at    timestamptz NOT NULL DEFAULT now(),
    rev           bigint      NOT NULL DEFAULT nextval('dedoom.rev_seq'),
    imported      boolean     NOT NULL DEFAULT false,
    PRIMARY KEY (account_id, day)
);

-- Broken rules. Never deleted; status moves only as the API allows (rules.py, partner.py).
CREATE TABLE dedoom.breaks (
    account_id bigint      NOT NULL REFERENCES dedoom.accounts (id) ON DELETE CASCADE,
    id         text        NOT NULL CONSTRAINT breaks_id_format CHECK (id ~ '^[A-Za-z0-9_.:-]{1,64}$'),
    day        date        NOT NULL,
    rule       text        NOT NULL CONSTRAINT breaks_rule CHECK (rule IN ('wake', 'college', 'workout', 'study', 'cutoff', 'app_off')),
    detail     bytea,
    status     text        NOT NULL DEFAULT 'open' CONSTRAINT breaks_status CHECK (status IN (
                   'practice', 'open', 'on_hold', 'appealed', 'denied', 'penalized', 'cancelled', 'skipped')),
    needed     integer     NOT NULL DEFAULT 2 CONSTRAINT breaks_needed CHECK (needed BETWEEN 0 AND 10),
    appeal     bytea,
    appeal_at  timestamptz,
    hold_for   text        CONSTRAINT breaks_hold_for_format CHECK (hold_for ~ '^[A-Za-z0-9_.:-]{1,64}$'),
    client_at  timestamptz,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    rev        bigint      NOT NULL DEFAULT nextval('dedoom.rev_seq'),
    imported   boolean     NOT NULL DEFAULT false,
    PRIMARY KEY (account_id, id)
);
CREATE INDEX breaks_by_day ON dedoom.breaks (account_id, day);

-- Sick day, emergency unlock (also "more time": more is set), exam night.
CREATE TABLE dedoom.requests (
    account_id bigint      NOT NULL REFERENCES dedoom.accounts (id) ON DELETE CASCADE,
    id         text        NOT NULL CONSTRAINT requests_id_format CHECK (id ~ '^[A-Za-z0-9_.:-]{1,64}$'),
    kind       text        NOT NULL CONSTRAINT requests_kind CHECK (kind IN ('sick', 'unlock', 'exam')),
    reason     bytea,
    day        date,
    minutes    integer     CONSTRAINT requests_minutes CHECK (minutes BETWEEN 0 AND 1440),
    instant    boolean     NOT NULL DEFAULT false,
    status     text        NOT NULL DEFAULT 'pending' CONSTRAINT requests_status CHECK (status IN ('auto', 'pending', 'approved', 'denied')),
    decided_at timestamptz,
    cutoff_min integer     CONSTRAINT requests_cutoff_min CHECK (cutoff_min BETWEEN -1 AND 1439),
    more       text        CONSTRAINT requests_more_format CHECK (more ~ '^[A-Za-z0-9_.*]{0,255}$'),
    label      text        CONSTRAINT requests_label_len CHECK (char_length(label) <= 100),
    client_at  timestamptz,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    rev        bigint      NOT NULL DEFAULT nextval('dedoom.rev_seq'),
    imported   boolean     NOT NULL DEFAULT false,
    PRIMARY KEY (account_id, id)
);
CREATE INDEX requests_by_day ON dedoom.requests (account_id, kind, day);

-- The penalties a person agreed their partner may pick from.
CREATE TABLE dedoom.penalty_options (
    account_id bigint      NOT NULL REFERENCES dedoom.accounts (id) ON DELETE CASCADE,
    id         text        NOT NULL CONSTRAINT penalty_options_id_format CHECK (id ~ '^[A-Za-z0-9_.:-]{1,64}$'),
    type       text        NOT NULL CONSTRAINT penalty_options_type CHECK (type IN (
                   'block_contact', 'no_calls_to_partner', 'app_limit', 'app_lock', 'games_lock',
                   'earlier_cutoff', 'extra_workout')),
    label      text        NOT NULL CONSTRAINT penalty_options_label_len CHECK (char_length(label) <= 100),
    pkg        text        CONSTRAINT penalty_options_pkg_format CHECK (pkg ~ '^[A-Za-z0-9_.]{0,255}$'),
    number     bytea,
    minutes    integer     CONSTRAINT penalty_options_minutes CHECK (minutes BETWEEN 0 AND 1440),
    deleted_at timestamptz,
    client_at  timestamptz,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    rev        bigint      NOT NULL DEFAULT nextval('dedoom.rev_seq'),
    imported   boolean     NOT NULL DEFAULT false,
    PRIMARY KEY (account_id, id)
);

-- Penalties picked by the partner. option is a snapshot of the picked option without its phone
-- number, which is kept encrypted in option_number. Never deleted: removed_at marks a penalty
-- dropped before it was accepted (break appealed or excused).
CREATE TABLE dedoom.penalties (
    account_id     bigint      NOT NULL REFERENCES dedoom.accounts (id) ON DELETE CASCADE,
    id             text        NOT NULL CONSTRAINT penalties_id_format CHECK (id ~ '^[A-Za-z0-9_.:-]{1,64}$'),
    break_id       text        NOT NULL CONSTRAINT penalties_break_id_format CHECK (break_id ~ '^[A-Za-z0-9_.:-]{1,64}$'),
    option         jsonb       NOT NULL CONSTRAINT penalties_option_size CHECK (octet_length(option::text) <= 2048),
    option_number  bytea,
    picked_at      timestamptz NOT NULL,
    starts_at      timestamptz,
    ends_at        timestamptz,
    accepted       boolean     NOT NULL DEFAULT false,
    ended_early_at timestamptz,
    removed_at     timestamptz,
    client_at      timestamptz,
    created_at     timestamptz NOT NULL DEFAULT now(),
    updated_at     timestamptz NOT NULL DEFAULT now(),
    rev            bigint      NOT NULL DEFAULT nextval('dedoom.rev_seq'),
    imported       boolean     NOT NULL DEFAULT false,
    PRIMARY KEY (account_id, id)
);
CREATE INDEX penalties_by_break ON dedoom.penalties (account_id, break_id);

-- Monthly fitness numbers, typed in by hand.
CREATE TABLE dedoom.fitness_months (
    account_id bigint      NOT NULL REFERENCES dedoom.accounts (id) ON DELETE CASCADE,
    month      text        NOT NULL CONSTRAINT fitness_months_month_format CHECK (month ~ '^[0-9]{4}-(0[1-9]|1[0-2])$'),
    pushups    integer     CONSTRAINT fitness_months_pushups CHECK (pushups BETWEEN 0 AND 1000000),
    squats     integer     CONSTRAINT fitness_months_squats CHECK (squats BETWEEN 0 AND 1000000),
    jog_min    integer     CONSTRAINT fitness_months_jog_min CHECK (jog_min BETWEEN 0 AND 100000),
    client_at  timestamptz,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    rev        bigint      NOT NULL DEFAULT nextval('dedoom.rev_seq'),
    imported   boolean     NOT NULL DEFAULT false,
    PRIMARY KEY (account_id, month)
);

-- Times a blocked call got through as an emergency.
CREATE TABLE dedoom.call_overrides (
    account_id bigint      NOT NULL REFERENCES dedoom.accounts (id) ON DELETE CASCADE,
    at         timestamptz NOT NULL,
    client_at  timestamptz,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    rev        bigint      NOT NULL DEFAULT nextval('dedoom.rev_seq'),
    imported   boolean     NOT NULL DEFAULT false,
    PRIMARY KEY (account_id, at)
);

-- Counters and lock state the phone keeps (Rules.kt), plus what is happening right now (live).
CREATE TABLE dedoom.account_state (
    account_id     bigint      PRIMARY KEY REFERENCES dedoom.accounts (id) ON DELETE CASCADE,
    streak         integer     CONSTRAINT account_state_streak CHECK (streak BETWEEN 0 AND 100000),
    reward_streak  integer     CONSTRAINT account_state_reward_streak CHECK (reward_streak BETWEEN 0 AND 100000),
    bonus_hours    integer     CONSTRAINT account_state_bonus_hours CHECK (bonus_hours BETWEEN 0 AND 100000),
    skip_passes    integer     NOT NULL DEFAULT 0 CONSTRAINT account_state_skip_passes CHECK (skip_passes BETWEEN 0 AND 1000),
    both_milestone integer     CONSTRAINT account_state_both_milestone CHECK (both_milestone BETWEEN 0 AND 100000),
    sos_until      timestamptz,
    unlock_until   timestamptz,
    extra_until    timestamptz,
    pass_until     timestamptz,
    guard_on       boolean,
    live           jsonb       CONSTRAINT account_state_live_size CHECK (octet_length(live::text) <= 2048),
    last_seen_at   timestamptz,
    client_at      timestamptz,
    created_at     timestamptz NOT NULL DEFAULT now(),
    updated_at     timestamptz NOT NULL DEFAULT now(),
    rev            bigint      NOT NULL DEFAULT nextval('dedoom.rev_seq'),
    imported       boolean     NOT NULL DEFAULT false
);

-- The person's own activity log (Store.log). Append-only.
CREATE TABLE dedoom.events (
    id         bigint      GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    account_id bigint      NOT NULL REFERENCES dedoom.accounts (id) ON DELETE CASCADE,
    type       text        NOT NULL CONSTRAINT events_type_format CHECK (type ~ '^[A-Z_]{1,32}$'),
    detail     bytea,
    client_at  timestamptz,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    rev        bigint      NOT NULL DEFAULT nextval('dedoom.rev_seq'),
    imported   boolean     NOT NULL DEFAULT false
);

-- "Everything newer than rev N" per account.
CREATE INDEX profiles_by_rev ON dedoom.profiles (account_id, rev);
CREATE INDEX settings_by_rev ON dedoom.settings (account_id, rev);
CREATE INDEX app_rules_by_rev ON dedoom.app_rules (account_id, rev);
CREATE INDEX site_rules_by_rev ON dedoom.site_rules (account_id, rev);
CREATE INDEX days_by_rev ON dedoom.days (account_id, rev);
CREATE INDEX breaks_by_rev ON dedoom.breaks (account_id, rev);
CREATE INDEX requests_by_rev ON dedoom.requests (account_id, rev);
CREATE INDEX penalty_options_by_rev ON dedoom.penalty_options (account_id, rev);
CREATE INDEX penalties_by_rev ON dedoom.penalties (account_id, rev);
CREATE INDEX fitness_months_by_rev ON dedoom.fitness_months (account_id, rev);
CREATE INDEX call_overrides_by_rev ON dedoom.call_overrides (account_id, rev);
CREATE INDEX account_state_by_rev ON dedoom.account_state (account_id, rev);
CREATE INDEX events_by_rev ON dedoom.events (account_id, rev);

-- Runtime role: read and add rows; change only the named columns (never the owner, the key,
-- created_at or imported); delete only where deleting is a feature.
GRANT USAGE, SELECT ON SEQUENCE dedoom.rev_seq TO dedoom_app;
GRANT SELECT, INSERT ON dedoom.profiles, dedoom.settings, dedoom.app_rules, dedoom.site_rules, dedoom.days,
    dedoom.breaks, dedoom.requests, dedoom.penalty_options, dedoom.penalties, dedoom.fitness_months,
    dedoom.call_overrides, dedoom.account_state, dedoom.events TO dedoom_app;
GRANT DELETE ON dedoom.penalty_options, dedoom.app_rules, dedoom.site_rules TO dedoom_app;

GRANT UPDATE (display_name, phone, client_at, updated_at, rev) ON dedoom.profiles TO dedoom_app;
GRANT UPDATE (tz, wake_min, leave_min, noalarm_unlock_min, alarm_days, cutoff_ramp, ramp_start, install_day,
    lock_games, study_goal_min, college_min, college_lat, college_lng, college_since, workout_plan,
    client_at, updated_at, rev) ON dedoom.settings TO dedoom_app;
GRANT UPDATE (mode, client_at, updated_at, rev) ON dedoom.app_rules, dedoom.site_rules TO dedoom_app;
GRANT UPDATE (wake_done_at, wake_on_time, alarm_stop_at, college_in_at, college_off, study_min, study_pomos,
    passes_used, blocks, sick, exam, workout, night_logged, missed_logged, client_at, updated_at, rev)
    ON dedoom.days TO dedoom_app;
GRANT UPDATE (status, needed, appeal, appeal_at, hold_for, detail, updated_at, rev) ON dedoom.breaks TO dedoom_app;
GRANT UPDATE (status, decided_at, cutoff_min, updated_at, rev) ON dedoom.requests TO dedoom_app;
GRANT UPDATE (type, label, pkg, number, minutes, deleted_at, client_at, updated_at, rev)
    ON dedoom.penalty_options TO dedoom_app;
GRANT UPDATE (starts_at, ends_at, accepted, ended_early_at, removed_at, updated_at, rev)
    ON dedoom.penalties TO dedoom_app;
GRANT UPDATE (pushups, squats, jog_min, client_at, updated_at, rev) ON dedoom.fitness_months TO dedoom_app;
GRANT UPDATE (streak, reward_streak, bonus_hours, skip_passes, both_milestone, sos_until, unlock_until,
    extra_until, pass_until, guard_on, live, last_seen_at, client_at, updated_at, rev)
    ON dedoom.account_state TO dedoom_app;
