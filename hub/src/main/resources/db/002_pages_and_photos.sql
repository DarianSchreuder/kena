-- Tables needed by the hub's web pages, photos and backup.

CREATE TABLE learner_photo (
    learner_id  TEXT PRIMARY KEY REFERENCES learner (id),
    version     TEXT NOT NULL,
    jpeg        BLOB NOT NULL
) STRICT;

CREATE TABLE hub_setting (name TEXT PRIMARY KEY, value TEXT NOT NULL) STRICT;

-- Stored events that need a person to look at them, for example a card that already belongs to someone else.
CREATE TABLE problem (
    id               INTEGER PRIMARY KEY,
    event_id         TEXT NOT NULL REFERENCES event (id),
    kind             TEXT NOT NULL,
    detail           TEXT NOT NULL,
    resolved_by      TEXT REFERENCES person (id),
    resolved_millis  INTEGER,
    UNIQUE (event_id, kind, detail)
) STRICT;

ALTER TABLE refused_event ADD COLUMN resolved_by TEXT REFERENCES person (id);
ALTER TABLE refused_event ADD COLUMN resolved_millis INTEGER;

-- For finding learners marked by different people without reading every event.
CREATE INDEX event_marks ON event (session_date, group_id, period, learner_id, person_id) WHERE type = 'attendance';
