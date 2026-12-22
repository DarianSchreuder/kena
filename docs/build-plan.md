# Kena Phase 1 build plan

Status: M0 to M3 done, 22 December 2026, tested on one PC with an emulator and made-up data. For M4, start from [handover-m4.md](handover-m4.md). Product scope and SA-SAMS research are in [plan.html](plan.html).

## 1. Goal

One working loop for the whole school:

1. The clerk imports learners into the hub from the SA-SAMS Excel export.
2. The clerk prints QR cards, and teachers pair their phones with the hub.
3. Teachers take registers and log incidents, with or without Wi-Fi.
4. Phones sync to the hub over the school network.
5. The clerk works through a capture pack, typing into SA-SAMS and ticking off each line.

**Not in Phase 1:** gate mode, reports and alerts, detention lists, remote wipe, parent messages, any automated typing into SA-SAMS.

## 2. Technical choices

| Part | Choice | Reason |
|---|---|---|
| Language | Kotlin for app and hub | One `core` module holds the rules both sides must agree on |
| App | Compose, Room 2.8, SQLCipher, CameraX, ML Kit (bundled model), WorkManager | Bundled ML Kit works without a first-use download. Room 2 rather than Room 3, because SQLCipher plugs into Room 2's open-helper API (confirmed in M0) |
| Android versions | minSdk 26, targetSdk 37 | Covers Android 8 and later. Target 37 needs the `ACCESS_LOCAL_NETWORK` runtime permission, requested during pairing |
| Hub | Ktor server and SQLite, on JDK 21 | Small, no database server to install |
| Hub screens | Web pages served by the hub, opened in the PC's browser | No separate desktop interface to build |
| Excel | Apache POI, hub only | Keeps a heavy library out of the app |
| Hub install | Windows installer made with `jpackage`, with Java bundled, running as a service | The school installs nothing else |

Stable versions found on 22 December 2026: Kotlin 2.5.0, AGP 9.5.3 (needs Gradle 9.6+), Ktor 3.6.3, Room 2.8.5, SQLCipher 4.22.0, CameraX 1.7.0, WorkManager 2.12.0, Compose BOM 2026.12.00, ML Kit barcode 17.3.0, POI 6.0.1, sqlite-jdbc 3.55.0.0. M0 confirmed that the ones used so far work together; they are pinned in `gradle/libs.versions.toml`. CameraX, ML Kit, WorkManager, POI and sqlite-jdbc are added when first needed. Compose 1.13 must be compiled against SDK 37.1, while targetSdk stays 37.

## 3. Repository layout

```
core/      Pure Kotlin: card IDs, event types, attendance rules, sync messages
hub/       Ktor server, SQLite, Excel import, card sheets, capture packs, web pages
app/       Android app: scan/, data/, sync/, ui/
testdata/  Made-up learners and Excel files only
docs/      Plans, sync protocol, clerk and teacher guides
```

## 4. Rules that must be right

### Card IDs
- Formats: `QR:<token>`, `LF:<id>`, `HF:<uid>`.
- A QR token is random, uppercase letters and digits only, with a fixed prefix and a check character. Keyboard scanners can then type it reliably, and misreads are rejected.
- 125 kHz IDs keep every bit the reader gave, plus the lower 24 bits for matching. If the 24-bit match finds two learners, the app asks the teacher and never guesses. This includes a match with a blocked card.
- An active card belongs to one learner. The hub refuses duplicates.

### Attendance
- A **register session** is one group, date and period (or the morning roll call), opened by a teacher.
- Statuses: present, late, absent, excused, with an optional reason code.
- **Not scanned is not the same as absent.** Learners become absent only when the teacher submits the session. A forgotten register appears as "not submitted", never as a class full of absentees.
- The SA-SAMS daily status comes only from the submitted **morning roll call**. A late arrival counts as present in the pack until the school confirms its rule.
- Period registers need class groups that are not the register class. A group is a named list of learners, imported or built by scanning the first lesson.

### Events and corrections
- Attendance marks, session submissions and incidents are append-only events: UUID, device, teacher, device sequence number, time and payload.
- A correction is a new event that points to the one it replaces. Nothing is edited or deleted, which gives the audit trail.
- If two teachers mark the same learner in one session, both events are kept, the later one by hub-adjusted time applies, and the hub flags the conflict. A learner with conflicting roll call marks is left out of the capture pack until the clerk resolves it.
- Teachers can correct only their own events. The clerk, principal and designated person can correct anyone's.
- Phones record their clock offset from the hub at each sync, so a wrong phone clock can be detected.

### Discipline
- Incident codes, levels and points are copied from the school's SA-SAMS menu 1.11.
- Only the principal or a designated person can confirm a level 5 incident. A teacher can report one, and it stays pending until then. Only they can change that decision, or withdraw or lower a level 5 incident.

## 5. Sync and security

The full protocol is in [sync-protocol.md](sync-protocol.md).

