# Kena sync protocol, version 1

The message types are in `core/src/main/kotlin/org/kena/core/Sync.kt` and `Events.kt`. Those files are the exact format; this page explains how to use them. Change both together.

## Basics
- HTTPS and JSON, using `KenaJson` on both sides. Unknown fields are ignored.
- The phone trusts only the hub certificate whose SHA-256 fingerprint was in the pairing QR code.
- Times are milliseconds since 1970 (UTC). School dates are written `2027-01-20`.
- After pairing, every request carries `Authorization: Bearer <token>`. A missing, unknown or revoked token gets `401`. The phone then keeps its waiting events and asks to be paired again.
- `423` means the phone is **held**: the hub was restored and nobody has confirmed the phone since. See "After a restore".
- `503`, or no answer, means the hub itself is in trouble (full disk, locked database). `500` may be the fault of what was sent. See "Events the hub fails on".
- Bodies over 5 MB get `413`.
- A phone belongs to **one person**. The hub takes the person from the token, not from what the phone claims.
- The PIN is set on the phone and never leaves it. The hub does not send PINs or PIN hashes, because short PINs are easy to guess from a hash.

## Endpoints

| Request | Login | Purpose |
|---|---|---|
| `GET /v1/status` | none | Is this a Kena hub, and which version? No school data |
| `POST /v1/pair` | pairing code | `PairRequest` → `PairReply` |
| `POST /v1/events` | token | `UploadRequest` → `UploadReply` |
| `GET /v1/stored` | token | → `StoredReply`: exactly what the hub holds of this phone |
| `GET /v1/changes?since=<cursor>` | token | → `ChangesReply` |
| `POST /v1/carried` | token, with permission | `CarriedRequest` → `UploadReply`: records made for a lost hub |
| `GET /v1/photos/<learner>?version=<v>` | token | Learner photo (JPEG) |
| `PUT /v1/photos/<learner>` | token | Upload a photo taken on the phone |

## Pairing
1. On the hub, an admin chooses the person. The hub shows a QR code holding a `PairingInvite`: address, fingerprint and one-time code.
2. The code works once and for 10 minutes. The hub stores only its hash, and stops accepting pairing attempts for a minute after 5 wrong codes.
3. The phone sends the code and gets its device ID and a random 256-bit token. The hub stores only the token's hash.
4. The phone measures its clock offset, then downloads changes from cursor 0.

`POST /v1/pair` answers `403` for a wrong, used or expired code, `429` while attempts are blocked, and `409` when the phone must first send its events (below).

### Pairing a phone again
Events carry the device ID and person they were made with, so a phone that is paired again must keep its ID while events are waiting. It sends `previous`: its old device ID, its old person and its number of unsent events.
- **Same person:** the hub keeps the device ID, replaces the token and lifts a revocation. If it does not know the ID, for example after a restore, it adds the device with that ID.
- **Another person, events unsent:** `409`. The code stays usable. The phone must first be paired for the old person so that its events can be sent.
- **Another person, nothing unsent:** a new device ID.
- An ID that belongs to a different person on the hub, or to the hub itself, is never reused.
- **Another hub:** `elsewhere` says how many events the phone holds for other hubs, and how many unsent ones it would leave behind. Unsent ones give `409`, unless the code allows taking over records from a lost hub (below). A phone that goes back to a hub it had before sends its old ID there as `previous`.

## One sync, in order
1. `/v1/status`: find the hub and measure the clock.
2. `/v1/stored`: the hub's sequence numbers for this phone, as ranges. Every event the phone thought stored but that is not in them goes back to waiting. **Without this answer nothing is uploaded.**
3. Download changes. If this fails, it is reported and the sync goes on: a broken list must not keep events on the phone.
4. Upload, then download again if something was stored. Then a second round for what was recorded meanwhile.
5. Hand over records from a lost hub, if allowed. Then photos.

Step 2 is what makes this safe after a restore. Uploading before it would send corrections before the lost originals they name. The highest number alone (`X-Kena-Last-Sequence`, still sent with every `/v1/changes` reply) cannot show an event that was stored late and lost, below that number.

## Uploading events
1. Send waiting events in sequence order, at most 500 at a time.
2. The hub calls `receive()` for each, then checks what needs the database:
   - **Same ID and same content as a stored event:** report it as stored. This makes repeats safe.
   - **Same ID, different content:** `ID_REUSED`. **Same sequence number, different ID:** `SEQUENCE_REUSED`.
   - **`replaces` names a stored event:** `mayReplace()`, given the hub's own incident levels, must allow it, otherwise `NOT_ALLOWED`.
   - **`replaces` names an unknown event:** `INVALID`. Events arrive in order, so the original should already be there. If it was refused, its correction is refused too.
   - **Unknown learner, group or incident code:** still stored. The record is real even if the phone's list was old; the hub lists it for the clerk.
3. Store accepted events in one transaction and reply only after it is committed.
4. Refused events go into `refused_event`, so the clerk can see them.
5. The phone marks only the listed events. Anything not mentioned is sent again.
6. A phone never sends a correction while its original is stuck, nor a submitted register while a mark in it is stuck and the hub has no copy of that mark. Otherwise a learner marked present would come out as absent.

A lost reply is harmless: the phone sends the same events again, and they come back as stored.

### Events the hub fails on
An event can make the hub fail although nothing is wrong with the rules. It must not block the others, must not disappear, and an outage must never be blamed on an event.

