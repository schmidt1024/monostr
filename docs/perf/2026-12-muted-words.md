# Muted words (backlog 130): performance (2026-12)

Spec `docs/superpowers/specs/2026-12-04-muted-words-design.md`, section Performance; plan Task 8.

Pixel 7a, release builds with `-Pmonostr.perf=true` (R8, release signing key), 2026-12-04, Tor off, the owner's real account (Amber). BEFORE = `main` at 13af9ac5. AFTER = `feat/muted-words` at 124fd22d. The 50 words were `zzperf01` to `zzperf50`, added through the settings page and removed again after the runs; they hit no note, so every judged text is scanned for all 50 entries.

- Cold start: force-stop, `am start -W`, 15 s, the `MonostrPerf` marks. 6 runs each.
- Notifications: after those 15 s a tap on the tab; the time from a log line written just before the `input tap` to `notifications first rows`. It includes the delay of the tap over adb (about 50 to 100 ms). 6 runs each.
- Thread: a tap on the same note in the home feed (8 replies, strangers among them, one muted account); the time from the log line before the tap to `thread first content`. 5 runs each.

## Result

Medians, in ms, with the range in brackets.

| | Before | After, 0 words | After, 50 words |
|---|---|---|---|
| `am start` TotalTime | 645 (620 to 659) | 651 (641 to 657) | 667 (645 to 677) |
| session ready | 185 (174 to 190) | 182 (174 to 190) | 189 (172 to 192) |
| feed first notes | 285 (274 to 295) | 283 (272 to 289) | 291 (276 to 293) |
| feed first counts | 598 (549 to 636) | 612 (601 to 648) | 588 (536 to 638) |
| feed fresh page | 1604 (1353 to 2642) | 1512 (1449 to 1562) | 1513 (1303 to 1724) |
| notifications first rows, from the tap | 122 (105 to 166) | 145 (130 to 167) | 159 (115 to 175) |
| thread first content, from the tap | not measured | 174 (154 to 196) | 171 (167 to 197) |

No difference outside the run-to-run spread: every range overlaps the one next to it. With 50 words the start is 15 to 20 ms later in the median (`TotalTime`, `feed first notes` +7 ms); with 6 runs that is inside the spread and not a finding, but it is the direction to watch if the list of words or the cost per entry grows. The notifications medians rise from 122 to 145 to 159 ms while the ranges overlap almost fully; most of that time is the tap over adb, and the rows come from the store that is already filled at start.

## What the code does per note

- No words: one emptiness check per filter call. Feed chain, thread and article replies take the path they took before the feature (c44335a3); search keeps no second list (4d6219f3).
- With words: a note of a followed account or an own note costs a set lookup. A stranger's note is folded (NFC, whitespace, lower case) and scanned once per entry, once per note per word list; the answer is remembered per event id (4000 notes and 4000 notification texts, both dropped when the word list changes). Notifications use the same memory (ea3c716a).
- The matching runs where `visible()` runs: on the main thread in feed, search, thread and article. No frame over 16 ms was looked for with a trace; the timings above gave no reason to move the first pass off the main thread.

## Not measured

- A thread with 100+ replies: none was found to open by adb (two public relays searched). The thread above has 8 replies. The cost is linear in the strangers' replies and paid once per note.
- The thread on the BEFORE build.
- Search and hashtag lists, list tabs.
- A word list with hits: hidden notes are dropped before they are drawn, which is less work, not more.

## Found on the Pixel, not on the AVD

- **The list of words looked frozen while adding.** With the keyboard open about four rows fit. From the fifth word on, the new word landed above the visible rows, because the list keeps its position at the first visible row. All 50 words were stored. Fixed after this measurement (the list goes to the top after an add).
- Enter on the keyboard adds, the field is empty afterwards and keeps the focus; Amber signed all 100 list changes without a prompt.
