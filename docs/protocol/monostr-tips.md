# Monostr Tips: Monero payments for Nostr notes and profiles

Status: Stable
Version: 1.0

The key words MUST, MUST NOT, SHOULD and MAY are to be read as described in RFC 2119.

## Summary

This document describes four event kinds (10037, 9738, 9739, 10038) with which a user can tip a Nostr note
or a profile with a Monero payment and a watcher that detects incoming payments for recipients and confirms
them with a signed receipt. A watcher either runs as an HTTP service for registered recipients or as the
personal watcher of one recipient, reachable only over relays.

| Kind | Name | Type | Author |
|---|---|---|---|
| 10037 | payment info | replaceable | recipient |
| 9738 | tip intent | regular | sender |
| 9739 | tip receipt | regular | watcher |
| 10038 | watcher status | replaceable | watcher in pubkey form |

Amounts are whole numbers of piconero (1 XMR = 10^12 piconero).

## Compatibility promise

Version 1.0 is stable. This promise is given to three groups:

- **Recipients and senders:** a tip whose receipt was valid under any version of this protocol from 0.2 on
  stays valid and is shown by every later version of Monostr as long as the recipient's payment info names
  the watcher that signed it and the other conditions under «Validation by clients» hold. Beyond those
  conditions a receipt is never judged again by a newer rule. The watcher limit is part of the protocol: a
  receipt is judged against the recipient's current kind 10037. After the recipient changes the watcher or
  publishes a payment info without `address`, the receipts signed by the earlier watcher are no longer
  shown. The recipient decides which watcher he trusts.
- **Watcher operators:** a watcher that implements 1.0 works with every later 1.x client without an update.
  A client that implements 1.0 works with every later 1.x watcher.
- **Other clients:** a client built from this text sends tips that Monostr shows and shows Monostr's tips
  correctly, for all of 1.x.

The promise covers the wire format (kinds, tags, HTTP paths, JSON fields and their meaning) and the
validation rules of this text. It does not cover the values of limits an operator sets (rate limits, the
counts of open intents), the deployment of the reference watcher or its build version. It does not cover
the cases listed under «Undefined in 1.0».

## Roles

- **Recipient:** publishes his Monero primary address and the watcher he trusts (payment info).
- **Sender:** announces a payment (tip intent) and pays with any Monero wallet to an integrated address.
- **Watcher:** holds the recipient's private view key, detects the payment and publishes a signed
  confirmation (tip receipt). In the reference implementation (see `watcher/README.md`) a watcher keeps
  besides the view key only pubkey, address, intents and receipts and no IP logs; unregistering deletes the
  watcher account while the view key stays inactive in the scanner until it is removed by hand.
- **Client:** the software of a sender or recipient. A client that reads an event is called a reader below;
  the watcher is a reader of intents.

## The four kinds

### Rules for all four kinds

- A reader verifies the event id and the signature before it applies any rule of this text.
- Readers ignore tags they do not know.

### Tag rules for kinds 10037, 9738 and 9739

- Pubkeys, event ids, `pid` and `pid_nonce` are written in lower-case hex. A reader treats a value in upper
  or mixed case as malformed.
- Numbers in `amount` and `expiration` are written in ASCII digits 0-9.
- Where a tag that carries a value occurs more than once, a reader uses the first tag of that name. A later
  tag of the same name is never a fallback: when the first one is malformed the event is treated as if only
  that one were present. Excepted is a first tag without a value followed by a well-formed tag of the same
  name: see «Undefined in 1.0».
- Every tag of these kinds carries a value except `anon`. Writers MUST NOT send a tag that carries a value
  without its value. A reader treats such a tag standing alone as malformed.

### Payment info, kind 10037 (replaceable)

Author: recipient. `content` is empty.

```json
{
  "kind": 10037,
  "content": "",
  "tags": [
    ["address", "4..."],
    ["watcher", "https://watcher.example", "<watcher-hex-pubkey>"],
    ["network", "mainnet"],
    ["amounts", "hidden"]
  ]
}
```