- **The hub finds out itself.** If one event cannot be stored but the rest can, and the hub can write the failure down in the same transaction, it keeps a copy in `failed_event` and lists the event in `failed`. A correction of it is listed too. If the failure cannot be written down, nothing in the upload is confirmed and the answer is an error.
- **The phone finds out.** On `500` or `400` it halves the batch until the failing event is alone, and goes on with the others. It counts a failure only if the hub stored something else in the same sync and then failed on this event a second time. After more than three such syncs the event is **set aside**. `503`, timeouts and dropped connections stop the sync and count for nothing.
- **Set aside** is a state of its own. The event stays on the phone, is shown to the teacher with a "Try again" button, and is tried again by itself every 6 hours, last and alone. It counts as unsent when the phone is paired for someone else, unless the hub has a copy.
- **On the hub** the copies are under Problems, with "Try again" and "Done". They are also tried when the hub starts. The phone learns of a success from `/v1/stored`.
- **Never absent by mistake.** While a mark was refused or could not be stored, and nobody has dealt with it, the capture pack lists that learner as not ready.

### Cards and groups made on a phone
`CardLinked`, `CardBlocked` and `GroupSaved` are always stored as events. The hub then tries to apply them:
- A card that already belongs to another learner is **not** moved. The hub lists it as a conflict, and the next download shows the phone the true owner.
- A phone may save only `SUBJECT` groups. Register classes come from the SA-SAMS import.

### Events made on the hub
What the clerk or principal does on the hub's own pages, such as settling a conflict or reviewing a level 5 incident, is recorded as events too, with the same checks. Each person has a hub device `hub-<person>` for this. It has no token, so no phone can use it.

## Photos
JPEG only, at most 1 MB, else `413` or `415`. The hub makes its own smaller copy, which also removes location data, and replies to `PUT` with the new version as plain text. `GET` answers `404` if there is no photo.

## Downloading changes
- The cursor is a counter on the hub, not a time. Start at 0 and send back the last `cursor` received.
- Save each page and its cursor in one database transaction. Repeat while `more` is true.
- A group is always sent whole and replaces the phone's copy. `active = false` means no longer in use.
- `reset = true`, for example after the hub was restored from a backup, means: clear the downloaded copies and start again from 0. **Never clear the phone's own events.**

The hub makes `reset` work like this. A restore moves the counter and every `changed_at` up to a new base, far above anything handed out before. A cursor above the counter, or between 0 and the base, then gets `reset = true` with no records and `cursor = 0`.

## After a restore
The restored hub does not know which phones were revoked after the backup was made. So **every phone is held** until an admin confirms it on the Phones page, or pairs it again.
- A held phone gets `423` everywhere except `/v1/status`. It keeps its token, lists and events, goes on recording, tells the teacher why it waits, and keeps trying. Once confirmed it carries on by itself.
- Revoking a held phone works as always. Confirming does not lift a revocation.
- A phone paired after the backup is unknown and gets `401`. It is paired again and keeps its ID.
- What the restored hub lost comes back through `/v1/stored`. After a `reset` the phone also tries again what was set aside, because the hub may have lost its copies.

## A hub lost without a backup
A new hub has new IDs for people, learners and groups, so phones cannot simply send it their events.
1. Import the learners into the new hub. On the Phones page an admin chooses the phone's owner and ticks that the old hub is lost. Only such a code lets the phone in while it holds unsent events. It does not help if this hub knows the old phone or its person: then the events can be sent normally.
2. When a phone leaves a hub it remembers which events were made for it and what that hub's IDs meant (name, and SA-SAMS number for learners). With permission it sends all of those events, also the ones the lost hub had confirmed, to `/v1/carried`, unchanged, with the names they need.
3. The hub keeps them in `carried_event`, apart from the event log. **They count for nothing yet.** It refuses events that claim a person or phone this hub knows.
4. On the Lost hub page an admin sees what the phone says: who made the records, when, and how many. They can be accepted **only as records of the person the phone is paired for here**, so a teacher cannot add anything under someone else's name. If the names differ, the admin must confirm that it is the same person. If it is not, the phone is paired for the person who made them instead.
5. A learner is recognised only by the same SA-SAMS number and the same name, and a class by its name. Anything else is listed. The admin chooses the match, or says it is not on this hub; until then the records that mention it stay behind, with the reason. A submitted register waits for its marks.
6. Accepting writes a copy into the event log with the same event ID, the original phone's ID and number, and this hub's IDs. The original stays as it came.

`carried` in `StoredReply` is how many the hub holds. If it is less than the phone handed over, the phone sends them again. If it is null, the hub no longer allows it, and the events wait on the phone.

## When a phone syncs
- 5 seconds after something is recorded, when Wi-Fi comes back, when the app is opened with events waiting, and every 15 minutes.
- After a failure it tries again after 30 seconds, then 1, 2, 4 and 8 minutes, and then only every 15 minutes. A new record brings the next try forward, but not to less than 30 seconds after the failure.

## Time
- Phone and hub measure the offset at each contact: hub time minus phone time.
- The hub converts each event with `Clock.toHubTime`. If the phone's clock was changed by more than 2 minutes between recording and upload, the time is marked uncertain and shown for checking.

## Changing this protocol
Adding an optional field or endpoint keeps version 1. Anything else needs a new version number and a hub that still accepts the old one, because phones update at different times.
