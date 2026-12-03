package store

import (
	"reflect"
	"testing"
)

func refuse(t *testing.T, s *Store, pubkey, c string, at int64) {
	t.Helper()
	must(t, s.LogRejected(pubkey, h(c), 100, "image/jpeg", 0.9, at))
}

func strikes(t *testing.T, s *Store, pubkey string, since int64) int {
	t.Helper()
	n, err := s.Strikes(pubkey, since)
	must(t, err)
	return n
}

func TestStrikesCountRefusedHashesOnce(t *testing.T) {
	s := openTemp(t)
	refuse(t, s, h("1"), "a", 1000)
	refuse(t, s, h("1"), "a", 1000) // the app tried again
	refuse(t, s, h("1"), "b", 1000)
	refuse(t, s, h("2"), "c", 1000) // somebody else
	if n := strikes(t, s, h("1"), 0); n != 2 {
		t.Fatalf("strikes = %d, want 2", n)
	}
	if n := strikes(t, s, h("1"), 1001); n != 0 {
		t.Fatalf("strikes after the window = %d, want 0", n)
	}
}

func TestStrikesCountWeg(t *testing.T) {
	s := openTemp(t)
	_, err := s.AddStoredReview(blob("a", 100, 1000), h("1"), 0.7, 0, 5)
	must(t, err)
	_, err = s.AddStoredReview(blob("b", 100, 1000), h("1"), 0.7, 0, 5)
	must(t, err)
	if _, err := s.RemoveForReview(h("a"), 2000); err != nil {
		t.Fatal(err)
	}
	if _, err := s.DeleteBlob(h("b")); err != nil { // closed as "removed": no strike
		t.Fatal(err)
	}
	if n := strikes(t, s, h("1"), 0); n != 1 {
		t.Fatalf("strikes = %d, want 1", n)
	}
	if n := strikes(t, s, h("1"), 2001); n != 0 {
		t.Fatalf("strikes after the window = %d, want 0", n)
	}
}

func TestStrikeOutBansAndOpensCases(t *testing.T) {
	s := openTemp(t)
	must(t, s.AddStored(blob("a", 100, 1000), h("1"), 0.2))
	_, err := s.AddStoredReview(blob("b", 100, 1000), h("1"), 0.7, 0, 5)
	must(t, err)
	// the account's own picture that somebody else took over as well: still its picture
	must(t, s.AddStored(blob("c", 100, 1000), h("1"), 0.3))
	_, err = s.AddDuplicate(blob("c", 100, 1000), h("2"), 1001)
	must(t, err)
	must(t, s.AddStored(blob("d", 100, 1000), h("2"), 0.1)) // not the account's
	refuse(t, s, h("1"), "e", 1500)
	refuse(t, s, h("1"), "f", 1500)

	banned, err := s.StrikeOut(h("1"), 2, 0, 5000)
	must(t, err)
	if !banned {
		t.Fatal("not banned")
	}
	if b, _ := s.PubkeyBanned(h("1")); !b {
		t.Fatal("pubkey not in the ban list")
	}
	open, err := s.OpenReviews(10)
	must(t, err)
	got := map[string]ReviewCase{}
	for _, c := range open {
		if _, twice := got[c.SHA256]; twice {
			t.Fatalf("two open cases for %s", c.SHA256[:4])
		}
		got[c.SHA256] = c
	}
	if len(got) != 3 {
		t.Fatalf("open cases: %+v", open)
	}
	a := got[h("a")]
	if a.Delivery != DeliverySummary || a.Notified != 5000 || a.Score != 0.2 || a.Pubkey != h("1") || a.Type != "image/jpeg" {
		t.Fatalf("case a: %+v", a)
	}
	if c := got[h("c")]; c.Delivery != DeliverySummary || c.Notified != 5000 || c.Pubkey != h("1") || c.Score != 0.3 {
		t.Fatalf("case c: %+v", c)
	}
	if b := got[h("b")]; b.Delivery != DeliverySingle || b.Notified != 0 {
		t.Fatalf("case b changed: %+v", b)
	}
	notices, err := s.BanNotices()
	must(t, err)
	if want := []BanNotice{{Pubkey: h("1"), Strikes: 2, Pictures: 2, At: 5000}}; !reflect.DeepEqual(notices, want) {
		t.Fatalf("notices = %+v, want %+v", notices, want)
	}
}