- `address`: the recipient's Monero standard address (mainnet `4…`, stagenet `5…`). A subaddress or an
  integrated address is not allowed.
- `watcher`: the watcher the recipient trusts, in one of two forms told apart by the first field:
  - URL form `["watcher", "https://watcher.example", "<watcher-hex-pubkey>"]`: a watcher with the HTTP API
    (see «Watcher HTTP API»). Its relays come from `GET /v1/info`. Writers MUST use an `https://` URL and
    MUST NOT put userinfo, a query or a fragment in it. A reader uses the URL normalised: scheme and host in
    lower case, a trailing slash removed (`HTTPS://watcher.example` and `https://watcher.example/` both
    become `https://watcher.example`).
  - Pubkey form `["watcher", "<watcher-hex-pubkey>", "wss://relay1", …]` (since 0.4): a personal watcher
    without HTTP API. It names 1 to 4 relays. Each relay is a `wss://` URL without userinfo, query or
    fragment, with a public host.
  - In both forms the watcher pubkey is 64 lower-case hex digits. A first field in upper or mixed case is
    read as a URL and fails.
- A host is public when it is not an IP literal of a LAN, loopback, link-local, CGNAT or ULA range, not
  `localhost`, does not end in `.local`, `.lan`, `.home.arpa` or `.internal` and contains a dot. This
  definition never decides a `.onion` host: see «Undefined in 1.0».
- `network`: `mainnet` or `stagenet`, the network of the address.
- `amounts` (optional, since 0.5): `["amounts", "hidden"]` means the recipient wants no public amounts.
  Without the tag or with any other value amounts are public, as in 0.4. Existing events and clients keep
  working unchanged this way and further values stay possible.
- A recipient's client MUST set `hidden` only when the watcher reports `protocol` 0.5 or newer (see «Watcher
  HTTP API» and kind 10038). A watcher older than 0.5 drops every intent without `amount`, so no receipts
  would come.
- An event without an `address` tag means the recipient takes no tips.
- The private view key MUST NOT appear in any Nostr event.

A reader treats a payment info as disabled (no tips, no receipts shown) when any of these holds:

- it has no `address` tag;
- the first `address` is not a standard address (a subaddress, an integrated address or not an address);
- `network` is missing or is neither `mainnet` nor `stagenet`;
- the address belongs to another network than `network` names;
- it has no `watcher` tag;
- the first `watcher` tag's first field is neither an `https://` URL nor 64 lower-case hex digits (for
  example a bare host, an `ftp://` URL or 63 hex digits; for `http://` see «Undefined in 1.0»);
- the URL form's watcher URL has userinfo, a query or a fragment;
- the URL form's watcher pubkey is not 64 lower-case hex digits;
- the first `watcher` tag is in pubkey form and names no relay, more than 4 relays or a relay that is not
  `wss://`, has userinfo, a query or a fragment or has a host that is not public.

Clients that implement protocol 0.3 or older read the first field of `watcher` as a URL, fail on the pubkey
form and show the recipient without tips.

### Tip intent, kind 9738 (regular)

Author: sender.

```json
{
  "kind": 9738,
  "content": "optional comment",
  "tags": [
    ["e", "<note-id>"],
    ["p", "<recipient-pubkey>"],
    ["amount", "5000000000"],
    ["pid", "a1b2c3d4e5f60718"],
    ["pid_nonce", "000102030405060708090a0b0c0d0e0f"],
    ["type", "tip"],
    ["expiration", "<unix-timestamp>"]
  ]
}
```

- `p` (required): the recipient, 64 lower-case hex digits.
- `e` (optional): the note tipped, 64 lower-case hex digits. With `e` the tip is for that note, without `e`
  for the profile of the recipient in `p`. A present but malformed `e` makes the intent invalid; it does not
  count as a profile tip.
- `amount` (optional since 0.5): the amount in piconero, as a decimal string. The sender MUST leave out
  `amount` when the recipient's payment info has `["amounts", "hidden"]` and MUST write it otherwise
  (watchers before 0.5 drop intents without `amount`). A watcher from 0.5 on accepts intents with and without
  `amount`. A present `amount` that is not a whole number from 1 to 9223372036854775807 (2^63 - 1) makes the
  intent invalid. Readers accept a leading `+` and leading zeros (`+5` and `05` read as 5).
