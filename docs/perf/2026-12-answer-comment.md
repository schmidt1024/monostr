# Answer a comment under a note: cold start

Backlog 139, spec `docs/superpowers/specs/2026-12-08-answer-comment-design.md`. Pixel 7a, release builds with `-Pmonostr.perf=true`, the owner's account (signer app, a large local database), Wi-Fi, direct connection, 2026-12-08.

- BEFORE: 43bec2c2 (local main with the bookmarks search; the same app code as the branch's base f48b67c8, which adds documents only).
- AFTER: 85160c2a (the branch head's code).

## Cold start

`am force-stop`, `am start -W`, 8 s; five runs each. For AFTER the first start after the install is left out (it ran in an earlier, broken-off series: 358 ms to the first notes, as every first start after an install).

| Mark | Before, median (range), ms | After, median (range), ms |
|---|---|---|
| `am start` TotalTime | 623 (604 to 664) | 600 (593 to 605) |
| session ready | 177 (167 to 194) | 169 (162 to 175) |
| feed first notes | 281 (259 to 287) | 261 (255 to 280) |
| feed first counts | 642 (575 to 680) | 606 (514 to 656) |

No slowdown. The lower numbers after are not the change's doing: it adds one set lookup per decoded comment and nothing else on this path; the two series ran forty minutes apart.

## Not measured

- **Opening a thread with bridged comments**, which the spec asked for: the app opens no `nostr:` link, so the same thread cannot be opened twice in a comparable way from outside, and the owner's feed changes between the series. What the change does there is the same set lookup per comment; the thread's reads and requests are unchanged.
- Opening the composer on such a comment: one read of the root note from the database, the same read a comment under a poll does since 0.46.0.
- With Tor, an older phone, api30: the change uses no new platform API and asks no relay.
