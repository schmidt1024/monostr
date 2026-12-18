#!/usr/bin/env bash
# Builds the example events («vectors») of the Monostr tips protocol and writes the JSON files of this folder.
#
#   docs/protocol/vectors/generate.sh           writes payment-info.json, status.json, info.json, intent.json and receipt.json
#   NAK=/path/to/nak docs/protocol/vectors/generate.sh
#
# Kept so that a reader can see how every event was made; no test runs it. Needs nak (github.com/fiatjaf/nak)
# and jq. Nothing is sent anywhere: nak gets no relay and reads /dev/null. Nothing reads the clock: every
# created_at is fixed, so a second run writes the same bytes (BIP-340 signatures by nak are deterministic).
#
# The keys are public throwaway test keys, all zero but the last byte. Never use them for anything else.
set -euo pipefail

cd "$(dirname "$0")"
NAK="${NAK:-nak}"

SENDER_SEC=0000000000000000000000000000000000000000000000000000000000000001
RECIPIENT_SEC=0000000000000000000000000000000000000000000000000000000000000002
WATCHER_SEC=0000000000000000000000000000000000000000000000000000000000000003
STRANGER_SEC=0000000000000000000000000000000000000000000000000000000000000004

SENDER_PK=$("$NAK" key public "$SENDER_SEC")
RECIPIENT_PK=$("$NAK" key public "$RECIPIENT_SEC")
WATCHER_PK=$("$NAK" key public "$WATCHER_SEC")
STRANGER_PK=$("$NAK" key public "$STRANGER_SEC")

BASE=1767225600

# Monero addresses of spend secret 1 (android/monero/src/test/resources/vectors.json, made with monero-python).
MAINNET=42nsXK8WbVGTNayQ6Kjw5UdgqbQY5KCCufdxdCgF7NgTfjC69Mna7DJSYyie77hZTQ8H92G2HwgFhgEUYnDzrnLnQdF28r3
STAGENET=52zucA3UF6NTNayQ6Kjw5UdgqbQY5KCCufdxdCgF7NgTfjC69Mna7DJSYyie77hZTQ8H92G2HwgFhgEUYnDzrnLnQf9eTdc
# The same public keys as a mainnet subaddress (prefix 42) and as an integrated address with pid 0123456789abcdef.
SUBADDRESS=83d1rgnMBugTNayQ6Kjw5UdgqbQY5KCCufdxdCgF7NgTfjC69Mna7DJSYyie77hZTQ8H92G2HwgFhgEUYnDzrnLnQcDvCUm
INTEGRATED=4CVYY7x1CknTNayQ6Kjw5UdgqbQY5KCCufdxdCgF7NgTfjC69Mna7DJSYyie77hZTQ8H92G2HwgFhgEUYnDzrnLnbxc5xHroTU8U3vykdq
# A second mainnet address (vectors.json, second entry), for an event with two address tags.
MAINNET_2=49qUXGDJkmKec7SCQmAMLBGUAFk9ikkEAX9yFKNFvvHe3JFr9Bpbs7ejM5HBGqzAV6V8J3qkfqCoQLEVX4M2Y59TShdHphX

# ev SECRET CREATED_AT KIND [nak tag flags…]: one signed event, content empty.
ev() {
  local sec=$1 ts=$2 kind=$3
  shift 3
  "$NAK" event --sec "$sec" --ts "$ts" -k "$kind" -c '' "$@" < /dev/null
}

# vec NAME SINCE SIDES EVENT CONTEXT VALID FIELDS: one vector with an event (SIDES like '["client"]').
vec() {
  jq -cn --arg name "$1" --arg since "$2" --argjson sides "$3" --argjson event "$4" --argjson context "$5" \
    --argjson valid "$6" --argjson fields "$7" \
    '{name: $name, since: $since, sides: $sides, event: $event, context: $context, expect: {valid: $valid, fields: $fields}}'
}

# hvec NAME SINCE SIDES BODY VALID FIELDS: one vector with an HTTP body (the JSON text as a string).
hvec() {
  jq -cn --arg name "$1" --arg since "$2" --argjson sides "$3" --arg body "$4" \
    --argjson valid "$5" --argjson fields "$6" \
    '{name: $name, since: $since, sides: $sides, body: $body, context: {}, expect: {valid: $valid, fields: $fields}}'
}

# write FILE: the vectors read from stdin (one per line) as a pretty JSON array.
write() {
  jq -s '.' > "$1"
}

CLIENT='["client"]'

# ---------------------------------------------------------------- kind 10037 payment info (author: recipient)

pi() { ev "$RECIPIENT_SEC" "$BASE" 10037 "$@"; }

url_fields() { # url_fields ADDRESS NETWORK URL HIDDEN
  jq -cn --arg a "$1" --arg n "$2" --arg u "$3" --arg w "$WATCHER_PK" --argjson h "$4" \
    '{address: $a, network: $n, watcher_form: "url", watcher_url: $u, watcher_pubkey: $w, amounts_hidden: $h}'
}

pubkey_fields() { # pubkey_fields RELAY…
  jq -cn --arg a "$MAINNET" --arg w "$WATCHER_PK" '$ARGS.positional as $r
    | {address: $a, network: "mainnet", watcher_form: "pubkey", watcher_pubkey: $w, watcher_relays: $r, amounts_hidden: false}' \
    --args "$@"
}

URL_WATCHER="watcher=https://watcher.example;$WATCHER_PK"

