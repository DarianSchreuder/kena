# Kena

*Kena* (Sesotho: "enter / come in") is a planned Android app for South African high schools. It records learner **attendance** and **discipline** by scanning learner cards, then prepares the data for capture into **SA-SAMS**.

> Status: **early development**. The app and the hub work with made-up data. They have not been tested on real phones, cards or a school PC.

## Planned features
- **Scanning:** learner cards are scanned with the phone camera (QR), a USB or Bluetooth keyboard-emulation reader (125 kHz RFID), or the phone's built-in NFC.
- **Registers:** a class or period register, gate and late-coming mode, and checks against the learner's photo.
- **Discipline:** a discipline log using the school's SA-SAMS merit and demerit codes and levels 1–5.
- **Offline-first:** it works without internet and syncs to a hub on the school's admin PC over the school network.
- **SA-SAMS capture packs:** absentee and misconduct lists in SA-SAMS order, ready to capture. SA-SAMS has no import for attendance or discipline.

## Documents
- [Project plan](docs/plan.html): context, card and reader options, architecture, SA-SAMS research, roadmap, cost estimate and testing. Open it in a browser.
- [Phase 1 build plan](docs/build-plan.md): technical choices, data rules, sync, milestones and tests for the MVP.
- [Sync protocol](docs/sync-protocol.md): how phones and the hub exchange records.
- [Handover for M4](docs/handover-m4.md): current state, known gaps and what comes next.

## How it fits together
| Folder | Contents |
|---|---|
| `core/` | Rules and messages that the app and hub share: card IDs, registers, incidents, sync |
| `hub/` | The school hub for the admin PC: Ktor, SQLite, Excel import, card sheets, capture packs, web pages |
| `app/` | The Android app: scanning, encrypted storage, sync, screens |
| `testdata/` | Made-up learners and the hand-worked result for the full loop |
| `tools/` | The emulator test script |
| `docs/` | Plans, the sync protocol and handovers |

The hub listens in two places:

| Address | For | Reachable from |
|---|---|---|
| `http://localhost:8080` | The hub's web pages, for the clerk and principal | The hub PC only |
| `https://<hub PC>:8443` | The phones | The local network, unless `KENA_HUB_HOST` limits it |

## Set up a development PC
So far this has been done only on Linux, on one PC with 16 GB of memory.