- `pid` (required): 8 bytes, 16 lower-case hex digits. It becomes the payment ID of the integrated address.
  From 0.6 on the sender derives `pid` from its signing key (see `pid_nonce`). Senders before 0.6 had to draw
  `pid` from a cryptographically secure random generator (CSPRNG), fresh for each intent. A watcher matches a
  payment to an intent by `pid` alone and accepts only the first intent per recipient and `pid`. Whoever can
  predict a `pid` could therefore publish an own intent before the real sender and have that payment
  receipted for himself.
- `pid_nonce` (since 0.6; the sender MUST set it): 16 bytes from a CSPRNG, 32 lower-case hex digits, fresh
  for each intent. With it

  `pid = hex(sha256(utf8("monostr-tips/pid") || pubkey || nonce)[0..8])`

  where `pubkey` is the 32 bytes of the key that signs the intent (with `anon` the one-time key) and `nonce`
  is the 16 bytes of `pid_nonce`. A present but malformed `pid_nonce` makes the intent invalid for every
  reader. A watcher MUST refuse an intent whose `pid` does not follow from its key and `pid_nonce`: whoever
  copies a foreign `pid` cannot make it valid under his own key. A client relies on the receipt and need not
  check the binding. An intent without `pid_nonce` is called unbound (behaviour before 0.6) and stays valid
  (see «Expiring leftovers»).
  A watcher from 0.6 on prefers the bound intent per `pid`: when a bound intent arrives after an unbound one
  with the same `pid`, it replaces that one while it is still open and has no receipt. An unbound intent
  never replaces a bound one; among unbound intents the first stays. Watchers before 0.6 ignore `pid_nonce`
  and keep matching by `pid`.
- `type`: `tip` (a tip on its own, the default in Monostr), `like` or `boost` (a tip the client couples to a
  like or a repost). The value is for display only: clients may count coupled tips at the like or repost
  button instead of as tips on their own. A reader treats a missing `type` as `tip`. A present value other
  than exactly `tip`, `like` or `boost` (`TIP` included) makes the intent invalid. Watchers copy the value
  unchanged into the receipt. Senders and watchers MUST always write `type`, because implementations before
  protocol 0.3 demand the tag (see «Expiring leftovers»).
- `expiration` (required, NIP-40): a unix timestamp as a whole number within the signed 64-bit range. A
  reader treats an intent without `expiration` or with one that is not such a number as invalid. Senders
  SHOULD set `created_at + 86400`.
- `["anon"]` (optional): the sender does not want to be named. Such an intent is signed with a one-time key
  made for this intent only and discarded afterwards. It goes only to the watcher's relays, not to the
  sender's write relays. Readers ignore a value after `anon`.
- `content`: an optional comment. Monostr sends it empty.
- Watchers ignore unknown tags and do not copy them into the receipt. Extra meaning of a tip lives in the
  intent; clients read it through the receipt's `intent` reference.

A reader (watcher or client) treats an intent as invalid when:

- `p` is missing or not 64 lower-case hex digits;
- `pid` is missing or not 16 lower-case hex digits;
- a present `e` is not 64 lower-case hex digits;
- a present `pid_nonce` is not 32 lower-case hex digits;
- a present `amount` is not a whole number from 1 to 9223372036854775807;
- a `type` tag is present but its value is not exactly `tip`, `like` or `boost` (a tag without a value
  included);
- `expiration` is missing or not a whole number within the signed 64-bit range.

The first tag of each name counts (see «Tag rules for kinds 10037, 9738 and 9739»).

Rules a watcher applies to an intent and a client need not apply (a client relies on the receipt):

- A watcher MUST refuse an intent whose `expiration` is at or before its clock.
- From 0.5.1 on a watcher MUST refuse an intent whose `expiration` is more than 48 hours (172800 seconds)
  after its `created_at`.