{
  vec payment-info-url-form 0.1 "$CLIENT" \
    "$(pi -t "address=$MAINNET" -t "$URL_WATCHER" -t network=mainnet)" '{}' true \
    "$(url_fields "$MAINNET" mainnet https://watcher.example false)"
  vec payment-info-pubkey-form-1-relay 0.4 "$CLIENT" \
    "$(pi -t "address=$MAINNET" -t "watcher=$WATCHER_PK;wss://relay1.example" -t network=mainnet)" '{}' true \
    "$(pubkey_fields wss://relay1.example)"
  vec payment-info-pubkey-form-4-relays 0.4 "$CLIENT" \
    "$(pi -t "address=$MAINNET" -t "watcher=$WATCHER_PK;wss://relay1.example;wss://relay2.example;wss://relay3.example;wss://relay4.example" -t network=mainnet)" '{}' true \
    "$(pubkey_fields wss://relay1.example wss://relay2.example wss://relay3.example wss://relay4.example)"
  vec payment-info-pubkey-form-no-relay 0.4 "$CLIENT" \
    "$(pi -t "address=$MAINNET" -t "watcher=$WATCHER_PK" -t network=mainnet)" '{}' false '{}'
  vec payment-info-pubkey-form-5-relays 0.4 "$CLIENT" \
    "$(pi -t "address=$MAINNET" -t "watcher=$WATCHER_PK;wss://relay1.example;wss://relay2.example;wss://relay3.example;wss://relay4.example;wss://relay5.example" -t network=mainnet)" '{}' false '{}'
  vec payment-info-pubkey-form-ws-relay 0.4 "$CLIENT" \
    "$(pi -t "address=$MAINNET" -t "watcher=$WATCHER_PK;ws://relay1.example" -t network=mainnet)" '{}' false '{}'
  vec payment-info-pubkey-form-relay-with-userinfo 0.4 "$CLIENT" \
    "$(pi -t "address=$MAINNET" -t "watcher=$WATCHER_PK;wss://user@relay1.example" -t network=mainnet)" '{}' false '{}'
  vec payment-info-pubkey-form-relay-with-query 0.4 "$CLIENT" \
    "$(pi -t "address=$MAINNET" -t "watcher=$WATCHER_PK;wss://relay1.example/?a=b" -t network=mainnet)" '{}' false '{}'
  vec payment-info-pubkey-form-relay-with-fragment 0.4 "$CLIENT" \
    "$(pi -t "address=$MAINNET" -t "watcher=$WATCHER_PK;wss://relay1.example/#a" -t network=mainnet)" '{}' false '{}'
  vec payment-info-pubkey-form-local-relay 0.4 "$CLIENT" \
    "$(pi -t "address=$MAINNET" -t "watcher=$WATCHER_PK;wss://192.168.1.10" -t network=mainnet)" '{}' false '{}'
  vec payment-info-hidden-amounts 0.5 "$CLIENT" \
    "$(pi -t "address=$MAINNET" -t "$URL_WATCHER" -t network=mainnet -t amounts=hidden)" '{}' true \
    "$(url_fields "$MAINNET" mainnet https://watcher.example true)"
  vec payment-info-unknown-amounts-value 0.5 "$CLIENT" \
    "$(pi -t "address=$MAINNET" -t "$URL_WATCHER" -t network=mainnet -t amounts=rounded)" '{}' true \
    "$(url_fields "$MAINNET" mainnet https://watcher.example false)"
  vec payment-info-no-address 0.1 "$CLIENT" \
    "$(pi -t "$URL_WATCHER" -t network=mainnet)" '{}' false '{}'
  vec payment-info-no-tags 0.1 "$CLIENT" \
    "$(pi)" '{}' false '{}'
  vec payment-info-no-watcher 0.1 "$CLIENT" \
    "$(pi -t "address=$MAINNET" -t network=mainnet)" '{}' false '{}'
  vec payment-info-url-form-upper-case-watcher-pubkey 0.1 "$CLIENT" \
    "$(pi -t "address=$MAINNET" -t "watcher=https://watcher.example;${WATCHER_PK^^}" -t network=mainnet)" '{}' false '{}'
  vec payment-info-stagenet 0.1 "$CLIENT" \
    "$(pi -t "address=$STAGENET" -t "$URL_WATCHER" -t network=stagenet)" '{}' true \
    "$(url_fields "$STAGENET" stagenet https://watcher.example false)"
  vec payment-info-unknown-network 0.1 "$CLIENT" \
    "$(pi -t "address=$MAINNET" -t "$URL_WATCHER" -t network=testnet)" '{}' false '{}'
  vec payment-info-no-network 0.1 "$CLIENT" \
    "$(pi -t "address=$MAINNET" -t "$URL_WATCHER")" '{}' false '{}'
  vec payment-info-network-mismatch 0.1 "$CLIENT" \
    "$(pi -t "address=$MAINNET" -t "$URL_WATCHER" -t network=stagenet)" '{}' false '{}'
  vec payment-info-subaddress 0.1 "$CLIENT" \
    "$(pi -t "address=$SUBADDRESS" -t "$URL_WATCHER" -t network=mainnet)" '{}' false '{}'
  vec payment-info-integrated-address 0.1 "$CLIENT" \
    "$(pi -t "address=$INTEGRATED" -t "$URL_WATCHER" -t network=mainnet)" '{}' false '{}'
  # Hex case: the watcher pubkey in mixed case (URL form) and in upper or mixed case (pubkey form).
  HALF=${WATCHER_PK:0:32}
  MIXED_PK="${HALF^^}${WATCHER_PK:32}" # first half upper case, second half lower case
  vec payment-info-url-form-mixed-case-watcher-pubkey 0.1 "$CLIENT" \
    "$(pi -t "address=$MAINNET" -t "watcher=https://watcher.example;$MIXED_PK" -t network=mainnet)" '{}' false '{}'
  vec payment-info-pubkey-form-upper-case-watcher-pubkey 0.4 "$CLIENT" \
    "$(pi -t "address=$MAINNET" -t "watcher=${WATCHER_PK^^};wss://relay1.example" -t network=mainnet)" '{}' false '{}'
  vec payment-info-pubkey-form-mixed-case-watcher-pubkey 0.4 "$CLIENT" \
    "$(pi -t "address=$MAINNET" -t "watcher=$MIXED_PK;wss://relay1.example" -t network=mainnet)" '{}' false '{}'
  # First watcher field that is neither a URL nor 64 hex digits.
  vec payment-info-watcher-bare-host 0.1 "$CLIENT" \
    "$(pi -t "address=$MAINNET" -t "watcher=watcher.example;$WATCHER_PK" -t network=mainnet)" '{}' false '{}'
  vec payment-info-watcher-ftp-url 0.1 "$CLIENT" \
    "$(pi -t "address=$MAINNET" -t "watcher=ftp://watcher.example;$WATCHER_PK" -t network=mainnet)" '{}' false '{}'
  vec payment-info-watcher-63-hex-digits 0.4 "$CLIENT" \
    "$(pi -t "address=$MAINNET" -t "watcher=${WATCHER_PK:1};wss://relay1.example" -t network=mainnet)" '{}' false '{}'
  # URL spellings: watcher_url is what a reader keeps after normalising.
  vec payment-info-url-form-trailing-slash 0.1 "$CLIENT" \
    "$(pi -t "address=$MAINNET" -t "watcher=https://watcher.example/;$WATCHER_PK" -t network=mainnet)" '{}' true \
    "$(url_fields "$MAINNET" mainnet https://watcher.example false)"
  vec payment-info-url-form-upper-case-scheme 0.1 "$CLIENT" \
    "$(pi -t "address=$MAINNET" -t "watcher=HTTPS://watcher.example;$WATCHER_PK" -t network=mainnet)" '{}' true \
    "$(url_fields "$MAINNET" mainnet https://watcher.example false)"
  # Repeated tags: the first one counts, a later one is never a fallback.
  vec payment-info-two-watcher-tags 0.4 "$CLIENT" \
    "$(pi -t "address=$MAINNET" -t "$URL_WATCHER" -t "watcher=$WATCHER_PK;wss://relay1.example" -t network=mainnet)" '{}' true \
    "$(url_fields "$MAINNET" mainnet https://watcher.example false)"
  vec payment-info-two-watcher-tags-first-invalid 0.4 "$CLIENT" \
    "$(pi -t "address=$MAINNET" -t "watcher=$WATCHER_PK" -t "$URL_WATCHER" -t network=mainnet)" '{}' false '{}'
  vec payment-info-two-address-tags 0.1 "$CLIENT" \
    "$(pi -t "address=$MAINNET" -t "address=$MAINNET_2" -t "$URL_WATCHER" -t network=mainnet)" '{}' true \
    "$(url_fields "$MAINNET" mainnet https://watcher.example false)"
  vec payment-info-unknown-tag 0.1 "$CLIENT" \
    "$(pi -t "address=$MAINNET" -t "$URL_WATCHER" -t network=mainnet -t "x-future=1;2;3")" '{}' true \
    "$(url_fields "$MAINNET" mainnet https://watcher.example false)"
} | write payment-info.json

