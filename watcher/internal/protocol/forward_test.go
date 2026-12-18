package protocol

import (
	"encoding/hex"
	"strconv"
	"strings"
	"testing"

	"github.com/nbd-wtf/go-nostr"
)

// Protocol 1.0 freeze: receivers ignore tags they do not know, and a receipt never repeats them.
func TestForwardUnknownTagsIgnoredAndNotCopied(t *testing.T) {
	sk := nostr.GeneratePrivateKey()
	pub, _ := nostr.GetPublicKey(sk)
	nonceHex := "000102030405060708090a0b0c0d0e0f"
	nonce, _ := hex.DecodeString(nonceHex)
	pid, err := BoundPID(pub, nonce)
	if err != nil {
		t.Fatal(err)
	}
	build := func(extra ...nostr.Tag) *nostr.Event {
		ev := &nostr.Event{
			Kind:      KindTipIntent,
			CreatedAt: nostr.Timestamp(now),
			Tags: append(nostr.Tags{
				{"e", strings.Repeat("b", 64)},
				{"p", strings.Repeat("c", 64)},
				{"amount", "5000000000"},
				{"pid", pid},
				{"pid_nonce", nonceHex},
				{"type", "tip"},
				{"expiration", strconv.FormatInt(now+86400, 10)},
			}, extra...),
		}
		if err := ev.Sign(sk); err != nil {
			t.Fatal(err)
		}
		return ev
	}
	plainEv := build()
	extraEv := build(nostr.Tag{"onion", "abc.onion"}, nostr.Tag{"x-future", "1", "2", "3"})

	plain, err := ParseIntent(plainEv, now+10)
	if err != nil || !plain.Bound {
		t.Fatalf("plain: %+v %v", plain, err)
	}
	extra, err := ParseIntent(extraEv, now+10)
	if err != nil {
		t.Fatal(err)
	}
	// the two events differ in tags (so in ID); everything else must be identical
	if extra.ID == plain.ID {
		t.Fatal("expected different event ids")
	}
	extra.ID = plain.ID
	if extra != plain {
		t.Fatalf("intent differs:\n%+v\n%+v", extra, plain)
	}

	receipt := BuildReceipt(extra, 4900000000, now+100)
	for _, tag := range receipt.Tags {
		if tag[0] == "onion" || tag[0] == "x-future" {
			t.Fatalf("receipt carries unknown tag %v", tag)
		}
	}
}
