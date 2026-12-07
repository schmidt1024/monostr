# Highlights (backlog 137): trials and performance (2026-12)

Spec `docs/superpowers/specs/2026-12-06-highlights-design.md`; plan `docs/superpowers/plans/2026-12-06-highlights.md`.

## Reader trial

Plan Task 6, Steps 3 and 4: is real text selection in the article reader good enough to ship, or does the reader fall back to quoting by paragraph?

**Result: passed.** No criterion failed in any try. Task 7 follows, Task 8 is skipped.

Pixel 7a, 2026-12-07, release build with `-Pmonostr.perf=true` (R8, release signing key) of the trial commit 2e415391, installed over the owner's app. Input by `adb shell input` (long press as a swipe that does not move, 900 ms; handle drags 1.5 s; flings 200 to 250 ms), judged on screenshots and on the composer's text read with `uiautomator dump`. Nothing was sent: every composer was closed with its X. Two articles: a long German one (31 000 characters, 12 pictures, a list of links, replies below) and a short English one with two mentions and two embedded notes.

| | Criterion | Tries | Result |
|---|---|---|---|
| P1 | A long press selects a word with handles; a handle dragged into the next paragraph selects across both | 4 | 4 passed |
| P2 | The menu shows «Copy» and «Quote» and nothing else | every menu seen (more than 15) | passed, no separator line is drawn |
| P3 | «Quote» opens the composer with exactly the selected words as `> ` lines, an empty line and the naddr, the article card under the field; «Copy» pastes the same words without `> ` | 5 quotes, 1 copy and paste | passed |
| P4 | A two-paragraph selection survives a fling of one screen down and back; «Quote» gives the same text; a handle dragged to the screen edge does not lose the selection | 5 flings, 1 edge drag | passed |
| P5 | With nothing selected: a link opens its prompt on the first tap, a mention the profile, a picture the viewer, an embedded card its target; a fling scrolls and starts no selection | links 3, mentions 3, picture 1, cards 3, more than 40 flings | passed |
| P6 | A tap outside the selection clears it | 3 | 3 passed |

Details worth keeping:

- P4 was the least trusted criterion. A selection of two paragraphs was flung three screens away, so both paragraphs had left the list. «Quote», tapped in the menu that stays at the top of the screen, still gave both paragraphs complete.
- A quote across two mentions holds their shown names (`@Scardust Official`), not their `npub`, so the quote tags nobody.
- A handle dragged from a paragraph into the embedded note below it stops at the end of the paragraph. A long press on an embedded note, a picture or a reply under the article starts no selection (it opens the target, as a tap does).
- In one try the long press landed on a full stop and selected only that; the drag then missed the small handle. This was the fixed coordinates of the script, not the reader.

### Found in the trial, not criteria

1. **List markers are quoted as lines of their own.** A selection over two list items gives `> •`, `> first item`, `> •`, `> second item`. Fixed in Task 7 (the markers leave the selection).
2. **A long press on link text opens the link prompt and starts no selection.** A list item that is one link from end to end can therefore not be the place where a selection starts; it can be reached with a handle from a neighbouring text. Left as it is: links opening on the first touch is the older promise.
3. **The menu stays on screen while the selection is scrolled away**, at the top edge, over the title «Article» and partly over the back arrow. That is the platform's placement. It is also what made the quote from three screens away possible. Left as it is.
4. **No auto-scroll** when a handle is held at the screen's edge: a selection longer than a screen needs a scroll in between (the selection survives it). The quote is cut at 1000 characters in any case.

### Reader scroll, before and after

The short article, six flings down and six up, three runs each, `dumpsys gfxinfo`. BEFORE = the build without selection (`feat/write-articles` at b3183ee4 plus marks), AFTER = the trial build.

| | Frames | Janky | 50th | 90th | 95th | 99th |
|---|---|---|---|---|---|---|
| Before, run 1 | 890 | 0 | 5 ms | 7 ms | 8 ms | 10 ms |
| Before, run 2 | 899 | 1 | 5 ms | 7 ms | 8 ms | 10 ms |
| Before, run 3 | 894 | 2 | 6 ms | 8 ms | 8 ms | 11 ms |
| After, run 1 | 884 | 1 | 5 ms | 7 ms | 8 ms | 10 ms |
| After, run 2 | 900 | 2 | 6 ms | 7 ms | 8 ms | 10 ms |
| After, run 3 | 900 | 1 | 6 ms | 8 ms | 9 ms | 12 ms |

No difference outside the run-to-run spread. The selection container costs nothing measurable on the reader's scroll path.

### Not tried

- TalkBack with the selection and its menu.
- A table and a code block (neither article had one; code blocks are outside the selection by construction and covered by the device test).
- A translated article: the trial build offers «Quote» on a shown translation too; Task 7 removes that.

## Feed and reader, before and after

Plan Task 10. A slower feed would have taken part 1 (highlights in the feed) out of the release, a slower reader part 2. Neither is slower.

Pixel 7a, 2026-12-07, release builds with `-Pmonostr.perf=true` (R8, release signing key), Tor off, the owner's real account. BEFORE = `feat/write-articles` at b3183ee4 plus the two article marks (the state before Task 1). AFTER = `feat/highlights` at a0977554 (all feature code; the commit after it adds tests only).

