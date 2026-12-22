# Handover: starting M2

Read this first, then `build-plan.md` (sections 4 to 9) and `sync-protocol.md`. Background is in `plan.html`.

## Where things stand
M0 and M1 are done. Everything is local; nothing since the first commit has been pushed.

| Part | Exists | Does not exist yet |
|---|---|---|
| `core/` | All shared rules, sync messages, made-up school (`testFixtures`) | – |
| `hub/` | Certificate, HTTPS server with `/v1/status`, database schema and migrations | Every other endpoint, logins, import, web pages, packs, backup |
| `app/` | Encrypted database, tables, `EventDao`, pinned `HubClient.status()`, a temporary check screen | Scanning, pairing, PIN, sync worker, all real screens |

Tests: 115 in `core`, 8 in `hub`, 11 in the emulator, all passing.

## Rules for this work
- **Local only.** Work on branches and commit locally. Do not push, open a pull request or use `sudo`.
- No attribution lines in commit messages.
- Made-up data only (`MadeUpSchool`). Never real learner data, in code, tests, logs or prompts.
- Never write to an SA-SAMS `.mdb` file.
- Packages A–D own the folders listed in the build plan. `core/`, `docs/sync-protocol.md`, the database schemas and `gradle/` are changed only by whoever leads M2, in one place, before the packages rely on the change.
- Judge tests against the build plan, not against what the code does. In M1, tests written by someone other than the author found three real bugs.
- Report honestly what was not tested.

## Suggested order
1. **Lead:** add the libraries M2 needs (CameraX, ML Kit bundled, WorkManager, Compose navigation, POI, ZXing), create the empty package folders, and commit. This avoids four people editing the same Gradle files.
2. **In parallel, each in its own git worktree:** A hub data, B hub screens, C scanning, D app.
   - B needs A's data. Agree a small read interface for the hub's data first, so B can start against `MadeUpSchool`.
   - D needs C's scans. Agree a `CardSource` interface (a flow of `CardId`) first.
3. **Lead:** review each package, re-run its tests, merge one at a time, and run the full build after each merge.

M3 (the full loop and 25 simulated phones) comes after M2 and is a separate step.

## Things that are easy to get wrong
- Not recorded is never absent. Use `buildRegister` and `dailyResult`; do not work out statuses in SQL or on screens.
- `SyncState.WAITING` events may be the only copy in existence. Never delete them, not even when the phone is paired again.
- The hub confirms events only after the transaction is committed.
- `INSERT OR REPLACE` must never touch the hub's `event` table. A trigger blocks it only while `recursive_triggers` is on, so always open the database through `HubDatabase.open`.
- Hub admin pages must be reachable only from the hub PC itself. The phone API listens on the network, so use separate listeners. Web pages need CSRF protection and escaped output.
- Text from Excel or a teacher that goes into a spreadsheet must not be able to start a formula.
- Learner numbers are text; leading zeros matter.
- `HubConnectionTest` needs a running hub and fails without one, on purpose.
- The hub token in `hub_link` is protected by the encrypted database. Do not copy it into preferences or logs.

## Working on this machine
- Run tools through mise: `mise exec -- ./gradlew …`. A new worktree needs `mise trust` and a copy of `local.properties`.
- The machine has 15 GB of memory. Run **at most two** Gradle builds at once, or one while the emulator is running.
- Emulator, without a window: `~/Android/Sdk/emulator/emulator -avd kena37 -no-window -no-audio -no-boot-anim -no-metrics -gpu swiftshader_indirect -memory 2560 -cores 4`. There is only one, so take turns.
- The emulator reaches the hub at `https://10.0.2.2:8443`. Start the hub with `KENA_HUB_HOST=127.0.0.1` and `KENA_HUB_DATA` pointing to a temporary folder.
- Send long build output to a log file. Check Gradle's own exit code, not the exit code of a filter after it.

## Waiting for the school
None of these block M2; use the stand-ins in build plan section 10: a sample menu 16.3 export, the menu 1.11 codes, the field order of screen 3.3, and how late arrivals are captured.
