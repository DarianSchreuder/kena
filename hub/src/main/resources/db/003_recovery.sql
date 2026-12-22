-- Holding phones after a restore, taking over records from a lost hub, and events the hub could not store.

-- After a restore every phone is held until someone at the hub confirms it.
ALTER TABLE device ADD COLUMN held INTEGER NOT NULL DEFAULT 0 CHECK (held IN (0, 1));
-- Someone at the hub allowed this phone to hand over records it made for a hub that is lost.
ALTER TABLE device ADD COLUMN may_carry INTEGER NOT NULL DEFAULT 0 CHECK (may_carry IN (0, 1));
-- How many such records the phone said it holds, whether or not it may hand them over.
ALTER TABLE device ADD COLUMN elsewhere INTEGER NOT NULL DEFAULT 0;
ALTER TABLE pairing_code ADD COLUMN may_carry INTEGER NOT NULL DEFAULT 0 CHECK (may_carry IN (0, 1));

-- Events this hub fails on although it works otherwise. They are tried again; closed_millis is when one was
-- stored or refused after all. Never deleted.
CREATE TABLE failed_event (
    id               INTEGER PRIMARY KEY,
    device_id        TEXT NOT NULL REFERENCES device (id),
    event_id         TEXT,
    error            TEXT NOT NULL,
    offset_millis    INTEGER NOT NULL,
    first_millis     INTEGER NOT NULL,
    last_millis      INTEGER NOT NULL,
    tries            INTEGER NOT NULL DEFAULT 1,
    json             TEXT NOT NULL,
    closed_millis    INTEGER,
    resolved_by      TEXT REFERENCES person (id),
    resolved_millis  INTEGER,
    UNIQUE (device_id, json)
) STRICT;
CREATE INDEX failed_event_open ON failed_event (device_id, event_id) WHERE closed_millis IS NULL;
CREATE TRIGGER failed_event_no_delete BEFORE DELETE ON failed_event
BEGIN SELECT RAISE(ABORT, 'failed events cannot be deleted'); END;

-- Events made for a lost hub, exactly as the phone sent them. device_id is the phone's pairing with this hub.
-- They count only once someone has accepted them; the copy in event then carries this hub's own IDs.
CREATE TABLE carried_event (
    device_id        TEXT NOT NULL REFERENCES device (id),
    id               TEXT NOT NULL,
    old_device       TEXT NOT NULL,
    old_person       TEXT NOT NULL,
    sequence         INTEGER NOT NULL,
    hub_time_millis  INTEGER NOT NULL,
    offset_millis    INTEGER NOT NULL,
    received_millis  INTEGER NOT NULL,
    json             TEXT NOT NULL,
    accepted_by      TEXT,
    accepted_millis  INTEGER,
    note             TEXT,
    PRIMARY KEY (device_id, id)
) STRICT;
CREATE TRIGGER carried_event_no_delete BEFORE DELETE ON carried_event
BEGIN SELECT RAISE(ABORT, 'carried events cannot be deleted'); END;
CREATE TRIGGER carried_event_no_change BEFORE UPDATE OF id, old_device, old_person, sequence, json ON carried_event
BEGIN SELECT RAISE(ABORT, 'carried events cannot be changed'); END;

-- What the lost hub's IDs meant, as the phone knew them. new_id is what someone here chose.
CREATE TABLE carried_name (
    device_id  TEXT NOT NULL REFERENCES device (id),
    kind       TEXT NOT NULL CHECK (kind IN ('PERSON', 'LEARNER', 'REGISTER_CLASS', 'SUBJECT_GROUP')),
    old_id     TEXT NOT NULL,
    name       TEXT NOT NULL,
    number     TEXT,
    new_id     TEXT,
    -- A group made on this phone: the record that makes it is among those handed over.
    saved      INTEGER NOT NULL DEFAULT 0 CHECK (saved IN (0, 1)),
    PRIMARY KEY (device_id, kind, old_id)
) STRICT;