- A watcher MUST refuse an intent whose `created_at` is more than 300 seconds ahead of its clock.
- From 0.5.1 on a watcher keeps by default at most 500 open intents per recipient and at most 20 per
  recipient and sender; it drops an intent above that.

The sender builds the integrated address from the recipient's primary address and `pid`:

```
integrated = base58_monero(netbyte || spend_pub || view_pub || pid || keccak256(netbyte || spend_pub || view_pub || pid)[0..4])
```

Integrated netbyte: mainnet 19 (0x13), stagenet 25 (0x19).

Payment by URI: `monero:<integrated>?tx_amount=<xmr-decimal>&tx_description=<text>`.

The sender's client publishes the intent to the sender's write relays and to the watcher's relays: in the URL
form those from `GET /v1/info`, in the pubkey form those of the `watcher` tag. From 0.5.1 on the watcher's
relays go first. The `pid` is open in the intent and the watcher keeps the first intent per `pid`: whoever
reads the sender's write relays must not be able to copy the `pid` into an own intent that reaches the
watcher before the real one. The binding of `pid` to the sender (0.6) narrows this but does not close it:
unbound intents stay valid until the leftover date; a bound intent replaces an unbound one only while
that one is still open and has no receipt.

From `GET /v1/info` a client uses only `wss://` relays with a public host (as defined under kind 10037),
drops duplicates and takes at most 4 of them.

### Tip receipt, kind 9739 (regular)

Author: watcher. `content` is empty; the intent's comment is not copied.

```json
{
  "kind": 9739,
  "content": "",
  "tags": [
    ["e", "<note-id>"],
    ["p", "<recipient-pubkey>"],
    ["P", "<sender-pubkey>"],
    ["amount", "5000000000"],
    ["intent", "<intent-event-id>"],
    ["type", "tip"]
  ]
}
```

- `e`: the note of the intent. It is in the receipt exactly when the intent had one. A receipt without `e`
  counts for no note.
- `p`: the recipient.
- `P`: the author of the intent. It is in the receipt exactly when the intent had no `anon` tag. A receipt
  without `P` is an anonymous tip.
- `amount`: the amount actually received, in piconero. The tag is in the receipt exactly when the intent had
  an `amount`. A receipt without `amount` is valid and counts as a tip but adds to no sum. Readers read the
  value as in the intent: a whole number from 1 to 9223372036854775807, a leading `+` and leading zeros
  accepted.
- `intent`: the event id of the intent the payment belongs to.
- `type`: as in the intent. A missing `type` means `tip`. A watcher writes `tip` for an intent without
  `type`.
- No txid.

Tag order is not part of the protocol: readers look tags up by name.

A client drops a receipt (it does not count) when:

- a present `e` or `P` is not 64 lower-case hex digits;
- `p` is missing or not 64 lower-case hex digits;
- a present `amount` is not a whole number from 1 to 9223372036854775807;
- `type` is present but not exactly `tip`, `like` or `boost`;
- `intent` is missing or not 64 lower-case hex digits.

A watcher:

- writes one receipt per payment. Several payments with the same `pid` make one receipt each, with the same
  `intent` reference.
- publishes the receipt on its relays and the recipient's write relays (NIP-65). From 0.5.1 on only on
  `wss://` relays with a public address; it skips `ws://`, names without a dot and local endings (`.local`,
  `.lan`, …).
- from 0.5.1 on receipts only payments in blocks from the height it saw when it first stored the intent
  (minus 30 blocks of slack) or in the mempool. Older payments with the same `pid` make no receipt: otherwise
  a new intent with a copied `pid` could claim an earlier payment. The intent's `created_at` does not count
  for this, because the sender chooses it.
- publishes the receipt as soon as it sees the transaction in the mempool (0 confirmations).
- publishes a kind 5 (deletion) of the receipt when the transaction is not in a block within 60 minutes
  after the receipt.

Clients MUST respect the watcher's kind 5 on receipts: they query kind 5 with `#e` of the loaded receipt
ids and count a deleted receipt neither in number nor in sum. Only a kind 5 by the receipt's author (the
watcher) counts.