# ---------------------------------------------------------------- kind 10038 watcher status (author: personal watcher)

st() { # st P [extra nak flags…]: a status of the watcher for P
  local p=$1
  shift
  ev "$WATCHER_SEC" "$BASE" 10038 -t "p=$p" -t "address=$MAINNET" -t network=mainnet -t height=3512345 -t version=0.6.0 "$@"
}

st_fields() { # st_fields P PROTOCOL ONLINE FOR_SELF (PROTOCOL as JSON)
  jq -cn --arg w "$WATCHER_PK" --arg p "$1" --arg a "$MAINNET" --argjson pr "$2" --argjson on "$3" --argjson me "$4" \
    '{watcher_pubkey: $w, recipient: $p, address: $a, network: "mainnet", height: 3512345, version: "0.6.0",
      protocol: $pr, online: $on, for_self: $me}'
}

ctx() { # ctx NOW: the client's clock and its own pubkey (the recipient's)
  jq -cn --argjson now "$1" --arg me "$RECIPIENT_PK" '{now: $now, self: $me}'
}

{
  vec status-with-protocol 0.5 "$CLIENT" \
    "$(st "$RECIPIENT_PK" -t protocol=0.6)" "$(ctx $((BASE + 60)))" true \
    "$(st_fields "$RECIPIENT_PK" '"0.6"' true true)"
  vec status-without-protocol 0.4 "$CLIENT" \
    "$(st "$RECIPIENT_PK")" "$(ctx $((BASE + 60)))" true \
    "$(st_fields "$RECIPIENT_PK" null true true)"
  vec status-15-minutes-old 0.4 "$CLIENT" \
    "$(st "$RECIPIENT_PK" -t protocol=0.6)" "$(ctx $((BASE + 900)))" true \
    "$(st_fields "$RECIPIENT_PK" '"0.6"' true true)"
  vec status-15-minutes-1-second-old 0.4 "$CLIENT" \
    "$(st "$RECIPIENT_PK" -t protocol=0.6)" "$(ctx $((BASE + 901)))" true \
    "$(st_fields "$RECIPIENT_PK" '"0.6"' false true)"
  vec status-p-of-somebody-else 0.4 "$CLIENT" \
    "$(st "$STRANGER_PK" -t protocol=0.6)" "$(ctx $((BASE + 60)))" true \
    "$(st_fields "$STRANGER_PK" '"0.6"' true false)"
  vec status-upper-case-p 0.4 "$CLIENT" \
    "$(st "${RECIPIENT_PK^^}" -t protocol=0.6)" "$(ctx $((BASE + 60)))" false '{}'
  vec status-unknown-tag 0.4 "$CLIENT" \
    "$(st "$RECIPIENT_PK" -t protocol=0.6 -t "x-future=1;2;3")" "$(ctx $((BASE + 60)))" true \
    "$(st_fields "$RECIPIENT_PK" '"0.6"' true true)"
} | write status.json

# ---------------------------------------------------------------- GET /v1/info (answer of a watcher in URL form)

