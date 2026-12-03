#!/usr/bin/awk -f
# strfry write policy (relay.writePolicy.plugin): refuses events signed by a
# banned account. The list lives on the relay host only
# (policy/banned-pubkeys.txt, one hex pubkey per line, text after it is a note)
# and is read for every event, so a new line works without a restart.
# Fails open: a missing list or an unreadable request accepts the event.
# Quotes inside JSON strings are escaped, so "id":" and "pubkey":" can only
# match the event's own fields. The image has busybox awk, no jq.
BEGIN { LIST = "/app/policy/banned-pubkeys.txt" }
{
    id = ""; pk = ""
    if (match($0, /"id":"[0-9a-f]+"/)) id = substr($0, RSTART + 6, RLENGTH - 7)
    if (match($0, /"pubkey":"[0-9a-f]+"/)) pk = substr($0, RSTART + 10, RLENGTH - 11)
    banned = 0
    while ((getline line < LIST) > 0) {
        split(line, f, /[ \t#]/)
        if (pk != "" && f[1] == pk) banned = 1
    }
    close(LIST)
    if (banned) printf "{\"id\":\"%s\",\"action\":\"reject\",\"msg\":\"blocked: account banned\"}\n", id
    else printf "{\"id\":\"%s\",\"action\":\"accept\"}\n", id
    fflush()
}
