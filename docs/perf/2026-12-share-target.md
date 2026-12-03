# Share target (backlog 125): performance (2026-12)

Spec `docs/superpowers/specs/2026-12-03-share-target-design.md`, section Performance; plan Task 5.

Pixel 7a, release builds with `-Pmonostr.perf=true` (R8, release signing key), 2026-12-03. BEFORE = `main` at 65c95296. AFTER = `feat/share-target` at a02e5077. Real account (Amber), phone otherwise idle. The network mode was not checked at the time; no `:tor` process ran a few minutes later, so the runs were most likely direct, the same for both builds.

## Cold start (spec: must be unchanged)

Force-stop, then `am start -W` of the launcher intent, then 20 s. Four runs each; the first run after the install is left out (after the second install it reported `TotalTime: 0` and no marks). Medians of the other three:

| | Before | After |
|---|---|---|
| `am start` TotalTime | 629 ms | 627 ms |
| session ready | 178 ms | 174 ms |
| feed first notes | 276 ms | 279 ms |
| feed fresh page | 1690 ms | 1577 ms |

Unchanged. Ranges: TotalTime 616 to 643 ms before, 619 to 629 ms after; the fresh page 1.6 to 3.0 s before, 1.3 to 1.8 s after (the network).

## Share to composer

Shares sent with `am start` to `ShareActivity` (a test picture and a test video pushed into the phone's media store, the read grant given with the intent as a share sheet gives it). Times from the device's event log: `ShareActivity` created to `MainActivity` resumed. One run each.

| | Time | `am start -W` TotalTime |
|---|---|---|
| Text, app closed | 548 ms | 786 ms |
| Video, app closed | 939 ms | 915 ms |
| Picture, composer already open | 74 ms and 76 ms | |

With the app closed the time is the process start. `ShareActivity` itself took 36 ms (text) and 113 ms (video) from its resume to starting `MainActivity`; with the app open the whole hand-over is under 80 ms. The composer with the text or the waiting tile was on the screenshot taken a few seconds later; the moment the tile is drawn has no mark and was not timed.

## Seen on the Pixel

- Text into a closed app: the composer opens with the text, Post on.
- Picture into the open composer: joins the draft's text as a waiting tile with «Not uploaded yet» and «Upload», Post off.
- Video into a closed app: waiting tile; `dumpsys activity permissions` shows the read grant for the media store's video URI held by `MainActivity` after `ShareActivity` is gone. The upload itself was not started (it would have gone out from the owner's account).
- The draft text survived the force-stop between the shares; the waiting tile did not, as designed.
- A picture sent without a read grant (a mistake in the first test command) was dropped with the limit message «Up to 20 pictures per note», which does not fit an unreadable picture.
- A waiting video tile is a dark tile with only the «not uploaded» mark; nothing says it is a video.

## Not measured

- Several pictures at once (`SEND_MULTIPLE`) and shares from a real gallery or browser: by hand.
- «Upload» and Post.