info() { # info VERSION [PROTOCOL_JSON [EXTRA_JSON_MEMBERS]]: the body as compact JSON text
  local body
  body=$(jq -cn --arg w "$WATCHER_PK" --arg v "$1" \
    '{pubkey: $w, relays: ["wss://relay1.example", "wss://relay2.example"], network: "mainnet", height: 3512345, version: $v}')
  [[ $# -ge 2 ]] && body=$(jq -c --argjson p "$2" '. + {protocol: $p}' <<< "$body")
  [[ $# -ge 3 ]] && body=$(jq -c --argjson x "$3" '. + $x' <<< "$body")
  printf '%s' "$body"
}

info_fields() { # info_fields VERSION PROTOCOL_JSON HIDDEN
  jq -cn --arg w "$WATCHER_PK" --arg v "$1" --argjson p "$2" --argjson h "$3" \
    '{pubkey: $w, relays: ["wss://relay1.example", "wss://relay2.example"], network: "mainnet", height: 3512345,
      version: $v, protocol: $p, supports_hidden_amounts: $h}'
}

{
  hvec info-0.4-shape 0.1 "$CLIENT" "$(info 0.4.0)" true "$(info_fields 0.4.0 null false)"
  hvec info-0.6-shape 0.5 "$CLIENT" "$(info 0.6.0 '"0.6"')" true "$(info_fields 0.6.0 '"0.6"' true)"
  hvec info-1.0-shape 1.0 "$CLIENT" "$(info 1.0.0 '"1.0"')" true "$(info_fields 1.0.0 '"1.0"' true)"
  hvec info-1.0-unknown-field 1.0 "$CLIENT" "$(info 1.0.0 '"1.0"' '{"future": {"a": [1]}}')" true \
    "$(info_fields 1.0.0 '"1.0"' true)"
  hvec info-protocol-null 0.5 "$CLIENT" "$(info 0.6.0 null)" true "$(info_fields 0.6.0 null false)"
} | write info.json

# ---------------------------------------------------------------- kind 9738 tip intent (author: sender)

# bound_pid PUBKEY NONCE: hex(sha256(utf8("monostr-tips/pid") || pubkey || nonce)[0..8]) (tips 0.6).
bound_pid() {
  { printf 'monostr-tips/pid'; printf '%s%s' "$1" "$2" | xxd -r -p; } | sha256sum | cut -c1-16
}

NONCE=000102030405060708090a0b0c0d0e0f
NONCE_2=f0e0d0c0b0a090807060504030201000
# The two check values of the change log 0.6 (nonce 000102…0f).
PID_SENDER=$(bound_pid "$SENDER_PK" "$NONCE")
PID_RECIPIENT=$(bound_pid "$RECIPIENT_PK" "$NONCE")
[[ $PID_SENDER == bc14ada49f3e78d6 && $PID_RECIPIENT == 4b827455c05329d0 ]] || { echo "bound pid check values differ" >&2; exit 1; }
PID_STRANGER=$(bound_pid "$STRANGER_PK" "$NONCE")
PID_SENDER_2=$(bound_pid "$SENDER_PK" "$NONCE_2")
UNBOUND_PID=a1b2c3d4e5f60718

# mixed HEX: the hex digits at odd positions in upper case; fails unless both cases remain.
mixed() {
  local out='' i c
  for ((i = 0; i < ${#1}; i++)); do
    c=${1:i:1}
    ((i % 2)) && c=${c^^}
    out+=$c
  done
  [[ $out =~ [a-f] && $out =~ [A-F] ]] || { echo "mixed $1: not mixed" >&2; exit 1; }
  printf '%s' "$out"
}
NOTE=5c83da7c8f2f4c6a0b4e9e1d3a2b1c0d9e8f7a6b5c4d3e2f1a0b9c8d7e6f5a4b
NOTE_2=0f1e2d3c4b5a69788796a5b4c3d2e1f00f1e2d3c4b5a69788796a5b4c3d2e1f0
AMOUNT=5000000000
EXP=$((BASE + 86400))
BOTH='["client","watcher"]'
WATCHER_ONLY='["watcher"]'
NOW=$(jq -cn --argjson now $((BASE + 60)) '{now: $now}')

# it SECRET [nak tag flags…]: an intent created at BASE, content empty unless -c follows.
it() {
  local sec=$1
  shift
  ev "$sec" "$BASE" 9738 "$@"
}

# The well-formed tags of a note tip by the sender, bound with the first check value; leave one out with an
# empty override: TAG_E= TAG_AMOUNT= … (each holds a full nak -t argument).
base_tags() {
  local e=${TAG_E-"e=$NOTE"} p=${TAG_P-"p=$RECIPIENT_PK"} a=${TAG_AMOUNT-"amount=$AMOUNT"} pid=${TAG_PID-"pid=$PID_SENDER"}
  local n=${TAG_NONCE-"pid_nonce=$NONCE"} t=${TAG_TYPE-"type=tip"} x=${TAG_EXP-"expiration=$EXP"}
  local tag
  for tag in "$e" "$p" "$a" "$pid" "$n" "$t" "$x"; do
    [[ -n $tag ]] && printf '%s\n' -t "$tag"
  done
}

# si [nak tag flags…]: a sender intent with the base tags (after overrides) plus the extra flags.
si() {
  local -a tags
  mapfile -t tags < <(base_tags)
  it "$SENDER_SEC" "${tags[@]}" "$@"
}

# in_fields [jq assignments…]: the fields of the base intent, changed by the jq filter given.
in_fields() {
  jq -cn --arg s "$SENDER_PK" --arg r "$RECIPIENT_PK" --arg e "$NOTE" --argjson a "$AMOUNT" --arg pid "$PID_SENDER" \
    --argjson x "$EXP" \
    "{recipient: \$r, sender: \$s, note: \$e, amount: \$a, pid: \$pid, bound: true, anon: false, type: \"tip\",
      expiration: \$x} | ${1:-.}"
}

{
  # Accepted intents.
  vec intent-note-tip 0.6 "$BOTH" "$(si)" "$NOW" true "$(in_fields)"
  vec intent-profile-tip 0.6 "$BOTH" "$(TAG_E='' si)" "$NOW" true "$(in_fields '.note = null')"
  vec intent-anonymous 0.6 "$BOTH" \
    "$(TAG_PID="pid=$PID_STRANGER" base_tags | { mapfile -t t; it "$STRANGER_SEC" "${t[@]}" -t anon; })" "$NOW" true \
    "$(in_fields ".sender = \"$STRANGER_PK\" | .pid = \"$PID_STRANGER\" | .anon = true")"
  vec intent-without-amount 0.6 "$BOTH" "$(TAG_AMOUNT='' si)" "$NOW" true "$(in_fields '.amount = null')"
  vec intent-bound-check-value-recipient-key 0.6 "$BOTH" \
    "$(TAG_P="p=$STRANGER_PK" TAG_PID="pid=$PID_RECIPIENT" base_tags | { mapfile -t t; it "$RECIPIENT_SEC" "${t[@]}"; })" \
    "$NOW" true \
    "$(in_fields ".sender = \"$RECIPIENT_PK\" | .recipient = \"$STRANGER_PK\" | .pid = \"$PID_RECIPIENT\"")"
  vec intent-unbound 0.1 "$BOTH" "$(TAG_NONCE='' TAG_PID="pid=$UNBOUND_PID" si)" "$NOW" true \
    "$(in_fields ".pid = \"$UNBOUND_PID\" | .bound = false")"
  vec intent-type-like 0.6 "$BOTH" "$(TAG_TYPE=type=like si)" "$NOW" true "$(in_fields '.type = "like"')"
  vec intent-type-boost 0.6 "$BOTH" "$(TAG_TYPE=type=boost si)" "$NOW" true "$(in_fields '.type = "boost"')"
  vec intent-no-type 0.6 "$BOTH" "$(TAG_TYPE='' si)" "$NOW" true "$(in_fields)"
  vec intent-with-comment 0.6 "$BOTH" \
    "$(base_tags | { mapfile -t t; "$NAK" event --sec "$SENDER_SEC" --ts "$BASE" -k 9738 -c 'Thanks for the note!' "${t[@]}" < /dev/null; })" \
    "$NOW" true "$(in_fields '.comment = "Thanks for the note!"')"
  vec intent-unknown-tag 0.6 "$BOTH" "$(si -t "x-future=1;2;3")" "$NOW" true "$(in_fields)"
  vec intent-expiration-48-hours 0.6 "$BOTH" "$(TAG_EXP="expiration=$((BASE + 172800))" si)" "$NOW" true \
    "$(in_fields ".expiration = $((BASE + 172800))")"
  vec intent-created-at-300-seconds-ahead 0.6 "$BOTH" "$(si)" "$(jq -cn --argjson now $((BASE - 300)) '{now: $now}')" true \
    "$(in_fields)"

  # Rejected intents: each differs from intent-note-tip in one point only (intent-no-pid and intent-pid-15-hex-digits
  # also drop pid_nonce, so the pid alone is wrong and no binding check is reached).
  vec intent-e-63-hex-digits 0.6 "$BOTH" "$(TAG_E="e=${NOTE:1}" si)" "$NOW" false '{}'
  vec intent-e-upper-case 0.6 "$BOTH" "$(TAG_E="e=${NOTE^^}" si)" "$NOW" false '{}'
  vec intent-e-mixed-case 0.6 "$BOTH" "$(TAG_E="e=$(mixed "$NOTE")" si)" "$NOW" false '{}'
  vec intent-e-without-value 0.6 "$BOTH" "$(TAG_E=e si)" "$NOW" false '{}'
  vec intent-no-p 0.6 "$BOTH" "$(TAG_P='' si)" "$NOW" false '{}'
  vec intent-p-upper-case 0.6 "$BOTH" "$(TAG_P="p=${RECIPIENT_PK^^}" si)" "$NOW" false '{}'
  vec intent-p-mixed-case 0.6 "$BOTH" "$(TAG_P="p=$(mixed "$RECIPIENT_PK")" si)" "$NOW" false '{}'
  vec intent-no-pid 0.6 "$BOTH" "$(TAG_PID='' TAG_NONCE='' si)" "$NOW" false '{}'
  vec intent-pid-upper-case 0.6 "$BOTH" "$(TAG_PID="pid=${PID_SENDER^^}" si)" "$NOW" false '{}'
  vec intent-pid-mixed-case 0.6 "$BOTH" "$(TAG_PID="pid=$(mixed "$PID_SENDER")" si)" "$NOW" false '{}'
  vec intent-pid-15-hex-digits 0.6 "$BOTH" "$(TAG_NONCE='' TAG_PID="pid=${UNBOUND_PID:1}" si)" "$NOW" false '{}'
  vec intent-pid-nonce-upper-case 0.6 "$BOTH" "$(TAG_NONCE="pid_nonce=${NONCE^^}" si)" "$NOW" false '{}'
  vec intent-pid-nonce-mixed-case 0.6 "$BOTH" "$(TAG_NONCE="pid_nonce=${NONCE:0:31}F" si)" "$NOW" false '{}'
  vec intent-pid-nonce-30-hex-digits 0.6 "$BOTH" "$(TAG_NONCE="pid_nonce=${NONCE:2}" si)" "$NOW" false '{}'
  vec intent-pid-nonce-without-value 0.6 "$BOTH" "$(TAG_NONCE=pid_nonce si)" "$NOW" false '{}'
  vec intent-type-unknown 0.6 "$BOTH" "$(TAG_TYPE=type=zap si)" "$NOW" false '{}'
  vec intent-type-upper-case 0.6 "$BOTH" "$(TAG_TYPE=type=TIP si)" "$NOW" false '{}'
  vec intent-type-without-value 0.6 "$BOTH" "$(TAG_TYPE=type si)" "$NOW" false '{}'
  vec intent-p-without-value 0.6 "$BOTH" "$(TAG_P=p si)" "$NOW" false '{}'
  vec intent-expiration-without-value 0.6 "$BOTH" "$(TAG_EXP=expiration si)" "$NOW" false '{}'
  vec intent-no-expiration 0.6 "$BOTH" "$(TAG_EXP='' si)" "$NOW" false '{}'
  vec intent-expiration-not-a-number 0.6 "$BOTH" "$(TAG_EXP=expiration=tomorrow si)" "$NOW" false '{}'

  # Amount spellings (bound like intent-note-tip).
  vec intent-amount-1 0.6 "$BOTH" "$(TAG_AMOUNT=amount=1 si)" "$NOW" true "$(in_fields '.amount = 1')"
  vec intent-amount-max-int64 0.6 "$BOTH" "$(TAG_AMOUNT=amount=9223372036854775807 si)" "$NOW" true \
    "$(in_fields '.amount = 9223372036854775807')"
  vec intent-amount-plus-sign 0.6 "$BOTH" "$(TAG_AMOUNT=amount=+5 si)" "$NOW" true "$(in_fields '.amount = 5')"
  vec intent-amount-leading-zero 0.6 "$BOTH" "$(TAG_AMOUNT=amount=05 si)" "$NOW" true "$(in_fields '.amount = 5')"
  vec intent-amount-zero 0.6 "$BOTH" "$(TAG_AMOUNT=amount=0 si)" "$NOW" false '{}'
  vec intent-amount-negative 0.6 "$BOTH" "$(TAG_AMOUNT=amount=-1 si)" "$NOW" false '{}'
  vec intent-amount-decimal 0.6 "$BOTH" "$(TAG_AMOUNT=amount=5.0 si)" "$NOW" false '{}'
  vec intent-amount-above-int64 0.6 "$BOTH" "$(TAG_AMOUNT=amount=9223372036854775808 si)" "$NOW" false '{}'
  vec intent-amount-empty 0.6 "$BOTH" "$(TAG_AMOUNT=amount= si)" "$NOW" false '{}'
  vec intent-amount-without-value 0.6 "$BOTH" "$(TAG_AMOUNT=amount si)" "$NOW" false '{}'

  # Repeated tags: the first one counts, a later one is never a fallback.
  vec intent-two-amount-tags 0.6 "$BOTH" "$(si -t amount=1000)" "$NOW" true "$(in_fields)"
  vec intent-two-amount-tags-first-invalid 0.6 "$BOTH" "$(TAG_AMOUNT=amount=0 si -t "amount=$AMOUNT")" "$NOW" false '{}'
  vec intent-two-pid-tags 0.6 "$BOTH" "$(si -t "pid=$UNBOUND_PID")" "$NOW" true "$(in_fields)"
  vec intent-anon-with-value 0.6 "$BOTH" \
    "$(TAG_PID="pid=$PID_STRANGER" base_tags | { mapfile -t t; it "$STRANGER_SEC" "${t[@]}" -t anon=x; })" "$NOW" true \
    "$(in_fields ".sender = \"$STRANGER_PK\" | .pid = \"$PID_STRANGER\" | .anon = true")"
  vec intent-two-pid-nonce-tags 0.6 "$BOTH" "$(si -t "pid_nonce=$NONCE_2")" "$NOW" true "$(in_fields)"
  vec intent-two-pid-nonce-tags-first-invalid 0.6 "$BOTH" \
    "$(TAG_NONCE="pid_nonce=${NONCE:2}" si -t "pid_nonce=$NONCE")" "$NOW" false '{}'
  vec intent-two-e-tags 0.6 "$BOTH" "$(si -t "e=$NOTE_2")" "$NOW" true "$(in_fields)"
  vec intent-two-e-tags-first-invalid 0.6 "$BOTH" "$(TAG_E="e=${NOTE:1}" si -t "e=$NOTE")" "$NOW" false '{}'
  vec intent-two-p-tags 0.6 "$BOTH" "$(si -t "p=$STRANGER_PK")" "$NOW" true "$(in_fields)"
  vec intent-two-p-tags-first-invalid 0.6 "$BOTH" "$(TAG_P="p=${RECIPIENT_PK^^}" si -t "p=$RECIPIENT_PK")" "$NOW" false '{}'
  vec intent-two-type-tags 0.6 "$BOTH" "$(TAG_TYPE=type=like si -t type=boost)" "$NOW" true "$(in_fields '.type = "like"')"
  vec intent-two-type-tags-first-unknown 0.6 "$BOTH" "$(TAG_TYPE=type=zap si -t type=tip)" "$NOW" false '{}'
  vec intent-two-expiration-tags 0.6 "$BOTH" "$(si -t "expiration=$((BASE + 3600))")" "$NOW" true "$(in_fields)"
  vec intent-two-expiration-tags-first-invalid 0.6 "$BOTH" \
    "$(TAG_EXP=expiration=tomorrow si -t "expiration=$EXP")" "$NOW" false '{}'

  # Watcher rules (the text gives them to the watcher): a client reading the same event keeps it. A client relies on
  # the receipt: it need not check the pid binding (`bound` on a client only says a well-formed pid_nonce is there).
  vec intent-pid-not-bound 0.6 "$WATCHER_ONLY" "$(TAG_PID="pid=$PID_RECIPIENT" si)" "$NOW" false '{}'
  vec intent-pid-not-bound-client 0.6 "$CLIENT" "$(TAG_PID="pid=$PID_RECIPIENT" si)" "$NOW" true \
    "$(in_fields ".pid = \"$PID_RECIPIENT\"")"
  vec intent-two-pid-tags-first-not-bound 0.6 "$WATCHER_ONLY" \
    "$(TAG_PID="pid=$PID_RECIPIENT" si -t "pid=$PID_SENDER")" "$NOW" false '{}'
  vec intent-two-pid-tags-first-not-bound-client 0.6 "$CLIENT" \
    "$(TAG_PID="pid=$PID_RECIPIENT" si -t "pid=$PID_SENDER")" "$NOW" true "$(in_fields ".pid = \"$PID_RECIPIENT\"")"
  vec intent-expired-at-now 0.6 "$WATCHER_ONLY" "$(si)" "$(jq -cn --argjson now "$EXP" '{now: $now}')" false '{}'
  vec intent-expired-at-now-client 0.6 "$CLIENT" "$(si)" "$(jq -cn --argjson now "$EXP" '{now: $now}')" true "$(in_fields)"
  vec intent-expiration-1-second-after-now 0.6 "$BOTH" "$(si)" "$(jq -cn --argjson now $((EXP - 1)) '{now: $now}')" true \
    "$(in_fields)"
  vec intent-expiration-48-hours-1-second 0.6 "$WATCHER_ONLY" "$(TAG_EXP="expiration=$((BASE + 172801))" si)" "$NOW" false '{}'
  vec intent-expiration-48-hours-1-second-client 0.6 "$CLIENT" "$(TAG_EXP="expiration=$((BASE + 172801))" si)" "$NOW" true \
    "$(in_fields ".expiration = $((BASE + 172801))")"
  vec intent-created-at-301-seconds-ahead 0.6 "$WATCHER_ONLY" "$(si)" "$(jq -cn --argjson now $((BASE - 301)) '{now: $now}')" false '{}'
  vec intent-created-at-301-seconds-ahead-client 0.6 "$CLIENT" "$(si)" "$(jq -cn --argjson now $((BASE - 301)) '{now: $now}')" true \
    "$(in_fields)"
} | write intent.json

