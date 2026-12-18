# 148 watcher deletes the view key: performance

App: no code path changed (one string), so no Pixel trace.

Watcher: «Disable tips» makes one more HTTP call inside the Docker network (`delete_accounts`, one LMDB
write transaction). Each sweep makes one `list_accounts` call and one store query per inactive address.
The sweep does not log its duration; the cost of the added call is measured directly.

To measure on stagenet (rollout steps 1.2 and 1.8), then on mainnet after step 4:

| Measure | Before (v1.0.1) | After (1.0.6-p1) |
|---|---|---|
| `time … monero-lws-admin list_accounts` (stagenet) | not measured (stack was not running) | 0.18 s |
| inactive accounts (stagenet) | 1 | 0 after the first sweep |
| memory `stagenet-lws` (`docker stats`, limit 512 MB) | not measured | 32 to 38 MiB |
| memory `stagenet-watcher` (limit 256 MB) | not measured | 6 to 11 MiB |
| `time … list_accounts` (mainnet) | 0.28 s | 0.25 s |
| memory `monero-lws` mainnet | 33 MiB (after 8 weeks) | 41 MiB (12 minutes after start) |
| memory `watcher` mainnet (limit 256 MB) | 25 MiB | 22 MiB |

Measured 2026-12-18. The first sweep deleted all inactive addresses in one pass; no slowdown seen. Memory of monero-lws to be read again before step 5 (2026-12-21).