### Watcher status, kind 10038 (replaceable)

Author: a watcher in pubkey form. It publishes the status at start and then every 5 minutes on its relays.

```json
{
  "kind": 10038,
  "content": "",
  "tags": [
    ["p", "<recipient-pubkey>"],
    ["address", "4..."],
    ["network", "mainnet"],
    ["height", "3512345"],
    ["version", "0.4.0"],
    ["protocol", "1.0"]
  ]
}
```

- `p`: the recipient the watcher works for, 64 lower-case hex digits.
- `address`: the address the watcher watches, a standard address as in kind 10037. `network`: `mainnet` or
  `stagenet`. `height`: the watcher's current block height.
- A client ignores a status whose `p` is missing or not 64 lower-case hex digits or whose `address` is
  missing or not a standard address.
- `version` is the watcher's build version. `protocol` (since 0.5) is the version of this protocol the
  watcher implements. Without `protocol` the watcher is older than 0.5.
- A client counts the watcher as online when its newest status is at most 15 minutes old (`created_at`).
- Before it publishes a kind 10037 with a watcher in pubkey form a client checks that `p` is its own pubkey,
  that `network` is known and matches the network of the status `address` and that the status is fresh.
  The address for the kind 10037 comes from the status.
- Watchers in URL form publish no status.

## Validation by clients

1. The client takes the recipient from what was tipped: the author of the note or the pubkey of the
   profile.
2. It loads the recipient's current payment info (kind 10037). Every receipt is judged against this one
   payment info. Without a payment info or with a disabled one no receipt counts for that recipient.
3. A receipt counts exactly when it is well formed (see kind 9739), its author (`receipt.pubkey`) equals the
   watcher pubkey of the payment info, its `p` tag equals the recipient and no kind 5 by its author names
   it. After a change of watcher the receipts of the earlier watcher no longer count.
4. Receipts that do not count are not shown. Intents without a receipt do not count.
5. From 0.5.1 on a mainnet client treats a payment info with `network` other than `mainnet` as disabled (no
   tip, no receipts shown): test coins are worthless and must not appear as real tips. A client that runs on
   a test network treats such a payment info as enabled and shows its tips.
6. Every receipt that counts adds one tip, also several receipts for the same intent. A sum over receipts
   saturates at the largest value it can hold instead of overflowing (the vectors use 9223372036854775807):
   the recipient's watcher can sign any amount.

## Watcher HTTP API

Base: `https://<watcher>/v1/`. Authenticated endpoints use NIP-98.

| Method | Path | Auth | Body / answer |
|---|---|---|---|
| GET | `/v1/info` | – | `{"pubkey": hex, "relays": [url…], "network": "mainnet"\|"stagenet", "height": int, "version": string, "protocol": string}` |
| POST | `/v1/accounts` | NIP-98 | Body `{"address": string, "view_key": hex}`. Answer `{"watcher_pubkey": hex}`. One account per pubkey; a new POST replaces it. |
| DELETE | `/v1/accounts` | NIP-98 | Removes the account of the calling pubkey. Answer 204. |

`version` is the build version. `protocol` (since 0.5) is the watcher's protocol version as a JSON string,
`"1.0"` for this version. Without `protocol` the watcher is older than 0.5. A client reads `"protocol": null`
like a missing field; for a value that is neither a string nor `null` see «Undefined in 1.0». A client offers
«hide amounts» only when `protocol` is 0.5 or newer, compared as major.minor.

On `POST /v1/accounts` the watcher checks that `view_key · G` equals the public view key of the address and
refuses subaddresses and integrated addresses (400).

From 0.5.1 on a NIP-98 header is good once: the same event again within the time window gives 401.
Registrations are limited per client address (IPv6 per /64) and also in total per hour (an operator
setting, default 100); above that the watcher answers 429. When several pubkeys share an address, it stays
watched while one of them still has it registered; a `pid` is unique per address.

## Privacy

The watcher operator sees all incoming transactions of a registered wallet, not only tips. Recipients are
advised to use a wallet for tips only.