# ---------------------------------------------------------------- kind 9739 tip receipt (author: watcher)

# intent_event NAME: the event of an intent vector of intent.json (written above).
intent_event() {
  jq -c --arg n "$1" '.[] | select(.name == $n) | .event' intent.json
}
INTENT=$(intent_event intent-note-tip)
INTENT_ID=$(jq -r .id <<< "$INTENT")
INTENT_ID_2=$(intent_event intent-profile-tip | jq -r .id)
RECEIPT_AT=$((BASE + 120))

# The recipient's payment info as the client reads it (the first is payment-info-url-form).
PI_URL=$(pi -t "address=$MAINNET" -t "$URL_WATCHER" -t network=mainnet)
PI_PUBKEY_FORM=$(pi -t "address=$MAINNET" -t "watcher=$WATCHER_PK;wss://relay1.example" -t network=mainnet)
PI_NEW_WATCHER=$(pi -t "address=$MAINNET" -t "watcher=https://watcher.example;$STRANGER_PK" -t network=mainnet)
PI_NO_ADDRESS=$(pi -t "$URL_WATCHER" -t network=mainnet)
PI_STAGENET=$(pi -t "address=$STAGENET" -t "$URL_WATCHER" -t network=stagenet)

# The well-formed tags of the receipt of intent-note-tip, in the order the watcher writes them; leave one out with an
# empty override: RT_E= RT_AMOUNT= … (each holds a full nak -t argument).
receipt_tags() {
  local e=${RT_E-"e=$NOTE"} p=${RT_P-"p=$RECIPIENT_PK"} s=${RT_SENDER-"P=$SENDER_PK"} a=${RT_AMOUNT-"amount=$AMOUNT"}
  local i=${RT_INTENT-"intent=$INTENT_ID"} t=${RT_TYPE-"type=tip"}
  local tag
  for tag in "$e" "$p" "$s" "$a" "$i" "$t"; do
    [[ -n $tag ]] && printf '%s\n' -t "$tag"
  done
}