1. Install [mise](https://mise.jdx.dev), then run this in the project folder. It installs the right Java and Gradle.
   ```sh
   mise trust
   mise install
   ```
2. Install the [Android command-line tools](https://developer.android.com/studio#command-line-tools-only) in `~/Android/Sdk/cmdline-tools/latest`, then the packages:
   ```sh
   mise exec -- ~/Android/Sdk/cmdline-tools/latest/bin/sdkmanager \
     "platform-tools" "emulator" "platforms;android-37.1" "build-tools;37.0.0" \
     "system-images;android-37.0;default;x86_64"
   ```
3. Create the emulator. The test script expects the name `kena37`.
   ```sh
   mise exec -- ~/Android/Sdk/cmdline-tools/latest/bin/avdmanager create avd \
     -n kena37 -k "system-images;android-37.0;default;x86_64" -d pixel_6
   ```
4. Tell Gradle where the SDK is:
   ```sh
   echo "sdk.dir=$HOME/Android/Sdk" > local.properties
   ```

Library versions are in `gradle/libs.versions.toml`.

## Run it
### 1. Start the hub
```sh
KENA_HUB_DATA=$HOME/kena-hub-data mise exec -- ./gradlew :hub:run
```
Keep this terminal open; Ctrl+C stops the hub. The first run creates the data folder.

| Setting | Default | Meaning |
|---|---|---|
| `KENA_HUB_DATA` | `hub-data`, inside `hub/` when started with Gradle | Folder with the database, certificate and key |
| `KENA_HUB_HOST` | `0.0.0.0` | Where phones may connect from. `127.0.0.1` means this PC only, which is enough for the emulator |
| `KENA_HUB_PORT` | `8443` | Port for phones |
| `KENA_HUB_WEB_PORT` | `8080` | Port for the web pages |

To run the hub without Gradle, build it with `mise exec -- ./gradlew :hub:installDist` and start it with `mise exec -- hub/build/install/hub/bin/hub`.

### 2. Set up a made-up school
Open <http://localhost:8080>. The first visit asks you to create an administrator. Then:

1. **Import learners:** choose `testdata/made-up-learners.xlsx`, check the columns, and apply. It has 30 learners in 8A and 8B.
2. **People and logins:** add a teacher.
3. **Incident codes:** add a few, to try incidents.
4. **Cards:** make cards for each class, and print them if you want to scan them.

### 3a. Run the app in the emulator
```sh
mise exec -- ./gradlew --stop                 # frees memory for the emulator, but stops any other Gradle build
~/Android/Sdk/emulator/emulator -avd kena37
```
In another terminal, once it has started:
```sh
mise exec -- ./gradlew :app:installDebug
```
On the hub's **Phones** page, set the hub address to `https://10.0.2.2:8443`, which is how the emulator reaches this PC.

### 3b. Or run it on a real phone
**Not tested yet.** The app needs Android 8 or later. Turn on USB debugging, connect the phone and run `:app:installDebug` as above. The phone and the hub PC must be on the same network, and the PC's firewall must let phones reach port 8443. The hub's **Phones** page shows the address phones will be given.

### 4. Pair the phone
On the **Phones** page, choose the teacher and press **Show pairing code**. In the app, allow network access, then scan the QR code or type the address, fingerprint and code. A code works once, for 10 minutes. The app then asks for a PIN and refuses easy ones such as 1234.

The emulator has no usable camera, so type the details there, and mark learners by tapping them in the register.

### 5. Try the whole process
1. In the app, take a register for 8A and submit it. Learners become absent only when it is submitted.
2. The app syncs by itself. **Sync now** is on the home screen.
3. On the hub, open **Attendance pack** and tick off each absent learner, as the clerk would after typing them into SA-SAMS.

### Back up and restore
Set the folder and passphrase on the hub's **Backup** page. Backups are encrypted, and cannot be opened without the passphrase. To restore, stop the hub, build it with `:hub:installDist` as above, and run:
```sh
mise exec -- hub/build/install/hub/bin/hub restore <backup file> <empty folder>
```
Then start the hub with `KENA_HUB_DATA` set to that folder. Every phone is held until an administrator confirms it on the **Phones** page. Always restore this way; copying the database by hand skips that check.

## Build and test
```sh
mise exec -- ./gradlew build                             # build everything, run the PC tests and lint
mise exec -- ./gradlew :core:test                        # shared rules only
mise exec -- ./gradlew :hub:test                         # hub only, includes the load test
mise exec -- ./gradlew :hub:test --tests '*LoadTest'     # 25 simulated phones at once
mise exec -- ./gradlew :app:testDebugUnitTest            # app tests that need no emulator
mise exec -- tools/m3-check.sh                           # the full loop on the emulator with a real hub
mise exec -- tools/m3-check.sh all                       # every emulator test
```

- **The app file** is `app/build/outputs/apk/debug/app-debug.apk`. It is a development version; there is no signed release yet.
- **Load test timings** are in `hub/build/reports/load-test.txt`.
- **`tools/m3-check.sh`** builds the app, starts the emulator if none is running, and starts real hubs on free ports. It stops what it started and prints how many tests ran. Logs are in `build/m3-check/`.
- **The full loop** goes from the Excel import and cards, through pairing and offline registers, to a capture pack that is ticked off and then corrected. The pack is compared with [a result worked out by hand](testdata/full-loop-expected.md). Never copy program output into that file.
- **The script uses the same emulator as you do.** It may remove the app or its data, so do not keep anything there that you need.

### Memory
The emulator takes about 6.5 GB, because Android 37 makes it use 4 GB whatever it is set to. Gradle and the Kotlin compiler keep up to 5 GB after a full build. Together they can fill a 16 GB PC, and Linux may then close the whole terminal.

- Do not build while the emulator is running, other than installing the app.
- `tools/m3-check.sh` closes idle Gradle processes first and limits itself to 10 GB. Change that with `M3_MEMORY`, for example `M3_MEMORY=12G`.
- If you start the emulator yourself, run `./gradlew --stop` first.

## Working on the code
- Read the [handover for the next milestone](docs/handover-m4.md) first. It lists what is easy to get wrong and the known gaps.
- [The sync protocol](docs/sync-protocol.md) is the agreement between app and hub. Change it together with `core`, `hub` and `app`.
- Attendance and incidents are never edited or deleted. A correction is a new record that points to the old one.
- "Not recorded" never means absent. Use the shared rules in `core` and do not work out statuses anywhere else.
- Records waiting on a phone may be the only copy. Never delete them.
- Changes to either database need a migration.
- `.github/workflows/build.yml` builds and runs the PC tests on GitHub. It does not run the emulator tests, and has not run yet.

## Not tested yet
Real phones, the camera in a classroom, NFC, card readers, printed cards, school Wi-Fi, a Windows PC and a real SA-SAMS export.

## Data
Use made-up data only. Never commit real learner data. Keep the hub's data folder and backups outside this repository, and never write to an SA-SAMS `.mdb` file.
