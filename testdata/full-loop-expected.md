# How `full-loop-expected.csv` was worked out

By hand, from `made-up-learners.xlsx` and `docs/build-plan.md`, before the test was ever run. **Never copy it from program output.** If a run disagrees, decide by the plan.

`FullLoopTest` (app) and `HubLabTest` (hub) compare the capture pack page and its Excel file with it, on the day of the test.

## What the teacher does
One teacher, one phone, the morning roll call. Class 8A is 00101 to 00115 and class 8B is 00116 to 00130.

| Learner | Before submitting 8A | After submitting, still offline | After the clerk ticked |
|---|---|---|---|
| 00101, 00102, 00104, 00108, 00115 | scanned | | |
| 00103 | scanned as late | | |
| 00105 | by hand: absent, "Clinic visit" | | |
| 00106 | by hand: excused, "Sports day" | | |
| 00107 | nothing | | scanned as late |
| 00109 | nothing | scanned as late | |
| 00110 | scanned | by hand: absent, "Left with parent" | |
| 00111 | by hand: excused, no reason | | |
| 00112 | scanned | | by hand: absent |
| 00113 | nothing | | |
| 00114 | by hand: late | | |

8B is started and **never submitted**: 00116 and 00117 scanned, 00118 by hand absent "Phoned in", 00119 by hand excused. The other 11 have no mark.

## Why each row is there
Rules are from build plan section 4, "Attendance" and "Events and corrections".

- **offline**: the phone cannot reach the hub, so the hub has no register. A register that is not there is "not submitted", never a class full of absentees.
- **8B, not ready, at every stage**: only a *submitted* roll call gives a daily status. That includes 00118: the teacher marked them absent, but nothing is captured until the register is submitted.
- **00105, 00106, 00111**: marked by hand. Excused is "not in class, with permission", so it is in the list as Excused, with the reason if there is one.
- **00107, 00113**: no mark when 8A was submitted, so submitting made them absent.
- **00103, 00114 not listed**: a late arrival counts as present in the pack until the school confirms its rule.
- **00109 not listed**: absent through the submission, then a later mark (late) applies, which counts as present.
- **00110**: the later mark (absent) replaces the scan.
- **Order**: class, then surname (section 10).
- **ticked**: the clerk ticks every line (section 1, step 5). Ticking changes nothing else.
- **corrected, 00107**: already typed into SA-SAMS as absent, now late, which counts as present. The line leaves the list and the clerk is told what was typed and what is true now. The plan does not say this in so many words. It follows from "a correction is a new event" that applies, and from section 1, where SA-SAMS must end up with what the school recorded.
- **corrected, 00112**: newly absent, so a new line that is not ticked. Lines already ticked stay ticked.
- **fixed**: the clerk has changed SA-SAMS and ticked the fix, so nothing is left to fix.

## Reading the columns
`mark` of a class that is not ready, and `now`, hold the words that must appear. The rest of the sentence on the page is free.