# rc SECRET CREATED_AT [nak tag flags…]: a receipt with the base tags (after overrides) plus the extra flags.
rc() {
  local sec=$1 ts=$2
  shift 2
  local -a tags
  mapfile -t tags < <(receipt_tags)
  ev "$sec" "$ts" 9739 "${tags[@]}" "$@"
}

# wr [nak tag flags…]: a receipt by the watcher at RECEIPT_AT.
wr() { rc "$WATCHER_SEC" "$RECEIPT_AT" "$@"; }

# rctx PAYMENT_INFO [EXTRA]: what a client needs, the recipient (the tipped note's author) and its payment info.
rctx() {
  local x=${2-}
  [[ -n $x ]] || x='{}'
  jq -cn --arg r "$RECIPIENT_PK" --argjson pi "$1" --argjson x "$x" '{recipient: $r, payment_info: $pi} + $x'
}

# wctx INTENT_NAME RECEIVED [EXTRA]: rctx with the URL form payment info, plus the intent the watcher saw paid and the
# amount it received.
wctx() {
  local x=${3-}
  [[ -n $x ]] || x='{}'
  rctx "$PI_URL" "$(jq -cn --argjson i "$(intent_event "$1")" --argjson n "$2" --argjson x "$x" '{intent: $i, received: $n} + $x')"
}

# rf [jq filter]: the fields of the receipt of intent-note-tip, changed by the jq filter given.
rf() {
  jq -cn --arg w "$WATCHER_PK" --arg r "$RECIPIENT_PK" --arg s "$SENDER_PK" --arg e "$NOTE" --argjson a "$AMOUNT" \
    --arg i "$INTENT_ID" \
    "{watcher_pubkey: \$w, recipient: \$r, sender: \$s, note: \$e, amount: \$a, intent: \$i, type: \"tip\"} | ${1:-.}"
}

# The base receipt (of intent-note-tip), its id and the client context of the URL form payment info.
RECEIPT=$(wr)
RECEIPT_ID=$(jq -r .id <<< "$RECEIPT")
CTX=$(rctx "$PI_URL")

