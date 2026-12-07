# Write articles (backlog 52): performance (2026-12)

Spec `docs/superpowers/specs/2026-12-06-write-articles-design.md`, section Performance; plan Task 10, Step 3. A slower typing, profile or feed number would have been a finding to fix before the task closes. None was found.

Pixel 7a, release builds with `-Pmonostr.perf=true` (R8, release signing key), 2026-12-06, Tor off, the owner's real account (Amber). BEFORE = `main` at 9452c3de. AFTER = `feat/write-articles` at b3183ee4 plus the two marks `article draft written` and `article preview parsed`.

## Cold start and feed

Force-stop, `am start -W`, 15 s, the `MonostrPerf` marks. The first run after each install is left out. Before: 8 runs, 6 count (one more is left out: its log was cleared late and holds no early marks). After: 9 runs, 8 count.

Medians, in ms, with the range in brackets.

| | Before | After |
|---|---|---|
| `am start` TotalTime | 631 (614 to 1205) | 629 (622 to 645) |
| session ready | 179 (164 to 358) | 176 (175 to 181) |
| feed first notes | 282 (263 to 548) | 278 (272 to 286) |
| feed first counts | 604 (566 to 1034) | 593 (545 to 662) |
| feed fresh page | 1453 (1360 to 1838) | 1405 (1348 to 1693) |

No difference outside the run-to-run spread. The «before» series had one slow run (TotalTime 1205) that sets the upper end of its ranges, as earlier series had.

## Own profile

From the home feed a tap on the own avatar, the marks `profile header`, `profile first notes` and `profile counts` against the moment `input tap` returned (the tap is delivered shortly before, so a value can be below zero). The profile was opened once before each series, 7 runs each count.

| | Before | After |
|---|---|---|
| profile header | -17 (-22 to -2) | -13 (-39 to 12) |
| profile first notes | -17 (-22 to -2) | -13 (-39 to 12) |
| profile counts | -16 (-22 to -2) | -13 (-39 to 12) |

Header, notes and counts arrive together in both builds; the difference is inside the spread of the method (about 20 ms). The first open after an install took 200 ms to the first notes (before) and 122 ms (after), one run each.

The «Articles» tab of the own profile is new: `profile articles shown 0` came with the tab's first frame for an account without articles. An account with many own articles was not measured.

## Typing in a long text

A text of 60 000 characters (Markdown with headings, paragraphs and lists; the share target cuts a shared text to 20 000 characters, so it was pasted three times) in the note composer and in the article editor of the AFTER build. Cursor at the end, 25 hardware key events one after the other, `dumpsys gfxinfo framestats`, the 25 slowest frames (one per key), FrameCompleted minus IntendedVsync.

| | Median | Range |
|---|---|---|
| Note composer (baseline) | 102.6 ms | 91.6 to 129.3 |
| Article editor, series 1 | 97.5 ms | 85.8 to 120.7 |
| Article editor, series 2 | 90.6 ms | 77.9 to 122.6 |

The editor is not slower than the composer. Both are slow in absolute terms at this length: about 100 ms per key means the text field lays out the whole text on every key. That is how the composer behaved before this work and is the text field's cost, not the editor's own work per key (the plan's rule «constant work per key» holds: the two series do not differ from the composer). A long article is the editor's normal case, so this is worth its own backlog entry.

## Draft write and preview

| Mark | Value |
|---|---|
| `article draft written`, 20 000 chars | 14 ms |
| `article draft written`, 40 000 chars | 7 ms |
| `article draft written`, 60 000 chars | 6 ms, 22 ms, once 121 ms |
| `article preview parsed`, 60 050 chars | 51 ms, 50 ms |

Both run off the main thread. The write includes the `fd.sync()` and the rename; the one write of 121 ms fell into the typing series.

## Process death

By hand on the phone: the editor open with 60 050 characters, home, `am kill com.monostr.app` (the process was gone), the app opened again. The editor came back with all 60 050 characters; after closing it the draft was listed under «Drafts» in the Articles tab. The draft was then discarded with its menu and the dialog, the tab showed «No articles yet».

## Not measured

- Publishing: nothing was sent from the owner's account. Publish, edit and delete are covered by the unit and device tests only.
- The own profile of an account with many articles or many drafts.
- Typing in the middle of a long text and with the software keyboard's suggestions (the keys came as hardware key events).
- A cover picture or pictures in the body.
