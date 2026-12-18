# Monostr tips protocol: test vectors

Fixed example inputs of the Monostr tips protocol (`../monostr-tips.md`) with the result every implementation must reach, except the vectors a client may skip (see «Field keys»).
The Monostr app and the Monostr watcher run them in their tests. Other implementations are welcome to run them too.

## Files

| File | What it holds |
|---|---|
| `payment-info.json` | kind 10037 payment info events |
| `status.json` | kind 10038 watcher status events |
| `info.json` | answers of `GET /v1/info` |
| `intent.json` | kind 9738 tip intents |
| `receipt.json` | kind 9739 tip receipts |
| `SHA256SUMS` | the SHA-256 of every `*.json` file (`sha256sum *.json`); the app and the watcher check it |
| `generate.sh` | how the events were made (nak and jq, fixed timestamps); no test runs it |

## Format

Each file is a JSON array of vectors:

```json
{
  "name": "payment-info-url-form",
  "since": "0.1",
  "sides": ["client"],
  "event": { "id": "…", "pubkey": "…", "created_at": 1767225600, "kind": 10037, "tags": [], "content": "", "sig": "…" },
  "context": {},
  "expect": { "valid": true, "fields": { "address": "4…", "watcher_form": "url" } }
}
```

- `name`: unique across all files.
- `since`: the protocol version that introduced the case.
- `sides`: who runs it, `client`, `watcher` or both. A rule only one side applies is run by that side only. Which
  vectors a client may skip is said under «Field keys», after the tip intent keys.
- `event`: a signed Nostr event. An HTTP vector has `body` instead: the JSON text of the answer as a string, byte for byte.
- `context`: what the reader needs besides the input. Empty when nothing is needed.
- `expect.valid`: whether a reader accepts the input.
- `expect.fields`: the values a reader takes from an accepted input. Every key listed must match; keys left out are not
  checked. A rejected input has no fields.

A case without a vector is not thereby allowed or forbidden: the specification says which cases are undefined.

### Context keys

| Key | Meaning |
|---|---|
| `now` | the reader's clock, unix seconds (a client reading an intent need not check a time) |
| `self` | the reader's own pubkey (the recipient a client sets up) |
| `recipient` | receipts: the pubkey a client counts the tip for (the author of the tipped note or profile) |
| `payment_info` | receipts: the recipient's current kind 10037 event; `null` when the recipient has none |
| `intent` | receipts: the kind 9738 event the watcher saw paid |
| `received` | receipts: the amount the watcher received for that intent, piconero |
| `earlier_receipts` | receipts: kind 9739 events the client already holds for the same note |
| `deletions` | receipts: kind 5 events the client holds |
| `client_network` | receipts: the network the client runs on, `mainnet` or `stagenet`; when the key is absent the vector does not depend on it |

### Field keys

Payment info (kind 10037): `address`, `network`, `watcher_form` (`url` or `pubkey`), `watcher_url` (URL form),
`watcher_relays` (pubkey form, after normalising), `watcher_pubkey`, `amounts_hidden`.
`valid` means the payment info takes tips. A client running on mainnet also treats a valid stagenet payment info as
disabled; the receipt vectors with `client_network` check that rule.

Watcher status (kind 10038): `watcher_pubkey` (the event author), `recipient` (`p`), `address`, `network` (`null` when
unknown), `height`, `version`, `protocol` (`null` when missing), `online` (at most 15 minutes old at `now`), `for_self`
(`p` is `self`: a client publishes a payment info with this watcher only then).

Tip intent (kind 9738): `recipient` (`p`), `sender` (the event author), `note` (`e`, `null` for a profile tip),
`amount` (`null` when the tag is missing), `pid`, `bound`, `anon`, `type` (`tip` when the tag is missing), `expiration`,
`comment` (the `content`; only a client reads it). `bound` means on the watcher that the intent has a `pid_nonce` and
that the `pid` was checked to follow from the signing key and the nonce; on a client it means only that a well-formed
`pid_nonce` is present. The binding is a watcher rule: a client relies on the receipt and need not check it. The two
check values of the bound payment id (change log 0.6) are `intent-note-tip` (sender key) and
`intent-bound-check-value-recipient-key` (recipient key); only the watcher side of these vectors checks the derivation.

