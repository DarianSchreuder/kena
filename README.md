# Kena

*Kena* (Sesotho: "enter / come in") is a planned Android app for South African high schools. It records learner **attendance** and **discipline** by scanning learner cards, then prepares the data for capture into **SA-SAMS**.

> Status: **planning**. No code yet.

## Planned features
- **Scanning:** learner cards are scanned with the phone camera (QR), a USB or Bluetooth keyboard-emulation reader (125 kHz RFID), or the phone's built-in NFC.
- **Registers:** a class or period register, gate and late-coming mode, and checks against the learner's photo.
- **Discipline:** a discipline log using the school's SA-SAMS merit and demerit codes and levels 1–5.
- **Offline-first:** it works without internet and syncs to a hub on the school's admin PC over the school network.
- **SA-SAMS capture packs:** absentee and misconduct lists in SA-SAMS order, ready to capture. SA-SAMS has no import for attendance or discipline.

## Documents
- [Project plan](docs/plan.html): context, card and reader options, architecture, SA-SAMS research, roadmap, cost estimate and testing. Open it in a browser.
- [Phase 1 build plan](docs/build-plan.md): technical choices, data rules, sync, milestones and tests for the MVP.
