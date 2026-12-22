# M3 progress: what is left

M3 is **not finished**. The code for all four fixes is written. The full loop and the real-app failure tests are written but have never run. Rules, traps and machine notes are in `handover-m3.md`; the designs are in `sync-protocol.md`.

## Branches (local only)
| Branch | Worktree | State |
|---|---|---|
| `m3-integration` | `kena` | Core, hub and app fixes, load test, hub failure tests |
| `m3-loop` | `kena-m3-load` | Adds the hub lab, `FullLoopTest`, the hand-worked expected pack and `tools/m3-check.sh`. Based on `4270f82` |
| `m3-appfail` | `kena-m3-check` | `m3-loop` plus `RealHubFailureTest`. Based on `fbce80f` |

## Run so far
- Hub: 160 tests pass on `m3-appfail`, load test included.
- App on the emulator: 101 tests passed without `RealHubTest` and `HubConnectionTest`. That was just before the last app commit (`1f9b119`); after its change only `SyncRecoveryTest` ran again (23 passed).
- Break checks (each fix taken out, a test must fail): all done for the hub, and for the app except the last one: trouble during the lost-hub handover must be reported (`troubled` and `tooBig` in `SyncEngine`).

## Left to do
1. Rebase `m3-appfail` onto `m3-integration` and fast-forward `m3-integration` to it. It contains `m3-loop`. No conflicts are expected: the hub and test files are different ones.
2. Run `tools/m3-check.sh loop`, then `tools/m3-check.sh all`. Neither has run on a real emulator. Fix what fails; decide by the build plan, never by copying output into the expected file.
3. In `RealHubFailureTest`, see whether OkHttp repeats an upload by itself after a lost reply, and make the test say so.
4. Finish the last break check.
5. Check in the script: zero tests run, and interrupting it.
6. On the final commit: `build --rerun-tasks`, `tools/m3-check.sh all`, the loop and the load test. Record test counts per module.
7. Only then: mark M3 done in `build-plan.md`, remove the draft note in `handover-m4.md`, delete this file, and remove the two extra worktrees and branches.

## Decisions to confirm with the user
- After a restore, an admin confirms every phone by hand.
- A lost hub takes two steps: a tick when pairing, then accepting the records on the Lost hub page.
- When a mark changes after the clerk ticked it off, the pack says what was typed and what is true now. The build plan does not say this; it was derived.
- Late still counts as present.
