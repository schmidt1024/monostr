# Notes the feed does not fetch (backlog 135): performance (2026-12)

Spec `docs/superpowers/specs/2026-12-04-feed-kinds-design.md`, section Performance; plan Task 4. This measurement is the gate of the plan: a slower feed would have stopped the work after Task 3.

Pixel 7a, release builds with `-Pmonostr.perf=true` (R8, release signing key), 2026-12-04, Tor off, the owner's real account (Amber). BEFORE = `main` at cdd4c504 (the code before Task 1). AFTER = `feat/feed-kinds` at b30ef050 (after Task 3: the feeds ask for kinds 20, 21, 22 and 16 and the card draws them; thread, answers and quotes not yet built).

- Cold start: force-stop, `am start -W`, 15 s, the `MonostrPerf` marks. The first run after the install is left out. Before: 7 runs, 6 count. After: 8 runs, 7 count.

## Result

Medians, in ms, with the range in brackets.

| | Before | After |
|---|---|---|
| `am start` TotalTime | 657 (621 to 1212) | 635 (619 to 650) |
| session ready | 189 (171 to 269) | 176 (172 to 194) |
| feed first notes | 288 (268 to 408) | 276 (268 to 291) |
| feed first counts | 644 (571 to 864) | 594 (509 to 636) |
| feed fresh page | 1494 (1279 to 2151) | 1514 (1343 to 2964) |

No difference outside the run-to-run spread; the gate is passed. The «before» series had one slow run (TotalTime 1212) that sets the upper end of its ranges. `feed fresh page` waits for the relays; each series had one late run, and a second «before» series of four runs an hour later had one at 9100 ms.

## What the code does

- Per page: one filter as before with seven kinds in it instead of three; the same limit, no second request. The live subscription has the same number of requests.
- Per note: one more tag read (`title`) for kinds 20, 21 and 22 when the note is mapped; in the list a few property reads, no new state.
- A generic repost of a kind the app cannot draw is dropped after mapping. A page that loses many of them is filled by further local rounds as before for withdrawn notes; not seen in these runs.
- A repost of an article draws the article's address card, which loads the article once per coordinate as a quoted `naddr` does.

## Found by this measurement

- The first «after» build (bfdb8e53) crashed at every start on the phone: the title code compiled a regex with the flag `(?U)`, which Android's regex engine rejects, in the mapper's static initialiser. The JVM tests accept the flag and the device tests of that time built their notes by hand. Fixed in 49dc6c08 without a regex, with a device test that maps a signed kind 20 through the real mapper.

## Not measured

- Scrolling a feed that holds many picture posts (the gallery is the one notes with pictures use).
- A feed whose follows post many generic reposts of kinds the app cannot draw.
- Whether the owner's feed held a picture post, a video post or a generic repost during the runs.

## At the head of the branch (2026-12-05)

After the gate the count request got kind 16 next to kind 6, comments and quotes for the new kinds were built. Measured again at 52d45787, same phone, same build type, nine runs; the first three runs after the install were slow (TotalTime 1253 to 1718 ms) and are left out, as the first run was above.

| Mark | Median (range), ms |
|---|---|
| `am start` TotalTime | 652 (638 to 832) |
| session ready | 183 (171 to 192) |
| feed first notes | 285 (262 to 292) |
| feed first counts | 617 (532 to 641) |
| feed fresh page | 1480 (1051 to 1944) |

Inside the spread of both earlier series.

Trial on the phone: a picture post (kind 20) with a comment under it, a video post (21) with a long text and a short video (22) opened by `nevent` from the search field; title, text, picture, video card, counts and menu as expected. Nothing was sent from the owner's account: answer, like and repost of these kinds are covered by the tests only.
