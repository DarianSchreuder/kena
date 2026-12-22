# Kena sync protocol, version 1

The message types are in `core/src/main/kotlin/org/kena/core/Sync.kt` and `Events.kt`. Those files are the exact format; this page explains how to use them. Change both together.

## Basics
- HTTPS and JSON, using `KenaJson` on both sides. Unknown fields are ignored.
- The phone trusts only the hub certificate whose SHA-256 fingerprint was in the pairing QR code.
- Times are milliseconds since 1970 (UTC). School dates are written `2027-01-20`.
- After pairing, every request carries `Authorization: Bearer <token>`. A missing, unknown or revoked token gets `401`. The phone then keeps its waiting events and asks to be paired again.
- Bodies over 5 MB get `413`.
- A phone belongs to **one person**. The hub takes the person from the token, not from what the phone claims.
- The PIN is set on the phone and never leaves it. The hub does not send PINs or PIN hashes, because short PINs are easy to guess from a hash.

## Endpoints

| Request | Login | Purpose |
|---|---|---|
| `GET /v1/status` | none | Is this a Kena hub, and which version? No school data |
| `POST /v1/pair` | pairing code | `PairRequest` → `PairReply` |
| `POST /v1/events` | token | `UploadRequest` → `UploadReply` |
| `GET /v1/changes?since=<cursor>` | token | → `ChangesReply` |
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

A lost reply is harmless: the phone sends the same events again, and they come back as stored.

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

After a restore, the hub may lack events that phones already marked as stored. The hub therefore gives each phone the highest sequence number it holds in the `X-Kena-Last-Sequence` header of every `/v1/changes` reply. The phone sets its later stored events back to waiting, but only those made with its current device ID.

**So each sync downloads before it uploads**, and downloads again after an upload that stored something. Uploading first would raise the hub's highest number and hide the gap. It would also send corrections before the lost originals they name.

The hub makes `reset` work like this. A restore moves the counter and every `changed_at` up to a new base, far above anything handed out before. A cursor above the counter, or between 0 and the base, then gets `reset = true` with no records and `cursor = 0`.

## Time
- Phone and hub measure the offset at each contact: hub time minus phone time.
- The hub converts each event with `Clock.toHubTime`. If the phone's clock was changed by more than 2 minutes between recording and upload, the time is marked uncertain and shown for checking.

## Changing this protocol
Adding an optional field or endpoint keeps version 1. Anything else needs a new version number and a hub that still accepts the old one, because phones update at different times.
