# Handover: starting M4

Read this first, then `build-plan.md` (sections 4 to 10) and `sync-protocol.md`. Background is in `plan.html`.

## Where things stand
M0 to M3 are done on local branches. Nothing since the first commit has been pushed. Everything was tested on one PC with an emulator and made-up data: no real phone, card, reader, printer, school Wi-Fi or Windows PC yet.

| Part | What it does now |
|---|---|
| `core/` | Shared rules, sync messages, made-up school (`testFixtures`) |
| `hub/data`, `api`, `importer`, `backup` | Database, phone API, pairing, Excel import, encrypted nightly backup and restore, records from a lost hub |
| `hub/web`, `hub/packs` | Pages on `http://localhost:8080`, card sheets, capture packs |
| `app/scan` | Camera, keyboard readers, NFC, reader setup, learner photos |
| `app/data`, `app/sync`, `app/ui` | Encrypted storage, sync, pairing, PIN, registers, incidents, cards, groups |
| `hub/src/test/.../real` | The real hub as a process, a proxy that breaks connections, simulated phones, the lab that emulator tests drive |

New in M3: phones are held after a restore until an admin confirms them, records can be taken over from a hub that was lost without a backup, an event the hub cannot store is set aside and can be tried again, and sending starts again soon after a failure. The designs are in `sync-protocol.md`.

## What M4 has to do
From build plan section 7: Windows installer, signed APK, clerk and teacher guides, security review. Done when a fresh install on a real Windows PC and two real phones works from the guides alone.

The guides must cover:
- **After a restore:** confirm each phone on the Phones page, but only phones that are still with their owner. The backup does not know which were revoked since. People and logins changed since the backup must be changed again as well. Phones paired since have to be paired again.
- **A lost hub without a backup:** import, pair with the box ticked, then the Lost hub page. Cards must be printed again.
- **Problems page:** what "could not be stored" and "refused" mean. "Done" hides an entry and lifts the warning in the pack, so check the register first.
- Restoring only with `hub restore`. Copying `hub.db` back by hand skips the step that holds the phones.

## Rules for this work
- **Local only.** No push, pull request or `sudo`. No attribution lines in commit messages.
- Made-up data only. Never real learner data, in code, tests, logs or prompts. Never write to an SA-SAMS `.mdb` file.
- Judge tests against the build plan, not against what the code does. Say what was not tested.

## Things that are easy to get wrong
- Not recorded is never absent. Use `buildRegister` and `dailyResult`, with the marks from `unsettledMarks`; do not work out statuses in SQL or on screens.
- Events on a phone may be the only copy in existence, also the set-aside and refused ones. Never delete them.
- A phone uploads nothing until `/v1/stored` has told it what the hub holds.
- `503` means the hub is in trouble, `500` means it may be the event. Mixing them up lets an outage set good events aside. An error while cleaning up must not hide the first one: see `Db.write`.
- `423` (held) is not `401` (revoked).
- The phone's database is version 2 and the hub's is version 3. Both have real migrations; keep it that way once anyone uses the app.
- The hub confirms events only after the transaction is committed. Open the database only through `HubDatabase.open`.
- The pages listen on 127.0.0.1 only and check the host name, session and form token in one place, `WebServer.kt`. New routes go into the route table, which the tests walk through.
- Do not read all events for a page. A year is about 600,000. Use `datesMarkedByDifferentPeople` or a date range.
- School Wi-Fi often has no internet. Do not give the sync work a network condition, and keep `schoolRoute`.
- `backup.key` in `hub_setting` is the key derived from the passphrase. Someone with the hub PC already has the data it protects.

## Decisions to confirm with the user
- After a restore, an admin confirms every phone by hand.
- A lost hub takes two steps: a tick when pairing, then accepting the records on the Lost hub page.
- When a mark changes after the clerk ticked it off, the pack says what was typed and what is true now. The build plan does not say this; it was derived.
- Late counts as present in the pack until the school confirms its rule.

## Known gaps
- Photos already on the phone are not carried over from a lost hub.
- A phone locked with a forgotten PIN can only be paired again with the same hub.
- If the hub answers a plain `500` for ten or more events in a row, the phone takes it for an outage. It keeps trying them last, but does not set them aside.
- Pairing attempts are blocked for everyone after 5 wrong codes, so someone on the network can hold pairing up for a minute at a time.
- Restore works only from the command line: `hub restore <file> <empty folder>`.
- The load test runs on one PC. School Wi-Fi with 25 real phones will be slower.

## Working on this machine
- Run tools through mise: `mise exec -- ./gradlew …`. A new worktree needs `mise trust` and a copy of `local.properties`.
- 15 GB of memory: at most two Gradle builds at once, and none while the emulator is running. Android 37 makes the emulator take 4 GB whatever `-memory` says, about 6.5 GB in all.
- Idle Gradle and Kotlin daemons keep up to 5 GB after a full build. `tools/m3-check.sh` closes idle ones before the emulator starts. If you start the emulator by hand, run `./gradlew --stop` first.
- The script runs under a 10 GB limit (`M3_MEMORY`). Without one, systemd-oomd closes the whole terminal when memory and swap are full.
- `tools/m3-check.sh` runs the full loop and `tools/m3-check.sh all` runs every emulator test. It starts and stops the emulator and the hubs by itself.
- `FullLoopTest`, `RealHubFailureTest`, `HubConnectionTest` and `RealHubTest` need a real hub and fail without one, on purpose. Use the script.
- `mise exec -- ./gradlew :hub:test --tests '*LoadTest'` runs the load test. Timings are in `hub/build/reports/load-test.txt`.
- `testdata/full-loop-expected.csv` was worked out by hand. Never copy it from program output.

## Waiting for the school
See build plan section 10: a sample menu 16.3 export, the menu 1.11 codes, the field order of screen 3.3, and how late arrivals are captured.
