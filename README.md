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

## Development
Needs [mise](https://mise.jdx.dev) for Java and Gradle, and the Android SDK in `~/Android/Sdk` (platform 37.1, build-tools 37.0.0).

```sh
mise install
mise exec -- ./gradlew build                  # build, unit tests and lint
mise exec -- ./gradlew :hub:run               # start the hub; its pages are at http://localhost:8080
mise exec -- tools/m3-check.sh                # the full loop on the emulator against a real hub
mise exec -- tools/m3-check.sh all            # every test of the app on the emulator
```

`tools/m3-check.sh` needs an emulator image named `kena37`. It builds the app, starts the emulator if none is running, and starts real hubs with made-up data on free ports. It then runs the tests, prints how many ran, and stops what it started. The full loop goes from the Excel import and printed cards, through pairing and registers taken offline, to a capture pack that is ticked off and then corrected. The pack is compared with [a result worked out by hand](testdata/full-loop-expected.md). Logs are in `build/m3-check/`.

Use made-up data only. Never commit real learner data.