Public for every tip are the recipient, the amount, the time, the target note (if any) and, except with
`anon`, the sender. With `["amounts", "hidden"]` (since 0.5) the amount is left out of intent and receipt:
then the recipient, the time, the target note and, except with `anon`, the sender are public, but no
amount. Limits: the watcher still sees the amount; Monostr app versions before 0.18 still write it into the
intent; receipts published before the switch keep their amount. Monostr app versions before 0.18 drop
receipts without `amount`, so tips to recipients with hidden amounts sent from 0.18 on do not show in those
older apps at all.

An anonymous tip hides the sender from the public, the recipient and the watcher. A relay still sees the IP
address of the connection the intent comes over; only a VPN or Tor on the sender's side helps against that.
Clients send an anonymous intent over a separate connection without NIP-42 authentication.

Asking for the receipt can give the sender away too: whoever asks for the receipts to a recipient over his
authenticated connection shortly after an anonymous profile tip was announced there makes himself known to
the relay. Clients therefore fetch the receipt of an anonymous profile tip over a separate connection
without authentication as well, only from the watcher's relays. Receipts to notes do not stand out in the
general query for all notes shown. From 0.5.1 on a client also fetches the recipient's payment info for an
anonymous tip over a separate connection without authentication (under Tor on its own circuit) and does not
ask for the recipient's outbox relays: otherwise a relay would see who asked for exactly this recipient
shortly before the anonymous intent. Without Tor or a VPN the IP address stays the same.

A personal watcher (pubkey form) keeps the view key with the recipient. It scans over public nodes: a node
sees that blocks are loaded, not which address is watched. A node can withhold transactions (missing
receipts) or invent unconfirmed ones; therefore a second view-only wallet that syncs over another node must
confirm each payment with the same amount. No node can spend anything. The status shows when the watcher's
computer runs. Relays see the watcher's IP address, which kind 10037 links to the recipient for good; Tor
helps against that.

## How the protocol grows

- Versions are major.minor. Inside 1.x there are only additions: new optional tags, new optional JSON
  fields, new endpoints and new kinds. Nothing existing changes its meaning or becomes required (see
  «Expiring leftovers»).
- Every receiver ignores what it does not know: unknown tags in every event of this protocol and unknown
  fields in every JSON body.
- Four points are closed and stay closed:
  - an unknown intent `type` makes the intent invalid;
  - an unknown receipt `type` makes a client drop the receipt;
  - an unknown or missing `network` disables a payment info;
  - an unknown value of `amounts` means public amounts.

  1.x adds no `type` values: a new value would be copied into receipts and hidden by every older client. An
  addition must not need a new value of `network` or `amounts` unless the way older receivers treat it
  (stated above) is acceptable for that addition.
- A change that cannot be an addition gets new kind numbers or a `/v2/` path; 1.x stays served beside
  it. For how long is decided with that change.
- A minor version says which features a watcher has. Clients gate features on it as they do for hidden
  amounts (0.5).

## Expiring leftovers

These leftovers of earlier versions expire on **2027-07-01**. Until then everything behaves as described
above. From that date a watcher or client MAY refuse them.

| Leftover | Obsolete since | From 2027-07-01 |
|---|---|---|
| Unbound intents (no `pid_nonce`) | 0.6 | a watcher MAY refuse new ones; receipts already issued stay valid |
| Watchers without `protocol` in `/v1/info` or in the status (older than 0.5) | 0.5 | a client MAY treat them as unsupported; receipts already issued stay valid |
| The duty to always write `type` because implementations before 0.3 demand it | 0.3 | senders and watchers MAY leave out `type` when it is `tip`; readers keep the default `tip` |

## Undefined in 1.0

The following cases are left open on purpose. For each, writers MUST follow the rule given. Reader behaviour
is not defined and may differ between implementations.

- An `http://` watcher URL in the URL form of kind 10037. Writers MUST use `https://`.
- A `.onion` relay host wherever a relay is named: in the pubkey form of `watcher` in kind 10037, among the
  relays of `GET /v1/info` and among the relays a watcher publishes receipts to. Writers MUST use `wss://`
  relays with a public host.