- **Pairing:** each phone belongs to one person, chosen on the hub. The hub shows a one-time QR code with its address, certificate fingerprint and a short-lived pairing code. The phone then trusts only that certificate and receives its own revocable device token.
- **Finding the hub:** last known address, then network discovery (mDNS), then typing the address. School routers may block discovery.
- **Upload:** `POST /v1/events` in batches. Repeats are safe because the hub ignores UUIDs it already has. A phone marks events as synced only after the hub confirms they are stored.
- **Download:** `GET /v1/changes?since=<cursor>` for learners, groups, cards, codes and teachers.
- **Phone:** encrypted database with its key protected by Android Keystore, teacher PIN (set on the phone and never sent to the hub), auto-lock, no Android backup, no learner data in logs.
- **Hub:** separate clerk, principal and admin logins. Admin pages are reachable from the hub PC only. BitLocker is recommended for the PC.
- **Lost phone:** revoke its token on the hub. Data on the phone stays encrypted; remote wipe is Phase 2.
- **Backup:** the hub makes a nightly encrypted copy to a folder or USB drive the school chooses. This basic version belongs in Phase 1, because losing the hub PC would lose real records.

## 6. Screens

**App:** pair phone, teacher login, home (today's sessions and sync status), register, scan (camera, reader and NFC), learner profile, log incident, link card, my groups.

**Hub:** first-time setup, learner import with a preview of changes, learners and photos, groups, cards (print and block), teachers and phones, incident codes, capture packs, conflicts and unsubmitted registers, backup.

The learner's photo and name appear on every scan. Photos are taken in the app or uploaded on the hub, since the planned Excel import is not expected to supply them.

## 7. Milestones

| # | Work | Done when |
|---|---|---|
| **M0** Foundation | JDK, Android SDK and emulator, Gradle project, CI, and a test of the risky pieces: Room with SQLCipher, and phone-to-hub pinned TLS | App opens an encrypted database in the emulator and calls the hub |
| **M1** Contracts | `core` types and rules, sync protocol document, database schemas, made-up school of 500 learners and 25 teachers | Unit tests for every rule in section 4 pass |
| **M2** Parallel build | Four work packages, below | Each package's own tests pass |
| **M3** Integration | Join the packages, run the full loop, simulate 25 phones | Section 9 tests pass |
| **M4** Pilot-ready | Windows installer, signed APK, clerk and teacher guides, security review | Fresh install on a real Windows PC and two real phones works from the guides alone |

### M2 work packages
| Package | Owns | Contents |
|---|---|---|
| **A. Hub data** | `hub/` except web and packs | Sync API, pairing, Excel import, backup |
| **B. Hub screens** | `hub/web`, `hub/packs` | Web pages, printable card sheets, capture packs |
| **C. Scanning** | `app/scan` | Camera, keyboard reader, NFC, reader setup wizard |
| **D. App** | `app/data`, `app/sync`, `app/ui` | Encrypted storage, sync worker, registers, incidents, linking |

## 8. How agents are used

- The main session does M0, M1 and M3, because mistakes there spread everywhere.
- In M2, lighter agents build A–D, each in its own git worktree and only in the folders it owns.
- Agents may not change `core` or the sync protocol. They report a needed change, and the main session makes it for everyone.
- Each agent's work is reviewed and its tests re-run before merging.
- Agents work only with made-up data. **Real learner data never goes into the repo, a prompt or a test.**

## 9. Tests

- **Rules:** card formats from several reader types, 24-bit clashes, corrections, unsubmitted sessions.
- **Sync:** connection dropped mid-upload, repeated uploads, wrong phone clock, hub restart, revoked phone. No event may be lost or doubled.
- **Load:** 25 simulated phones each upload a full day of registers at once.
- **Capture pack:** the made-up school's pack matches a hand-checked expected file.
- **End to end:** import, print, pair, register offline, sync, pack, tick off.
- **Real hardware (needs people):** QR in a classroom, USB reader over OTG, NFC, school Wi-Fi. An emulator cannot prove these.

## 10. Open points

| Question | Blocks | Until answered |
|---|---|---|
| Sample menu 16.3 Excel export, with learner details removed | Final import | Configurable column mapping and a made-up file |
| Menu 1.11 codes and the code of conduct | Pilot | Made-up codes |
| Exact order and fields on the SA-SAMS 3.3 capture screen, including how late arrivals are recorded | Final capture pack | Class, then surname |
| Can subject class lists be exported from SA-SAMS? | Nothing | Build groups by scanning |
| Hub PC: Windows version, 64-bit, admin rights, on during the school day | M4 | Assume 64-bit Windows 10 or 11 |
| Does school Wi-Fi reach classrooms and let phones reach the PC? | Pilot | Phones hold data until they reach the hub |
| How the APK reaches teachers' phones | Pilot | See below |

**App distribution risk.** Google plans to start expanding Android developer verification worldwide in January 2027. Installing an app from an unverified developer would then need an "advanced flow" with a restart and a 24-hour wait. That is impractical for 25 teachers. Plan to register a verified developer account before the pilot. Google's free limited-distribution account may have a device cap below the number we need, so check its terms first.

## Sources
- [Android local network permission](https://developer.android.com/privacy-and-security/local-network-permission)
- [Android Gradle plugin release notes](https://developer.android.com/studio/releases/gradle-plugin)
- [SQLCipher for Android](https://www.zetetic.net/blog/2025/06/26/sqlcipher-for-android-16kb-page-size-support/)
- [Heise: developer verification worldwide from January 2027](https://www.heise.de/en/news/Starting-January-2027-Google-expands-Android-developer-verification-worldwide-11534186.html)
- [Android Authority: advanced flow for sideloading](https://www.androidauthority.com/google-android-advanced-flow-sideloading-rollout-begins-3700073/)
- Library versions: Maven Central and Google Maven, 22 December 2026
