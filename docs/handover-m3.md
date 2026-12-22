# Handover: starting M3

Read this first, then `build-plan.md` (sections 4 to 9) and `sync-protocol.md`. Background is in `plan.html`.

## Where things stand
M0, M1 and M2 are done on local branches. Nothing since the first commit has been pushed.

| Part | What it does now |
|---|---|
| `core/` | Shared rules, sync messages, made-up school (`testFixtures`) |
| `hub/data`, `api`, `importer`, `backup` | Database, phone API, pairing, Excel import, encrypted nightly backup and restore |
| `hub/web`, `hub/packs` | Pages on `http://localhost:8080`, card sheets, capture packs |
| `app/scan` | Camera, keyboard readers, NFC, reader setup, learner photos |
| `app/data`, `app/sync`, `app/ui` | Encrypted storage, sync, pairing, PIN, registers, incidents, cards, groups |

`HubData` is everything the pages may ask of the hub. `CardScanner` is everything the app may ask of the scanner. `createScanner` in `MainActivity.kt` is where tests put a fake one.

## What M3 has to do
1. The full loop as one repeatable test: import, print, pair, register offline, sync, pack, tick off. `JoinedHubTest` (hub) and `RealHubTest` (app against a running hub) each cover half.
2. 25 simulated phones each sending a full day at once. No event lost or doubled.
3. The sync failures in build plan section 9 against the real hub, including a restore from backup. Today the phone side is tested mostly against a stand-in hub.

## Rules for this work
- **Local only.** No push, pull request or `sudo`. No attribution lines in commit messages.
- Made-up data only. Never real learner data, in code, tests, logs or prompts. Never write to an SA-SAMS `.mdb` file.
- Judge tests against the build plan, not against what the code does. Say what was not tested.

## Things that are easy to get wrong
- Not recorded is never absent. Use `buildRegister` and `dailyResult`; do not work out statuses in SQL or on screens.
- `WAITING` events may be the only copy in existence. Never delete them.
- A sync downloads before it uploads. The other way round hides what a restored hub has lost.
- The hub confirms events only after the transaction is committed. Open the database only through `HubDatabase.open`.
- The pages listen on 127.0.0.1 only and check the host name, session and form token in one place, `WebServer.kt`. New routes go into the route table, which the tests walk through.
- Do not read all events for a page. A year is about 600,000. Use `datesMarkedByDifferentPeople` or a date range.
- School Wi-Fi often has no internet. Do not give the sync work a network condition, and keep `schoolRoute`.
- `backup.key` in `hub_setting` is the key derived from the passphrase. Someone with the hub PC already has the data it protects.

## Known gaps
- After a restore, a phone revoked since that backup is accepted again. Revoke it again; this belongs in the clerk's guide.
- If the hub is lost **without** a backup, phones with unsent events cannot be paired with the new hub: it answers `409`, because it does not know the old person. The events stay on the phone, but there is no way yet to move them over.
- Pairing attempts are blocked for everyone after 5 wrong codes, so someone on the network can hold pairing up for a minute at a time.
- Restore works only from the command line: `hub restore <file> <empty folder>`.

## Working on this machine
- Run tools through mise: `mise exec -- ./gradlew …`. A new worktree needs `mise trust` and a copy of `local.properties`.
- 15 GB of memory: at most two Gradle builds at once, or one while the emulator is running.
- Emulator, without a window: `~/Android/Sdk/emulator/emulator -avd kena37 -no-window -no-audio -no-boot-anim -no-metrics -gpu swiftshader_indirect -memory 2560 -cores 4`.
- The emulator reaches the hub at `https://10.0.2.2:8443`. Start the hub with `KENA_HUB_HOST=127.0.0.1` and `KENA_HUB_DATA` pointing to a temporary folder. `KENA_HUB_WEB_PORT` moves the pages away from 8080.
- `HubConnectionTest` and `RealHubTest` need a running hub and fail without one, on purpose. `RealHubTest` also needs an unused pairing code from the hub's Phones page and a class 8A, as in `testdata/made-up-learners.xlsx`.

## Waiting for the school
See build plan section 10: a sample menu 16.3 export, the menu 1.11 codes, the field order of screen 3.3, and how late arrivals are captured.
