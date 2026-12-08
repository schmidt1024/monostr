# Reply and mention notifications: background run and cold start

Backlog 138, spec `docs/superpowers/specs/2026-12-08-mention-notifications-design.md`. Pixel 7a, release builds with `-Pmonostr.perf=true`, the owner's account (signer app, a large local database), Wi-Fi, direct connection, 2026-12-08.

**Fewer runs than planned.** The plan asked for 10 background runs each, direct and with Tor, before and after. A periodic run cannot be forced before it is due (every 15 minutes, later in Doze), and the phone was unplugged twice, so there are one run before and six after. No series with Tor: the mention part asks no relay in the default setting. What the numbers carry and what they do not is said below.

- BEFORE: 04e4b09c (local main, the code of 0.47.0).
- AFTER 1: b6ebc889 (the branch after the final review wave).
- AFTER 2: the branch head with the bounded database reads (see «Found and fixed»).

## Cold start

`am force-stop`, `am start -W`, 14 s; seven runs each, the first of each series included.

| Mark | Before, median (range), ms | After 1, median (range), ms |
|---|---|---|
| `am start` TotalTime | 609 (587 to 715) | 603 (596 to 695) |
| session ready | 166 (157 to 236) | 172 (160 to 225) |
| feed first notes | 271 (249 to 352) | 264 (251 to 351) |
| feed first counts | 618 (540 to 707) | 617 (593 to 809) |

No difference outside the spread. Nothing of the feature is on the start path. Not measured again for AFTER 2: its change is inside the background run only.

## The mention part of a background run

`worker mentions` is the whole part: settings, the silent mute load, the database reads, the selection, posting.

| Build | Run | Process | `worker mentions`, ms | New items |
|---|---|---|---|---|
| After 1 | 14:04 | warm | 357 | 3 selected, 3 posted |
| After 1 | 14:20 | cold | 562 | none |
| After 1 | 14:36 | cold | 304 | none |
| After 1 + step times | 15:04 | cold | 574 | none |
| After 1 + step times | 15:20 | cold | 299 | none |
| After 2 | 16:04 | cold | 68 | none |

Pass mark of the plan: below 50 ms without new items. AFTER 1 failed it by a factor of 6 to 11. AFTER 2 is at 68 ms in its one run: close to the mark and not below it.

### Found and fixed

The step times of the two 15:0x runs:

| Step | 15:04, ms | 15:20, ms | After 2 (16:04), ms |
|---|---|---|---|
| refresh (skipped, the tip part fetched) | 4 | 5 | 6 |
| mute list (already loaded) | 0 | 0 | 0 |
| stored follow list | 9 | 10 | 17 |
| note items from the database | 313 | 125 | 25 |
| their parent notes from the database | 220 | 134 | 1 |
| selection | 11 | 8 | 5 |

The time was two database reads, not the network and not the signer app: every run decoded the newest 100 replies, mentions and quotes of the account and looked up the parents of all of them, although the selection takes only what is newer than the floor, the read mark and a day. Now the query carries that lower bound and parents are looked up only for notes of others that were not notified yet. Same selection, less work: with nothing unread from the last day the read returns no item (`items 0`). Notes that were notified and are still unread are decoded again each run (at most 100), only their parents are not looked up; a busy account with unread mentions will see more than the 25 ms measured here.

The 68 ms that remain are the settings reads, the follow list (17 ms) and the bounded query (25 ms) in a cold process. On the api30 emulator with an empty account the whole part took 15 ms.

### The three test mentions

Mode «Everyone» for the test, three expiring mentions from a throwaway key: the next run posted three notifications «New mention» / «Tap to open» (no sender, no text; the switches are off), seen on the phone by the owner. 357 ms with AFTER 1, of it about 300 ms the reads above. Mode set back to «People you follow» afterwards.

## The whole run

| Build | Run | Process | Wall, ms | Process CPU, ms |
|---|---|---|---|---|
| Before | 10:04 | warm | 10500 | 2572 |
| After 1 | 14:04 | warm | 13621 | 7780 |
| After 1 | 14:20 | cold | 4638 | 5947 |
| After 1 | 14:36 | cold | 4763 | 5699 |
| After 1 + step times | 15:04 | cold | 9456 | 6069 |
| After 1 + step times | 15:20 | cold | 6177 | 6157 |
| After 2 | 16:04 | cold | 8966 | 5695 |

**Not comparable.** There is one run before, in a warm process; all but one run after started the engine in a cold process, which is where their CPU time comes from, and the wall time waits for the relays (4.6 to 13.6 s within the same build). The plan's pass mark «the run is not longer outside the spread» is neither shown nor refuted by these numbers. What is known: the feature adds the `worker mentions` time to a run and nothing else, that is 68 ms now, and no relay request in the default setting.

## Old Android

Release build of b6ebc889 on the api30 emulator (Android 11): signed in with a throwaway key, a reply from a followed throwaway key, the regular run posted «New reply» / «Tap to open» (`worker mentions: 15 ms, selected 1, posted 1`), a tap in the shade opened the thread and removed the notification, no crash.

## Not measured

- A background run with Tor.
- «Show sender» with profiles that have to be fetched (up to five lookups, each bounded at 8 s).
- A before series of cold-process runs, so the whole run before and after.
- More than one run of AFTER 2, and AFTER 2 with new items.
- A tap on a notification on the Pixel (the owner opened the app from one; the path is covered by the device tests and the api30 check).
