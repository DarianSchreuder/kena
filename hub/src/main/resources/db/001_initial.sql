-- Hub database, version 1. Never edit this file after a school has installed it: add 002_….sql instead.
-- changed_at is a counter, not a time. It drives GET /v1/changes.

CREATE TABLE change_counter (id INTEGER PRIMARY KEY CHECK (id = 1), value INTEGER NOT NULL);
INSERT INTO change_counter VALUES (1, 0);

CREATE TABLE person (
    id          TEXT PRIMARY KEY,
    name        TEXT NOT NULL,
    role        TEXT NOT NULL CHECK (role IN ('TEACHER', 'CLERK', 'DESIGNATED', 'PRINCIPAL')),
    active      INTEGER NOT NULL DEFAULT 1 CHECK (active IN (0, 1)),
    changed_at  INTEGER NOT NULL
) STRICT;

-- Logins for the hub's own web pages. Phones use device tokens.
CREATE TABLE hub_login (
    username       TEXT PRIMARY KEY COLLATE NOCASE,
    person_id      TEXT REFERENCES person (id),
    is_admin       INTEGER NOT NULL DEFAULT 0 CHECK (is_admin IN (0, 1)),
    password_hash  TEXT NOT NULL
) STRICT;

CREATE TABLE learner (
    id             TEXT PRIMARY KEY,
    sasams_number  TEXT NOT NULL UNIQUE,
    surname        TEXT NOT NULL,
    first_names    TEXT NOT NULL,
    grade          INTEGER NOT NULL,
    photo_version  TEXT,
    active         INTEGER NOT NULL DEFAULT 1 CHECK (active IN (0, 1)),
    changed_at     INTEGER NOT NULL
) STRICT;

CREATE TABLE learner_group (
    id          TEXT PRIMARY KEY,
    name        TEXT NOT NULL,
    kind        TEXT NOT NULL CHECK (kind IN ('REGISTER_CLASS', 'SUBJECT')),
    active      INTEGER NOT NULL DEFAULT 1 CHECK (active IN (0, 1)),
    changed_at  INTEGER NOT NULL
) STRICT;

CREATE TABLE group_member (
    group_id    TEXT NOT NULL REFERENCES learner_group (id),
    learner_id  TEXT NOT NULL REFERENCES learner (id),
    PRIMARY KEY (group_id, learner_id)
) STRICT, WITHOUT ROWID;
CREATE INDEX group_member_learner ON group_member (learner_id);

-- A blocked card keeps its row. A card can later be given to someone else, so card is not unique by itself.
CREATE TABLE card (
    card        TEXT NOT NULL,
    learner_id  TEXT NOT NULL REFERENCES learner (id),
    active      INTEGER NOT NULL DEFAULT 1 CHECK (active IN (0, 1)),
    changed_at  INTEGER NOT NULL,
    PRIMARY KEY (card, learner_id)
) STRICT, WITHOUT ROWID;
CREATE UNIQUE INDEX card_one_active_owner ON card (card) WHERE active = 1;
CREATE INDEX card_learner ON card (learner_id);

CREATE TABLE incident_code (
    code         TEXT PRIMARY KEY,
    description  TEXT NOT NULL,
    kind         TEXT NOT NULL CHECK (kind IN ('MERIT', 'DEMERIT')),
    level        INTEGER CHECK (level BETWEEN 1 AND 5),
    points       INTEGER NOT NULL,
    active       INTEGER NOT NULL DEFAULT 1 CHECK (active IN (0, 1)),
    changed_at   INTEGER NOT NULL,
    CHECK ((kind = 'DEMERIT') = (level IS NOT NULL))
) STRICT;

CREATE TABLE pairing_code (
    code_hash          TEXT PRIMARY KEY,
    person_id          TEXT NOT NULL REFERENCES person (id),
    expires_at_millis  INTEGER NOT NULL,
    used               INTEGER NOT NULL DEFAULT 0 CHECK (used IN (0, 1))
) STRICT;

CREATE TABLE device (
    id                TEXT PRIMARY KEY,
    person_id         TEXT NOT NULL REFERENCES person (id),
    name              TEXT NOT NULL,
    token_hash        TEXT NOT NULL UNIQUE,
    paired_at_millis  INTEGER NOT NULL,
    last_seen_millis  INTEGER,
    revoked           INTEGER NOT NULL DEFAULT 0 CHECK (revoked IN (0, 1))
) STRICT;

-- Everything recorded on a phone or by the clerk. json is the event exactly as received; the other
-- columns are copies for searching.
CREATE TABLE event (
    id               TEXT PRIMARY KEY,
    device_id        TEXT NOT NULL REFERENCES device (id),
    sequence         INTEGER NOT NULL CHECK (sequence > 0),
    person_id        TEXT NOT NULL REFERENCES person (id),
    type             TEXT NOT NULL,
    hub_time_millis  INTEGER NOT NULL,
    time_uncertain   INTEGER NOT NULL CHECK (time_uncertain IN (0, 1)),
    received_millis  INTEGER NOT NULL,
    replaces         TEXT,
    learner_id       TEXT,
    group_id         TEXT,
    session_date     TEXT,
    period           INTEGER,
    json             TEXT NOT NULL,
    UNIQUE (device_id, sequence)
) STRICT;
CREATE INDEX event_session ON event (session_date, group_id, period);
CREATE INDEX event_learner ON event (learner_id, hub_time_millis);
CREATE INDEX event_replaces ON event (replaces) WHERE replaces IS NOT NULL;

CREATE TRIGGER event_no_update BEFORE UPDATE ON event
BEGIN SELECT RAISE(ABORT, 'events cannot be changed'); END;
CREATE TRIGGER event_no_delete BEFORE DELETE ON event
BEGIN SELECT RAISE(ABORT, 'events cannot be deleted'); END;

-- Uploads the hub could not accept. Kept so that nothing a teacher recorded disappears.
CREATE TABLE refused_event (
    id               INTEGER PRIMARY KEY,
    device_id        TEXT NOT NULL REFERENCES device (id),
    reason           TEXT NOT NULL,
    received_millis  INTEGER NOT NULL,
    json             TEXT NOT NULL,
    UNIQUE (device_id, json)
) STRICT;

-- The clerk's tick-offs. item is what was captured, so a later correction shows up as a new item.
CREATE TABLE captured_item (
    item             TEXT PRIMARY KEY,
    captured_by      TEXT NOT NULL REFERENCES person (id),
    captured_millis  INTEGER NOT NULL
) STRICT;