Not established: whether the home feed's page held a highlight during the runs. The numbers therefore cover the wider feed filter (kind 9802 asked for with the others) for certain, and the card only if one happened to be there. The card itself is covered by the device tests.

### Cold start and feed

Force-stop, `am start -W`, 15 s, the `MonostrPerf` marks. Seven runs per build, the first left out. Medians in ms, range in brackets.

| | Before | After |
|---|---|---|
| `am start` TotalTime | 646 (627 to 660) | 638 (627 to 882) |
| session ready | 180 (176 to 190) | 179 (175 to 211) |
| feed first notes | 287 (275 to 289) | 281 (274 to 309) |
| feed first counts | 721 (554 to 859) | 757 (585 to 973) |
| feed fresh page | 1973 (1562 to 4111) | 1703 (1464 to 2898) |

`feed first counts` falls into two groups in both builds (about 570 and about 850), so its median moves with how many runs land in each; `feed fresh page` waits for relays and spreads widely in both. No difference outside the run-to-run spread.

### Home feed scroll

After a cold start and 10 s, `dumpsys gfxinfo reset`, 24 swipes (`input swipe 540 1800 540 600 120`, 400 ms apart), three runs per build.

| | Frames | Janky | 50th | 90th | 95th | 99th |
|---|---|---|---|---|---|---|
| Before, run 1 | 1526 | 0.85 % | 5 ms | 6 ms | 8 ms | 16 ms |
| Before, run 2 | 1503 | 1.20 % | 5 ms | 7 ms | 9 ms | 18 ms |
| Before, run 3 | 1510 | 0.79 % | 5 ms | 7 ms | 9 ms | 16 ms |
| After, run 1 | 1500 | 0.67 % | 5 ms | 6 ms | 9 ms | 17 ms |
| After, run 2 | 1492 | 0.80 % | 5 ms | 7 ms | 11 ms | 15 ms |
| After, run 3 | 1561 | 0.90 % | 5 ms | 7 ms | 9 ms | 18 ms |

### Reader

The long German article of the trial (31 000 characters, 12 pictures), opened from its author's «Articles» tab (the search field found nothing for its `naddr`, so the plan's way in was not used). `article shown` over seven opens, the first left out; then 24 swipes as above, three runs, nothing selected.

| | Before | After |
|---|---|---|
| `article shown`, first open | 56 ms | 50 ms |
| `article shown`, opens 2 to 7 | 1 to 4 ms | 1 to 3 ms |

| Reader scroll | Frames | Janky | 50th | 90th | 95th | 99th |
|---|---|---|---|---|---|---|
| Before, run 1 | 1333 | 0.23 % | 5 ms | 7 ms | 8 ms | 11 ms |
| Before, run 2 | 1342 | 0.07 % | 5 ms | 7 ms | 8 ms | 10 ms |
| Before, run 3 | 1332 | 0.15 % | 5 ms | 7 ms | 8 ms | 10 ms |
| After, run 1 | 1338 | 0.15 % | 5 ms | 7 ms | 8 ms | 10 ms |
| After, run 2 | 1333 | 0.08 % | 5 ms | 7 ms | 8 ms | 10 ms |
| After, run 3 | 1346 | 0.07 % | 5 ms | 7 ms | 8 ms | 11 ms |

### Decision

Both parts stay in the release.

### Not measured

- A feed page known to hold several highlights, and a highlight whose `e` source has to be fetched (the passage is held back until the source is known not to be muted, so the row grows).
- Scrolling with a selection active.

## Final head, feed scroll again

After the final review's fixes (head 38b3929c: the quote card's source check, the sensitive check once per note) the home-feed scroll was measured again the same way, two series of three runs.

| | Frames | Janky | 50th | 90th | 95th | 99th |
|---|---|---|---|---|---|---|
| Series 1, run 1 | 1479 | 1.01 % | 5 ms | 6 ms | 9 ms | 17 ms |
| Series 1, run 2 | 1436 | 1.11 % | 5 ms | 10 ms | 11 ms | 21 ms |
| Series 1, run 3 | 1475 | 0.81 % | 5 ms | 8 ms | 11 ms | 16 ms |
| Series 2, run 1 | 1482 | 0.88 % | 5 ms | 7 ms | 9 ms | 16 ms |
| Series 2, run 2 | 1505 | 0.73 % | 5 ms | 6 ms | 8 ms | 15 ms |
| Series 2, run 3 | 1503 | 0.73 % | 5 ms | 6 ms | 9 ms | 16 ms |

Two runs of the first series had a higher 90th percentile (8 and 10 ms against 6 to 7 ms before); the second series, taken right after, is where the «before» build was. The feed's content differs from run to run, so this is read as spread, not as a slowdown. Cold start and reader were not measured again on this head.

## Code blocks in the selection (owner decision, 2026-12-07)

Pixel 7a, release perf build of a7472fac, a public article with a code block wider than the screen. Sideways swipes on the block (300, 600 and 900 ms, toward a scroll end too, and two quick ones in a row) scrolled or did nothing and started no selection. A long press selected a word in the code with «Copy» and «Quote»; the end handle dragged down selected to the block's end and, dragged further, into the next paragraph. «Quote» gave each code line as its own `> ` line, then the paragraph's words. A vertical fling that starts on the block scrolls the article and selects nothing. Nothing was sent. Not measured again: scroll frame times.
