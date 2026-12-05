# Expiring notes: feed before and after

Backlog 136, spec `docs/superpowers/specs/2026-12-05-expiring-notes-design.md`. Pixel 7a, release build with `-Pmonostr.perf=true`, the owner's account, Wi-Fi, 2026-12-05. Cold start (`am force-stop`, `am start -W`), 15 s, then the notifications tab. The first run after an install or a long pause is left out.

- BEFORE: 52d45787 (the code of local main 3a0ca0ff; later commits there are docs), 6 runs.
- AFTER: c9cc8680 (head of `feat/expiring-notes`), 9 runs.

| Mark | Before, median (range), ms | After, median (range), ms |
|---|---|---|
| `am start` TotalTime | 682 (642 to 761) | 643 (627 to 683) |
| session ready | 190 (184 to 218) | 188 (175 to 204) |
| feed first notes | 302 (287 to 326) | 287 (268 to 307) |
| feed first counts | 608 (569 to 704) | 627 (564 to 695) |
| feed fresh page | 1467 (1425 to 1556) | 1198 (1154 to 1353) |

No difference outside the run-to-run spread for the app's own marks. `feed fresh page` waits for the relays; the two series lie two hours apart, its lower values are not credited to this change.

## What the code does

- Per event in the filter every list passes: one lookup of the `expiration` tag in the JSON the filter already holds and one comparison; for a bare repost one hash lookup in the set of known expired ids; for a repost with an embedded original one substring scan of its content, and a look at the verified original only when the scan finds `expiration` or a unicode escape.
- When nothing is expired: no database read and no parse beyond what was there before.
- An expired event is deleted from the local database in the background and its id kept in memory (ids only, per session, cleared at 5000), so reply chains, the locator, quotes, threads and missing originals do not ask the relays for it again.
- Lists already held (feed, snapshot at cold start, memos of quotes and notifications): one comparison per held note when the list updates. No timer.
- Card: one more text line only for a note that has an expiration.

## Trial on the phone

The clock button, the choice with its hint and the chosen time beside the clock («1 day») were looked at in the composer; set back to Off, nothing sent from the owner's account.

## Not measured

- A feed that holds expired notes or reposts of them (none was seen in the owner's feed during the runs); the paths are covered by tests.
- Sending a note with a lifetime from the phone and its disappearance on other clients.
- Scrolling.