// An account can make itself a co-owner of anybody's picture by uploading the
// same bytes. Such a picture is not the banned account's: it must not come to
// the operator under that account's name, where a «weg» would delete it for
// the one who really posted it.
func TestStrikeOutLeavesTakenOverPicturesAlone(t *testing.T) {
	s := openTemp(t)
	must(t, s.AddStored(blob("a", 100, 1000), h("2"), 0.1))
	_, err := s.AddStoredReview(blob("b", 100, 1000), h("2"), 0.7, 0, 0)
	must(t, err)
	if _, err := s.CloseReview(h("b"), ClosedRemoved, 1100); err != nil {
		t.Fatal(err)
	}
	for _, c := range []string{"a", "b"} {
		_, err := s.AddDuplicate(blob(c, 100, 1000), h("1"), 1200)
		must(t, err)
	}
	refuse(t, s, h("1"), "e", 1500)
	refuse(t, s, h("1"), "f", 1500)
	if banned, err := s.StrikeOut(h("1"), 2, 0, 5000); err != nil || !banned {
		t.Fatalf("%v %v", banned, err)
	}
	if open, _ := s.OpenReviews(10); len(open) != 0 {
		t.Fatalf("somebody else's pictures became cases of the banned account: %+v", open)
	}
	if notices, _ := s.BanNotices(); len(notices) != 1 || notices[0].Pictures != 0 {
		t.Fatalf("notices: %+v", notices)
	}
}

func TestStrikeOutOnce(t *testing.T) {
	s := openTemp(t)
	refuse(t, s, h("1"), "a", 1000)
	refuse(t, s, h("1"), "b", 1000)
	if banned, err := s.StrikeOut(h("1"), 2, 0, 2000); err != nil || !banned {
		t.Fatalf("first: %v %v", banned, err)
	}
	refuse(t, s, h("1"), "c", 2001)
	if banned, err := s.StrikeOut(h("1"), 2, 0, 2002); err != nil || banned {
		t.Fatalf("second: %v %v", banned, err)
	}
	if notices, _ := s.BanNotices(); len(notices) != 1 || notices[0].At != 2000 {
		t.Fatalf("notices: %+v", notices)
	}
}

func TestStrikeOutBelowNeedOrOff(t *testing.T) {
	s := openTemp(t)
	refuse(t, s, h("1"), "a", 1000)
	if banned, err := s.StrikeOut(h("1"), 2, 0, 2000); err != nil || banned {
		t.Fatalf("one strike: %v %v", banned, err)
	}
	refuse(t, s, h("1"), "b", 1000)
	if banned, err := s.StrikeOut(h("1"), 0, 0, 2000); err != nil || banned {
		t.Fatalf("switched off: %v %v", banned, err)
	}
	if banned, err := s.StrikeOut(h("1"), 2, 1001, 2000); err != nil || banned {
		t.Fatalf("outside the window: %v %v", banned, err)
	}
	if b, _ := s.PubkeyBanned(h("1")); b {
		t.Fatal("banned")
	}
	if notices, _ := s.BanNotices(); len(notices) != 0 {
		t.Fatalf("notices: %+v", notices)
	}
}

func TestStrikeOutKeepsAnAdminBan(t *testing.T) {
	s := openTemp(t)
	must(t, s.BanPubkey(h("1"), "by hand", 1))
	refuse(t, s, h("1"), "a", 1000)
	refuse(t, s, h("1"), "b", 1000)
	if banned, err := s.StrikeOut(h("1"), 2, 0, 2000); err != nil || banned {
		t.Fatalf("%v %v", banned, err)
	}
	var note string
	must(t, s.db.QueryRow(`SELECT note FROM banned_pubkeys WHERE pubkey = ?`, h("1")).Scan(&note))
	if note != "by hand" {
		t.Fatalf("note = %q", note)
	}
	if notices, _ := s.BanNotices(); len(notices) != 0 {
		t.Fatalf("notices: %+v", notices)
	}
}

func TestStrikeOutNotesTheStrikes(t *testing.T) {
	s := openTemp(t)
	refuse(t, s, h("1"), "a", 1000)
	refuse(t, s, h("1"), "b", 1000)
	refuse(t, s, h("1"), "c", 1000)
	if banned, err := s.StrikeOut(h("1"), 2, 0, 2000); err != nil || !banned {
		t.Fatalf("%v %v", banned, err)
	}
	var note string
	must(t, s.db.QueryRow(`SELECT note FROM banned_pubkeys WHERE pubkey = ?`, h("1")).Scan(&note))
	if note != "auto: 3 strikes" {
		t.Fatalf("note = %q", note)
	}
}

