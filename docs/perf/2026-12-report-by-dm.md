# Report by DM (backlog 132): performance (2026-12)

Spec `docs/superpowers/specs/2026-12-04-report-by-dm-design.md`, section Performance; plan Task 6.

Pixel 7a, release builds with `-Pmonostr.perf=true` (R8, release signing key), 2026-12-04, Tor off, the owner's real account (Amber). BEFORE = `main` at 4811784b. AFTER = `feat/report-by-dm` at b41b8576.

- Cold start: force-stop, `am start -W`, 15 s, the `MonostrPerf` marks. 7 runs each; the first run after the install is left out (it is 20 to 40 ms slower on both builds), so 6 runs count.
- Notifications: after those 15 s a tap on the tab; the time from a log line written just before the `input tap` to `notifications first rows`. It includes the delay of the tap over adb.

## Result

Medians, in ms, with the range in brackets.

| | Before | After |
|---|---|---|
| `am start` TotalTime | 643 (639 to 829) | 636 (626 to 650) |
| session ready | 182 (176 to 198) | 176 (176 to 191) |
| feed first notes | 285 (279 to 289) | 277 (273 to 287) |
| feed first counts | 613 (532 to 622) | 596 (566 to 648) |
| feed fresh page | 1376 (1297 to 10676) | 1783 (1334 to 9504) |
| notifications first rows, from the tap | 130 (100 to 148) | 132 (104 to 167) |

No difference outside the run-to-run spread. `feed fresh page` waits for the relays and had one run near 10 s on each build; its ranges overlap fully.

## What the code does

- At start: `ReportActions` and its store are constructed without I/O and start no collector (unit test). The navigation root collects one `StateFlow` (the open report request) and holds one empty snackbar host.
- Per note: nothing. The menu gets its «Report» entry from two lambdas per menu; whether it is offered is evaluated when the dropdown opens.
- When a sheet opens: one read of the reported-targets memory (the account's own settings file).
- On «Send»: one NIP-44 encryption, one signature (seal), one publish, off the main thread.

## Not measured

- Opening a note's menu, which the spec names: the menu has one more text row and no new work before it opens; no mark exists for it and none was added.
- The time from «Send» to «Report sent» (one run by hand: under 1 s on Wi-Fi, Tor off).

## Tried on the Pixel

- «Report» in the note menu (after «Mute conversation») and in the profile menu (after «Mute …»).
- The sheet as designed; with the keyboard open the text field and its counter stay visible, the tick and «Send» are below the keyboard until it closes.
- One real report from the owner's account about a note of the project account (reason «Something else», comment «test 132», tick off): «Report sent»; a second «Report» on the same note says «Already reported» and offers «Mute this account» only.
- The intake tool from the branch with `--dry-run` printed:

```
Reports to us (1):
- npub1zcql…e6z2 (1 person): other; on our servers: relay 50+ events, media 2 uploads
  note: nevent1qqs8…h3v
  comment: test 132
```

- Found there: the «Report sent» snackbar sat 61 dp too high on screens without the tab bar (the profile). Fixed after this measurement.
