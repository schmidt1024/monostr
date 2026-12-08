# Bookmarks search: opening the screen and one filter pass

Backlog 106, spec `docs/superpowers/specs/2026-12-08-bookmarks-search-design.md`. Pixel 7a, release builds with `-Pmonostr.perf=true`, the owner's account (signer app, a large local database), 79 bookmarks of which 4 are articles, Wi-Fi, direct connection, 2026-12-08.

- BEFORE: 7d3e7346 (local main, the base of the branch) with the `bookmarks rows` mark added by hand at the same place, not committed.
- AFTER: e811edec for the opening series. The branch head 8d726196 differs only in how a space in the query is handled and in the mark's guard for an empty list; the filter passes were read on 8d726196.

## Opening Bookmarks

`am force-stop`, start from the launcher, 7 s on the feed, then a tap on the Bookmarks tab; five runs each. `bookmarks rows` is the time from the controller's creation (the tab is opened) to the first rows in the state.

| Build | Runs, ms | Median (range), ms |
|---|---|---|
| Before | 181, 105, 110, 149, 142 | 142 (105 to 181) |
| After | 179, 147, 149, 192, 121 | 149 (121 to 192) |

No difference outside the spread. New on this path: one local read per bookmarked article (4 here, read at the same time) and one profile read from the database for their authors, before the rows show.

## One filter pass

`bookmarks filter` times the pass itself, once per applied query (250 ms after the last key press, at once when the field is emptied). The mark holds counts only, never the query.

| Query step | Rows | Shown | Pass, ms |
|---|---|---|---|
| three letters | 79 | 22 | 1 |
| three more letters | 79 | 13 | 1 |
| a second word without a match | 79 | 0 | 1 |

Far below one frame (16 ms). A space typed after the word produced no pass and no mark, as intended.

## Seen on the screen

Seen on 8d726196, when the field was still an always-visible row under the title bar. Since 1a0f7798 the field opens from an icon in the title bar (screen code only, the controller and both measured paths are unchanged); that state was not measured again.

- Opening Bookmarks does not raise the keyboard.
- With the keyboard up the list ends at the keyboard's top; the «No bookmarks match» line sits in the middle of the space above it.

## Not measured

- A list of several hundred bookmarks or many articles: the owner's list is the only real one. Each article adds database reads before the rows show; with dozens of articles the opening time should be looked at again (show the rows first, fill the article texts after).
- With Tor: the search asks no relay, so the transport does not enter.
- The first key press after opening, which may read article texts from the database for articles stored since the rows were built: no such article in the list.
- An older phone: only the Pixel 7a; no api30 run, the change uses no new platform API.
- Memory: one lower-cased string per row.