- A tag without a value followed by a well-formed tag of the same name, in a payment info, a tip intent or
  a tip receipt. Writers MUST NOT send a tag that carries a value without its value.
- Numbers in `amount` or `expiration` written in other than ASCII digits 0-9 (for example `٥` or full-width
  `５０`). Writers MUST use ASCII digits 0-9.
- A `protocol` in `GET /v1/info` that is neither a JSON string nor `null` (for example the number `1.0`).
  Watchers MUST send `protocol` as a JSON string.

## Test vectors

The folder [`vectors/`](vectors/) holds fixed example events and HTTP answers of this protocol with the
result every implementation must reach (except the vectors the folder's `README.md` lets a client skip):
whether a reader accepts the input and which values it takes from it. It also says which side runs each
case (client, watcher or both) when a rule binds only one side. Its `README.md` describes the format, the
keys, which vectors a client may skip and how to run the vectors. Files there are only ever added: a
published vector is never changed, a new case goes into a new vector. A case without a vector is not
thereby allowed or forbidden.

## Change log

### 1.0

No new kinds, tags or fields. Watchers and clients of 0.6 stay compatible.

- The compatibility promise, the rule for how the protocol grows and the four closed points.
- Expiring leftovers with the date 2027-07-01; the cases left undefined.
- Written down, as implementations already apply them:
  - Lower-case hex for every pubkey, event id, `pid` and `pid_nonce`; the first tag of each name counts.
  - Payment info: unknown or missing `network` and an address of another network disable it; relays of the
    pubkey form must have a public host; a first field of `watcher` that is neither an `https://` URL nor a
    pubkey disables it; the watcher URL is normalised and carries no userinfo, query or fragment.
  - Intent: `expiration` is required; `amount` reaches up to 9223372036854775807 and may carry a leading `+`
    or leading zeros; `type` is compared exactly.
  - Watcher: the binding of `pid`, an expired intent, the 48 hour limit and `created_at` at most 300
    seconds ahead are watcher rules.
  - Receipt: a client drops a receipt with a malformed `e`, `p`, `P`, `amount` or `intent`, an unknown
    `type` or without `intent`; a receipt is judged against the recipient's current payment info.
  - Status: a client ignores a status without a well-formed `p` or `address`.
  - Client: relays from `GET /v1/info` are only public `wss://` relays without duplicates; a `protocol`
    of `null` reads as missing.
- `protocol` in `/v1/info` and in the watcher status: `"1.0"`.

### 0.6 (2026-11-17)

- New intent tag `pid_nonce`; `pid` is bound to the signing key (rule at the intent). A bound intent
  replaces an unbound one with the same `pid` that is still open and unpaid.
- Backwards compatible: unbound intents stay valid; watchers before 0.6 ignore the tag.
- `protocol` in `/v1/info` and in the watcher status: `"0.6"`.

Check values (`nonce = 000102030405060708090a0b0c0d0e0f`):

| pubkey | pid |
|---|---|
| `79be667ef9dcbbac55a06295ce870b07029bfcdb2dce28d959f2815b16f81798` | `bc14ada49f3e78d6` |
| `c6047f9441ed7d6d3045406e95c07cd85c778e4b8cef3ca7abac09b95c709ee5` | `4b827455c05329d0` |

### 0.5.1 (2026-11-17)

No new kinds, tags or fields; watchers and clients of 0.5 stay compatible. Rules that make abuse harder are
written down:

- Watcher: intents live at most 48 hours; at most 20 open intents per recipient and sender.
- Watcher: only payments from the block height seen when the intent was stored are receipted.
- Watcher: receipts only to public `wss://` relays of the recipient.
- Watcher API: NIP-98 without replay; registrations limited per /64 and in total; shared addresses stay
  active.
- Clients: intent to the watcher's relays first; at most 4 relays from `GET /v1/info`.
- Clients: actively query and apply the watcher's kind 5 on receipts.
- Clients: payment info for anonymous tips over a separate connection.
- Clients: a test network payment info counts as disabled in mainnet clients; sums saturate.