Where a tag that carries a value occurs twice the first one counts and a later one is never a fallback. A tag without
a value (for example `["p"]`) must not be sent; what a reader does with one followed by a well-formed tag of the same
name is undefined in 1.0 and has no vector. Numbers in `amount` and `expiration` are written in ASCII digits 0-9.

Vectors run by the watcher only (`sides: ["watcher"]`) hold rules the specification gives to the watcher: the
binding of `pid`, `expiration` in the past or more than 48 hours after `created_at` and `created_at` more than 300
seconds ahead. A client is not required to apply these rules. A vector of the same name ending in `-client` records
that: it shows a client that does not apply them and keeps the same event. A client that applies one of these rules
skips the `-client` vector of that rule; the `-client` vectors are the only vectors a side may skip.

Every event is correctly signed. A reader verifies the event id and the signature before it applies these rules; the
vectors do not test that.

Tip receipt (kind 9739): `watcher_pubkey` (the event author), `recipient` (`p`), `sender` (`P`, `null` for an anonymous
tip), `note` (`e`, `null` for a profile tip), `amount` (`null` when the tag is missing), `intent`, `type` (`tip` when the
tag is missing), `count` and `total` (over `earlier_receipts` that count and this receipt; `total` stops at
9223372036854775807). On a client `valid` means the receipt counts: it is well formed, its author is the watcher of
`payment_info`, its `p` is `recipient` and no kind 5 by its author in `deletions` names it. A receipt is judged against
the recipient's current payment info: after a change of watcher the receipts of the old one no longer count. On the
watcher `valid` means the watcher builds exactly this event (same id, signed by the watcher) from `intent` for
`received` at the event's `created_at`; it runs only receipts it would write. The same id binds only an implementation
that wants byte equality with the reference watcher: tag order is not part of the protocol, so another watcher passes
when its receipt carries the same tags with the same values. A kind 5 the watcher signs in `deletions`
is the one it publishes when the payment does not confirm within 60 minutes.

`GET /v1/info`: `pubkey`, `relays`, `network`, `height`, `version`, `protocol` (`null` when missing),
`supports_hidden_amounts` (`protocol` is 0.5 or newer by major.minor). `valid` false means the client cannot read the answer.

## Running them from another implementation

1. Check the files against `SHA256SUMS` (`sha256sum -c SHA256SUMS`) so you test the published cases.
2. Read each `*.json` file as a JSON array and keep the vectors whose `sides` include your side (`client` or
   `watcher`).
3. For an event vector verify id and signature, then run your reader on `event` with the values of `context`:
   use `now` as the clock, `self` as the own pubkey, `payment_info` as the recipient's current kind 10037,
   `deletions` as the kind 5 events held and so on. For an HTTP vector parse `body` as the answer.
4. Compare: your reader accepts the input exactly when `expect.valid` is true and, for an accepted input,
   yields every value listed in `expect.fields` under the key names above. Map your own types to these
   names (for example `null` for a missing value).

The Monostr watcher runs them in `watcher/internal/protocol` (Go), the Monostr app in `android/tips` and
`android/nostr` (JVM).

## Keys

The events are signed with public throwaway keys: the secret keys are 63 zeros followed by `1` (sender), `2`
(recipient), `3` (watcher) or `4` (somebody else). Never use them for anything else.

| Role | Secret key ends in | Public key |
|---|---|---|
| sender | `1` | `79be667ef9dcbbac55a06295ce870b07029bfcdb2dce28d959f2815b16f81798` |
| recipient | `2` | `c6047f9441ed7d6d3045406e95c07cd85c778e4b8cef3ca7abac09b95c709ee5` |
| watcher | `3` | `f9308a019258c31049344f85f89d5229b531c845836f99b08601f113bce036f9` |
| somebody else | `4` | `e493dbf1c10d80f3581e4904930b1404cc6c13900ee0758474fa94abe8c4cd13` |

All `created_at` values count from 1767225600 (2026-01-01 00:00 UTC).

## Lock

The vectors are part of the protocol version 1.0: a vector once published is not changed. `SHA256SUMS` holds the SHA-256
of every `*.json` file of this folder. The tests of the app and of the watcher fail when a file differs from it or is
not listed. A new case goes into a new vector (or a new file) and `SHA256SUMS` is written again with `sha256sum *.json`.