func TestUnbanForgetsStrikes(t *testing.T) {
	s := openTemp(t)
	refuse(t, s, h("1"), "a", 1000)
	refuse(t, s, h("1"), "b", 1000)
	if banned, err := s.StrikeOut(h("1"), 2, 0, 1500); err != nil || !banned {
		t.Fatalf("%v %v", banned, err)
	}
	was, err := s.UnbanPubkey(h("1"), 2000)
	must(t, err)
	if !was {
		t.Fatal("unban reported nothing")
	}
	if notices, _ := s.BanNotices(); len(notices) != 0 {
		t.Fatalf("the notice of a lifted ban still waits: %+v", notices)
	}
	if n := strikes(t, s, h("1"), 0); n != 0 {
		t.Fatalf("old strikes still count: %d", n)
	}
	refuse(t, s, h("1"), "c", 3000)
	if n := strikes(t, s, h("1"), 0); n != 1 {
		t.Fatalf("strikes = %d, want 1", n)
	}
	if banned, err := s.StrikeOut(h("1"), 2, 0, 3000); err != nil || banned {
		t.Fatalf("banned again by the old strikes: %v %v", banned, err)
	}
	// an unban of somebody who was not banned forgets nothing
	refuse(t, s, h("2"), "d", 1000)
	if was, _ := s.UnbanPubkey(h("2"), 2000); was {
		t.Fatal("unban of an unbanned pubkey reported a ban")
	}
	if n := strikes(t, s, h("2"), 0); n != 1 {
		t.Fatalf("strikes of the other = %d, want 1", n)
	}
}

func TestProbation(t *testing.T) {
	on := func(s *Store, minStored int, firstBefore int64) bool {
		t.Helper()
		p, err := s.Probation(h("1"), minStored, firstBefore, 0)
		must(t, err)
		return p
	}
	s := openTemp(t)
	if !on(s, 5, 1<<40) {
		t.Fatal("an account without uploads is off probation")
	}
	for i, c := range []string{"a", "b", "c", "d"} {
		must(t, s.AddStored(blob(c, 100, 100+int64(i)), h("1"), 0.1))
	}
	// in review and a duplicate: neither is a stored upload of its own
	_, err := s.AddStoredReview(blob("e", 100, 110), h("1"), 0.7, 0, 5)
	must(t, err)
	must(t, s.AddStored(blob("f", 100, 50), h("2"), 0.1))
	_, err = s.AddDuplicate(blob("f", 100, 50), h("1"), 120)
	must(t, err)
	if !on(s, 5, 1<<40) {
		t.Fatal("4 stored uploads are enough")
	}
	must(t, s.AddStored(blob("9", 100, 130), h("1"), 0.1))
	if on(s, 5, 100) {
		t.Fatal("5 stored, first upload exactly old enough: still on probation")
	}
	if !on(s, 5, 99) {
		t.Fatal("first upload too young: off probation")
	}
	refuse(t, s, h("1"), "8", 140)
	if !on(s, 5, 100) {
		t.Fatal("a strike does not keep the account on probation")
	}
	if p, err := s.Probation(h("1"), 5, 100, 141); err != nil || p {
		t.Fatalf("a strike before the window counts: %v %v", p, err)
	}
}

func TestProbationCountsARefusalAsTheFirstUpload(t *testing.T) {
	s := openTemp(t)
	refuse(t, s, h("1"), "a", 10)
	for i, c := range []string{"b", "c", "d", "e", "f"} {
		must(t, s.AddStored(blob(c, 100, 500+int64(i)), h("1"), 0.1))
	}
	if p, err := s.Probation(h("1"), 5, 10, 11); err != nil || p {
		t.Fatalf("first upload of any outcome at 10: %v %v", p, err)
	}
}

func TestBanNoticeSent(t *testing.T) {
	s := openTemp(t)
	refuse(t, s, h("1"), "a", 1000)
	refuse(t, s, h("1"), "b", 1000)
	if _, err := s.StrikeOut(h("1"), 2, 0, 2000); err != nil {
		t.Fatal(err)
	}
	must(t, s.BanNoticeSent(h("1")))
	if notices, _ := s.BanNotices(); len(notices) != 0 {
		t.Fatalf("notices: %+v", notices)
	}
	if b, _ := s.PubkeyBanned(h("1")); !b {
		t.Fatal("the ban went with the notice")
	}
}