# del SECRET: a kind 5 on the base receipt an hour after it, as the watcher writes it (BuildDeletion).
del() {
  "$NAK" event --sec "$1" --ts $((RECEIPT_AT + 3600)) -k 5 -c 'payment not confirmed within 60 minutes' \
    -t "e=$RECEIPT_ID" -t k=9739 < /dev/null
}

{
  # Receipts the watcher builds from the intents of intent.json (both sides: the watcher makes exactly this event, a
  # client counts it).
  vec receipt-note-tip 0.6 "$BOTH" "$RECEIPT" "$(wctx intent-note-tip "$AMOUNT")" true "$(rf)"
  vec receipt-profile-tip 0.6 "$BOTH" "$(RT_E='' RT_INTENT="intent=$INTENT_ID_2" wr)" \
    "$(wctx intent-profile-tip "$AMOUNT")" true "$(rf ".note = null | .intent = \"$INTENT_ID_2\"")"
  ANON_ID=$(intent_event intent-anonymous | jq -r .id)
  vec receipt-anonymous 0.6 "$BOTH" "$(RT_SENDER='' RT_INTENT="intent=$ANON_ID" wr)" \
    "$(wctx intent-anonymous "$AMOUNT")" true "$(rf ".sender = null | .intent = \"$ANON_ID\"")"
  NO_AMOUNT_ID=$(intent_event intent-without-amount | jq -r .id)
  vec receipt-without-amount 0.6 "$BOTH" "$(RT_AMOUNT='' RT_INTENT="intent=$NO_AMOUNT_ID" wr)" \
    "$(wctx intent-without-amount "$AMOUNT")" true "$(rf ".amount = null | .intent = \"$NO_AMOUNT_ID\"")"
  vec receipt-amount-as-received 0.6 "$BOTH" "$(RT_AMOUNT=amount=6000000000 wr)" \
    "$(wctx intent-note-tip 6000000000)" true "$(rf '.amount = 6000000000')"
  for t in like boost; do
    ID=$(intent_event "intent-type-$t" | jq -r .id)
    vec "receipt-type-$t" 0.6 "$BOTH" "$(RT_TYPE="type=$t" RT_INTENT="intent=$ID" wr)" \
      "$(wctx "intent-type-$t" "$AMOUNT")" true "$(rf ".type = \"$t\" | .intent = \"$ID\"")"
  done
  ID=$(intent_event intent-no-type | jq -r .id)
  vec receipt-intent-without-type 0.6 "$BOTH" "$(RT_INTENT="intent=$ID" wr)" \
    "$(wctx intent-no-type "$AMOUNT")" true "$(rf ".intent = \"$ID\"")"
  ID=$(intent_event intent-unknown-tag | jq -r .id)
  vec receipt-intent-with-unknown-tag 0.6 "$BOTH" "$(RT_INTENT="intent=$ID" wr)" \
    "$(wctx intent-unknown-tag "$AMOUNT")" true "$(rf ".intent = \"$ID\"")"
  ID=$(intent_event intent-with-comment | jq -r .id)
  vec receipt-intent-with-comment 0.6 "$BOTH" "$(RT_INTENT="intent=$ID" wr)" \
    "$(wctx intent-with-comment "$AMOUNT")" true "$(rf ".intent = \"$ID\"")"
  # A second payment to the same pid: one more receipt with the same intent reference; both count.
  vec receipt-second-payment-same-intent 0.6 "$BOTH" "$(RT_AMOUNT=amount=1000000000 rc "$WATCHER_SEC" $((RECEIPT_AT + 60)))" \
    "$(wctx intent-note-tip 1000000000 "$(jq -cn --argjson r "$RECEIPT" '{earlier_receipts: [$r]}')")" true \
    "$(rf '.amount = 1000000000 | .count = 2 | .total = 6000000000')"

  # Accepted by a client only (the watcher never writes these).
  vec receipt-no-type 0.3 "$CLIENT" "$(RT_TYPE='' wr)" "$CTX" true "$(rf)"
  vec receipt-unknown-tag 0.1 "$CLIENT" "$(wr -t "x-future=1;2;3")" "$CTX" true "$(rf)"
  vec receipt-payment-info-pubkey-form 0.4 "$CLIENT" "$RECEIPT" "$(rctx "$PI_PUBKEY_FORM")" true "$(rf)"
  vec receipt-total-saturates 0.5.1 "$CLIENT" "$RECEIPT" \
    "$(rctx "$PI_URL" "$(jq -cn --argjson r "$(RT_AMOUNT=amount=9223372036854775807 rc "$WATCHER_SEC" $((RECEIPT_AT - 60)))" '{earlier_receipts: [$r]}')")" \
    true "$(rf '.count = 2 | .total = 9223372036854775807')"

  # Validation by clients: each differs from receipt-note-tip in one point only.
  vec receipt-signed-by-somebody-else 0.1 "$CLIENT" "$(rc "$STRANGER_SEC" "$RECEIPT_AT")" "$CTX" false '{}'
  vec receipt-p-of-somebody-else 0.1 "$CLIENT" "$(RT_P="p=$STRANGER_PK" wr)" "$CTX" false '{}'
  vec receipt-watcher-changed 0.1 "$CLIENT" "$RECEIPT" "$(rctx "$PI_NEW_WATCHER")" false '{}'
  vec receipt-payment-info-without-address 0.1 "$CLIENT" "$RECEIPT" "$(rctx "$PI_NO_ADDRESS")" false '{}'
  vec receipt-no-payment-info 0.1 "$CLIENT" "$RECEIPT" "$(rctx null)" false '{}'
  vec receipt-retracted-by-watcher 0.1 "$CLIENT" "$RECEIPT" \
    "$(rctx "$PI_URL" "$(jq -cn --argjson d "$(del "$WATCHER_SEC")" '{deletions: [$d]}')")" false '{}'
  vec receipt-retracted-by-somebody-else 0.5.1 "$CLIENT" "$RECEIPT" \
    "$(rctx "$PI_URL" "$(jq -cn --argjson d "$(del "$STRANGER_SEC")" '{deletions: [$d]}')")" true "$(rf)"
  vec receipt-stagenet-read-by-stagenet 0.1 "$CLIENT" "$RECEIPT" "$(rctx "$PI_STAGENET" '{"client_network": "stagenet"}')" \
    true "$(rf)"
  vec receipt-stagenet-read-by-mainnet 0.5.1 "$CLIENT" "$RECEIPT" "$(rctx "$PI_STAGENET" '{"client_network": "mainnet"}')" \
    false '{}'

  # Malformed tags.
  vec receipt-e-63-hex-digits 0.2 "$CLIENT" "$(RT_E="e=${NOTE:1}" wr)" "$CTX" false '{}'
  vec receipt-e-upper-case 0.2 "$CLIENT" "$(RT_E="e=${NOTE^^}" wr)" "$CTX" false '{}'
  vec receipt-e-mixed-case 0.2 "$CLIENT" "$(RT_E="e=$(mixed "$NOTE")" wr)" "$CTX" false '{}'
  vec receipt-e-without-value 0.2 "$CLIENT" "$(RT_E=e wr)" "$CTX" false '{}'
  vec receipt-no-p 0.1 "$CLIENT" "$(RT_P='' wr)" "$CTX" false '{}'
  vec receipt-p-upper-case 0.1 "$CLIENT" "$(RT_P="p=${RECIPIENT_PK^^}" wr)" "$CTX" false '{}'
  vec receipt-p-mixed-case 0.1 "$CLIENT" "$(RT_P="p=$(mixed "$RECIPIENT_PK")" wr)" "$CTX" false '{}'
  vec receipt-p-without-value 0.1 "$CLIENT" "$(RT_P=p wr)" "$CTX" false '{}'
  vec receipt-sender-tag-63-hex-digits 0.1 "$CLIENT" "$(RT_SENDER="P=${SENDER_PK:1}" wr)" "$CTX" false '{}'
  vec receipt-sender-tag-upper-case 0.1 "$CLIENT" "$(RT_SENDER="P=${SENDER_PK^^}" wr)" "$CTX" false '{}'
  vec receipt-sender-tag-mixed-case 0.1 "$CLIENT" "$(RT_SENDER="P=$(mixed "$SENDER_PK")" wr)" "$CTX" false '{}'
  vec receipt-sender-tag-without-value 0.1 "$CLIENT" "$(RT_SENDER=P wr)" "$CTX" false '{}'
  vec receipt-no-intent 0.1 "$CLIENT" "$(RT_INTENT='' wr)" "$CTX" false '{}'
  vec receipt-intent-63-hex-digits 0.1 "$CLIENT" "$(RT_INTENT="intent=${INTENT_ID:1}" wr)" "$CTX" false '{}'
  vec receipt-intent-upper-case 0.1 "$CLIENT" "$(RT_INTENT="intent=${INTENT_ID^^}" wr)" "$CTX" false '{}'
  vec receipt-intent-mixed-case 0.1 "$CLIENT" "$(RT_INTENT="intent=$(mixed "$INTENT_ID")" wr)" "$CTX" false '{}'
  vec receipt-intent-without-value 0.1 "$CLIENT" "$(RT_INTENT=intent wr)" "$CTX" false '{}'
  vec receipt-type-unknown 0.1 "$CLIENT" "$(RT_TYPE=type=zap wr)" "$CTX" false '{}'
  vec receipt-type-upper-case 0.1 "$CLIENT" "$(RT_TYPE=type=TIP wr)" "$CTX" false '{}'
  vec receipt-type-without-value 0.1 "$CLIENT" "$(RT_TYPE=type wr)" "$CTX" false '{}'

  # Amount spellings.
  vec receipt-amount-max-int64 0.1 "$CLIENT" "$(RT_AMOUNT=amount=9223372036854775807 wr)" "$CTX" true \
    "$(rf '.amount = 9223372036854775807')"
  vec receipt-amount-plus-sign 0.1 "$CLIENT" "$(RT_AMOUNT=amount=+5 wr)" "$CTX" true "$(rf '.amount = 5')"
  vec receipt-amount-leading-zero 0.1 "$CLIENT" "$(RT_AMOUNT=amount=05 wr)" "$CTX" true "$(rf '.amount = 5')"
  vec receipt-amount-zero 0.1 "$CLIENT" "$(RT_AMOUNT=amount=0 wr)" "$CTX" false '{}'
  vec receipt-amount-negative 0.1 "$CLIENT" "$(RT_AMOUNT=amount=-1 wr)" "$CTX" false '{}'
  vec receipt-amount-decimal 0.1 "$CLIENT" "$(RT_AMOUNT=amount=5.0 wr)" "$CTX" false '{}'
  vec receipt-amount-above-int64 0.1 "$CLIENT" "$(RT_AMOUNT=amount=9223372036854775808 wr)" "$CTX" false '{}'
  vec receipt-amount-empty 0.1 "$CLIENT" "$(RT_AMOUNT=amount= wr)" "$CTX" false '{}'
  vec receipt-amount-without-value 0.1 "$CLIENT" "$(RT_AMOUNT=amount wr)" "$CTX" false '{}'

  # Repeated tags: the first one counts, a later one is never a fallback.
  vec receipt-two-e-tags 0.2 "$CLIENT" "$(wr -t "e=$NOTE_2")" "$CTX" true "$(rf)"
  vec receipt-two-e-tags-first-invalid 0.2 "$CLIENT" "$(RT_E="e=${NOTE:1}" wr -t "e=$NOTE")" "$CTX" false '{}'
  vec receipt-two-p-tags 0.1 "$CLIENT" "$(wr -t "p=$STRANGER_PK")" "$CTX" true "$(rf)"
  vec receipt-two-p-tags-first-somebody-else 0.1 "$CLIENT" "$(RT_P="p=$STRANGER_PK" wr -t "p=$RECIPIENT_PK")" "$CTX" false '{}'
  vec receipt-two-p-tags-first-invalid 0.1 "$CLIENT" "$(RT_P="p=${RECIPIENT_PK^^}" wr -t "p=$RECIPIENT_PK")" "$CTX" false '{}'
  vec receipt-two-sender-tags 0.1 "$CLIENT" "$(wr -t "P=$STRANGER_PK")" "$CTX" true "$(rf)"
  vec receipt-two-sender-tags-first-invalid 0.1 "$CLIENT" "$(RT_SENDER="P=${SENDER_PK^^}" wr -t "P=$SENDER_PK")" "$CTX" false '{}'
  vec receipt-two-amount-tags 0.1 "$CLIENT" "$(wr -t amount=1000)" "$CTX" true "$(rf)"
  vec receipt-two-amount-tags-first-invalid 0.1 "$CLIENT" "$(RT_AMOUNT=amount=0 wr -t "amount=$AMOUNT")" "$CTX" false '{}'
  vec receipt-two-intent-tags 0.1 "$CLIENT" "$(wr -t "intent=$INTENT_ID_2")" "$CTX" true "$(rf)"
  vec receipt-two-intent-tags-first-invalid 0.1 "$CLIENT" "$(RT_INTENT="intent=${INTENT_ID^^}" wr -t "intent=$INTENT_ID")" "$CTX" false '{}'
  vec receipt-two-type-tags 0.1 "$CLIENT" "$(RT_TYPE=type=like wr -t type=boost)" "$CTX" true "$(rf '.type = "like"')"
  vec receipt-two-type-tags-first-unknown 0.1 "$CLIENT" "$(RT_TYPE=type=zap wr -t type=tip)" "$CTX" false '{}'
} | write receipt.json
