package review

import (
	"context"
	"database/sql"
	"errors"
	"fmt"
	"io"
	"log/slog"
	"path/filepath"
	"strings"
	"testing"
	"time"

	_ "modernc.org/sqlite"

	"github.com/nbd-wtf/go-nostr/nip19"
	"monostr.com/media/internal/limits"
	"monostr.com/media/internal/storage/storagetest"
	"monostr.com/media/internal/store"
)

const operator = "0000000000000000000000000000000000000000000000000000000000000001"

func h(c string) string { return strings.Repeat(c, 64) }

type fakeMessenger struct {
	texts []string
	fail  bool
}

func (f *fakeMessenger) Send(_ context.Context, text string) error {
	if f.fail {
		return errors.New("relay down")
	}
	f.texts = append(f.texts, text)
	return nil
}

type env struct {
	t      *testing.T
	s      *store.Store
	path   string
	bucket *storagetest.Memory
	m      *fakeMessenger
	r      *Reviewer
	now    time.Time
	wraps  int
}

func newEnv(t *testing.T) *env {
	t.Helper()
	path := filepath.Join(t.TempDir(), "media.db")
	s, err := store.Open(path)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { s.Close() })
	e := &env{t: t, s: s, path: path, bucket: storagetest.NewMemory(), m: &fakeMessenger{},
		now: time.Date(2026, 10, 22, 12, 0, 0, 0, time.UTC)}
	e.r = New(Config{PublicURL: "https://media.example", Operator: operator}, Deps{
		Store: s, Bucket: e.bucket, Messenger: e.m,
		Logger: slog.New(slog.NewTextHandler(io.Discard, nil)),
		Now:    func() time.Time { return e.now },
	})
	return e
}

// add stores a picture with a case; singles is the daily cap, so 0 makes a
// summary case and a large number a single one.
func (e *env) add(c string, at int64, singles int) {
	e.t.Helper()
	b := store.Blob{SHA256: h(c), Size: 10, Type: "image/jpeg", Width: 4, Height: 4, CreatedAt: at}
	if _, err := e.s.AddStoredReview(b, h("9"), 0.7, 0, singles); err != nil {
		e.t.Fatal(err)
	}
	if err := e.bucket.Put(context.Background(), b.SHA256, []byte("x"), b.Type); err != nil {
		e.t.Fatal(err)
	}
}

func (e *env) say(sender string, kind int, text string) {
	e.wraps++
	e.r.Handle(context.Background(), Inbound{WrapID: h(string(rune('a' + e.wraps))), WrapAt: e.now.Unix(), SentAt: e.now.Unix(), Sender: sender, Kind: kind, Content: text})
}

func (e *env) sayOp(text string) { e.say(operator, 14, text) }

func (e *env) last() string {
	e.t.Helper()
	if len(e.m.texts) == 0 {
		e.t.Fatal("nothing sent")
	}
	return e.m.texts[len(e.m.texts)-1]
}

func (e *env) openCase(c string) store.ReviewCase {
	e.t.Helper()
	open, _ := e.s.OpenReviews(100)
	for _, x := range open {
		if x.SHA256 == h(c) {
			return x
		}
	}
	e.t.Fatalf("no open case %s", c)
	return store.ReviewCase{}
}

func TestFlushSendsDueOnce(t *testing.T) {
	e := newEnv(t)
	e.add("a", 100, 10)
	e.add("b", 101, 10)
	e.r.Flush(context.Background())
	if len(e.m.texts) != 2 {
		t.Fatalf("sent %d", len(e.m.texts))
	}
	if e.openCase("a").Notified != e.now.Unix() {
		t.Fatal("notified not set")
	}
	e.r.Flush(context.Background())
	if len(e.m.texts) != 2 {
		t.Fatalf("second flush sent more: %d", len(e.m.texts))
	}
}

func TestFlushRetrySchedule(t *testing.T) {
	e := newEnv(t)
	e.add("a", 100, 10)
	e.m.fail = true
	start := e.now
	for _, d := range []time.Duration{time.Minute, 5 * time.Minute, 30 * time.Minute, time.Hour, time.Hour} {
		e.r.Flush(context.Background())
		if got := e.openCase("a").NextTry; got != e.now.Add(d).Unix() {
			t.Fatalf("next try %v after start, want %v", time.Unix(got, 0).Sub(start), d)
		}
		// not resent before it is due
		e.m.fail = false
		e.now = e.now.Add(d - time.Second)
		e.r.Flush(context.Background())
		if len(e.m.texts) != 0 {
			t.Fatal("sent before due")
		}
		e.m.fail = true
		e.now = e.now.Add(time.Second)
	}
}

func TestSummaryHourly(t *testing.T) {
	e := newEnv(t)
	// 10:30 UTC is 12:30 in Zurich (summer time)
	oldest := time.Date(2026, 10, 22, 10, 30, 0, 0, time.UTC).Unix()
	e.add("a", oldest, 0)
	e.add("b", oldest+60, 0)
	e.add("c", oldest+120, 0)
	e.r.Flush(context.Background())
	if len(e.m.texts) != 1 || e.m.texts[0] != "3 weitere Prüffälle seit 12:30, siehe admin review" {
		t.Fatalf("texts: %q", e.m.texts)
	}
	e.now = e.now.Add(10 * time.Minute)
	e.add("d", e.now.Unix(), 0)
	e.r.Flush(context.Background())
	if len(e.m.texts) != 1 {
		t.Fatalf("summary within the hour: %q", e.m.texts)
	}
	e.now = e.now.Add(50 * time.Minute)
	e.r.Flush(context.Background())
	if len(e.m.texts) != 2 || !strings.HasPrefix(e.m.texts[1], "1 weitere") {
		t.Fatalf("texts: %q", e.m.texts)
	}
	e.r.Flush(context.Background())
	if len(e.m.texts) != 2 {
		t.Fatal("empty summary sent")
	}
}

func TestWegNewestNotified(t *testing.T) {
	e := newEnv(t)
	e.add("a", 1, 10)
	e.add("b", 2, 10)
	e.add("c", 3, 10)
	if err := e.s.NoticeSent(h("a"), 100); err != nil {
		t.Fatal(err)
	}
	if err := e.s.NoticeSent(h("b"), 200); err != nil {
		t.Fatal(err)
	}
	e.sayOp("weg")
	if e.last() != "gelöscht #bbbb" {
		t.Fatalf("reply %q", e.last())
	}
	if ok, _ := e.s.HashBanned(h("b")); !ok {
		t.Fatal("b not banned")
	}
	e.openCase("a")
	e.openCase("c")
}

func TestWegNeverHitsSummaryCase(t *testing.T) {
	e := newEnv(t)
	e.add("a", 1, 0)
	e.r.Flush(context.Background()) // summary goes out, the case is notified
	e.sayOp("weg")
	if e.last() != "kein offener Prüffall" {
		t.Fatalf("reply %q", e.last())
	}
	e.sayOp("weg aaaa")
	if e.last() != "gelöscht #aaaa" {
		t.Fatalf("reply %q", e.last())
	}
}

func TestWegByCode(t *testing.T) {
	e := newEnv(t)
	e.add("a", 1, 10)
	e.add("b", 2, 10)
	e.sayOp(" WEG #AAAA ")
	if e.last() != "gelöscht #aaaa" {
		t.Fatalf("reply %q", e.last())
	}
	e.openCase("b")
}

func TestWegUnknownCode(t *testing.T) {
	e := newEnv(t)
	e.add("a", 1, 10)
	e.sayOp("weg ffff")
	if e.last() != "#ffff nicht gefunden" {
		t.Fatalf("reply %q", e.last())
	}
	e.openCase("a")
}

func TestWegAmbiguousShortCode(t *testing.T) {
	e := newEnv(t)
	// two open cases whose hashes both start with "a3"
	x, y := "a3"+strings.Repeat("1", 62), "a3"+strings.Repeat("2", 62)
	for i, sha := range []string{x, y} {
		b := store.Blob{SHA256: sha, Size: 1, Type: "image/png", Width: 1, Height: 1, CreatedAt: int64(10 + i)}
		if _, err := e.s.AddStoredReview(b, h("9"), 0.7, 0, 10); err != nil {
			t.Fatal(err)
		}
	}
	e.sayOp("weg #a3")
	if e.last() != "#a3 ist mehrdeutig" {
		t.Fatalf("reply %q", e.last())
	}
	if ok, _ := e.s.HashBanned(x); ok {
		t.Fatal("ambiguous answer banned something")
	}
}

func TestWegAfterAdminDelete(t *testing.T) {
	e := newEnv(t)
	e.add("a", 1, 10)
	if _, err := e.s.DeleteBlob(h("a")); err != nil {
		t.Fatal(err)
	}
	e.sayOp("weg aaaa")
	if e.last() != "#aaaa nicht gefunden" {
		t.Fatalf("reply %q", e.last())
	}
	if ok, _ := e.s.HashBanned(h("a")); ok {
		t.Fatal("banned although already removed")
	}
}

func TestWegBansAndDeletes(t *testing.T) {
	e := newEnv(t)
	e.add("a", 1, 10)
	e.sayOp("weg aaaa")
	if ok, _ := e.s.HashBanned(h("a")); !ok {
		t.Fatal("not banned")
	}
	if _, found, _ := e.s.Blob(h("a")); found {
		t.Fatal("blob row still there")
	}
	if e.bucket.Has(h("a")) {
		t.Fatal("bucket object still there")
	}
	all, _ := e.s.Reviews(10)
	if len(all) != 1 || all[0].Outcome != store.ClosedWeg {
		t.Fatalf("cases: %+v", all)
	}
}

// TestWegDBErrorRepliesFailure makes the ban insert fail with a trigger set
// through a second connection: «weg» must then say so, leave the case open and
// the picture served, and succeed when sent again once the fault is gone.
func TestWegDBErrorRepliesFailure(t *testing.T) {
	e := newEnv(t)
	e.add("a", 1, 10)
	db, err := sql.Open("sqlite", "file:"+e.path+"?_pragma=busy_timeout(5000)")
	if err != nil {
		t.Fatal(err)
	}
	defer db.Close()
	if _, err := db.Exec(`CREATE TRIGGER no_ban BEFORE INSERT ON banned_hashes BEGIN SELECT RAISE(ABORT, 'boom'); END`); err != nil {
		t.Fatal(err)
	}
	e.sayOp("weg aaaa")
	if want := "Fehler bei #aaaa, nichts gelöscht. Bitte später nochmal «weg aaaa»."; e.last() != want {
		t.Fatalf("reply %q", e.last())
	}
	e.openCase("a")
	if ok, _ := e.s.HashBanned(h("a")); ok {
		t.Fatal("banned")
	}
	if _, found, _ := e.s.Blob(h("a")); !found || !e.bucket.Has(h("a")) {
		t.Fatal("picture gone")
	}
	if _, err := db.Exec(`DROP TRIGGER no_ban`); err != nil {
		t.Fatal(err)
	}
	e.sayOp("weg aaaa")
	if e.last() != "gelöscht #aaaa" {
		t.Fatalf("retry reply %q", e.last())
	}
}

func TestHandleIgnoresStranger(t *testing.T) {
	e := newEnv(t)
	e.add("a", 1, 10)
	e.say(h("5"), 14, "weg aaaa")
	e.say(operator, 1059, "weg aaaa")
	e.say(operator, 7, "weg aaaa")
	if len(e.m.texts) != 0 {
		t.Fatalf("replied: %q", e.m.texts)
	}
	e.openCase("a")
}

func TestHandleSameWrapTwice(t *testing.T) {
	e := newEnv(t)
	e.add("a", 1, 10)
	in := Inbound{WrapID: h("e"), WrapAt: 5, SentAt: e.now.Unix(), Sender: operator, Kind: 14, Content: "weg aaaa"}
	e.r.Handle(context.Background(), in)
	e.r.Handle(context.Background(), in)
	if len(e.m.texts) != 1 {
		t.Fatalf("replies: %q", e.m.texts)
	}
}

func TestUnknownCommandReply(t *testing.T) {
	e := newEnv(t)
	e.sayOp("hallo")
	if e.last() != "Ich verstehe nur «weg» oder «weg <code>»." {
		t.Fatalf("reply %q", e.last())
	}
}

func TestHandleDropsOldMessage(t *testing.T) {
	e := newEnv(t)
	e.add("a", 1, 10)
	day := int64(24 * 3600)
	e.r.Handle(context.Background(), Inbound{WrapID: h("1"), WrapAt: e.now.Unix(), SentAt: e.now.Unix() - 8*day, Sender: operator, Kind: 14, Content: "weg aaaa"})
	if len(e.m.texts) != 0 {
		t.Fatalf("replied to an old message: %q", e.m.texts)
	}
	e.r.Handle(context.Background(), Inbound{WrapID: h("2"), WrapAt: e.now.Unix(), SentAt: e.now.Unix() - 6*day, Sender: operator, Kind: 14, Content: "weg aaaa"})
	if len(e.m.texts) != 1 {
		t.Fatalf("a 6 day old message should act: %q", e.m.texts)
	}
}

// sayAt is sayOp with an explicit send time, as a reply delayed by a relay
// blip would arrive.
func (e *env) sayAt(sentAt int64, text string) {
	e.wraps++
	e.r.Handle(context.Background(), Inbound{WrapID: h(string(rune('a' + e.wraps))), WrapAt: e.now.Unix(), SentAt: sentAt, Sender: operator, Kind: 14, Content: text})
}

func TestWegBareIgnoresCaseNotifiedAfterMessage(t *testing.T) {
	e := newEnv(t)
	t0 := e.now.Unix()
	e.add("a", 1, 10)
	e.add("b", 2, 10)
	if err := e.s.NoticeSent(h("a"), t0-300); err != nil {
		t.Fatal(err)
	}
	if err := e.s.NoticeSent(h("b"), t0+120); err != nil {
		t.Fatal(err)
	}
	e.sayAt(t0, "weg") // handled later, after b was announced
	if e.last() != "gelöscht #aaaa" {
		t.Fatalf("reply %q", e.last())
	}
	e.openCase("b")
	if ok, _ := e.s.HashBanned(h("b")); ok {
		t.Fatal("b banned")
	}
}

func TestWegBareAmbiguousWithinSkew(t *testing.T) {
	e := newEnv(t)
	t0 := e.now.Unix()
	e.add("a", 1, 10)
	e.add("b", 2, 10)
	if err := e.s.NoticeSent(h("a"), t0-300); err != nil {
		t.Fatal(err)
	}
	if err := e.s.NoticeSent(h("b"), t0+30); err != nil {
		t.Fatal(err)
	}
	e.sayAt(t0, "weg")
	if e.last() != "Mehrere neue Prüffälle, bitte «weg <code>»." {
		t.Fatalf("reply %q", e.last())
	}
	e.openCase("a")
	e.openCase("b")
}

func TestSummaryShowsDateWhenNotToday(t *testing.T) {
	e := newEnv(t)
	// 21:40 UTC on the 21st is 23:40 in Zurich
	e.add("a", time.Date(2026, 10, 21, 21, 40, 0, 0, time.UTC).Unix(), 0)
	e.r.Flush(context.Background())
	if len(e.m.texts) != 1 || e.m.texts[0] != "1 weitere Prüffälle seit 21.10. 23:40, siehe admin review" {
		t.Fatalf("texts: %q", e.m.texts)
	}
}

func TestStorageAlertIsSentOnceAnHourAtMost(t *testing.T) {
	e := newEnv(t)
	e.r.cfg.StorageAlertBytes = 1000
	if err := e.s.AddStored(store.Blob{SHA256: h("a"), Size: 1500, Type: "video/mp4", Width: 720, Height: 1280, CreatedAt: e.now.Unix()}, h("1"), 0); err != nil {
		t.Fatal(err)
	}
	e.r.Flush(context.Background())
	if len(e.m.texts) != 1 || !strings.Contains(e.m.texts[0], "Warnschwelle") {
		t.Fatalf("texts: %q", e.m.texts)
	}
	e.now = e.now.Add(2 * time.Hour)
	e.r.Flush(context.Background())
	if len(e.m.texts) != 1 {
		t.Fatalf("alerted again for the same crossing: %q", e.m.texts)
	}
}

func TestStorageAlertRetriesWhenTheMessageFails(t *testing.T) {
	e := newEnv(t)
	e.r.cfg.StorageAlertBytes = 1000
	if err := e.s.AddStored(store.Blob{SHA256: h("a"), Size: 1500, Type: "video/mp4", Width: 720, Height: 1280, CreatedAt: e.now.Unix()}, h("1"), 0); err != nil {
		t.Fatal(err)
	}
	e.m.fail = true
	e.r.Flush(context.Background())
	e.m.fail = false
	e.now = e.now.Add(2 * time.Hour)
	e.r.Flush(context.Background())
	if len(e.m.texts) != 1 {
		t.Fatalf("texts: %q", e.m.texts)
	}
}

// abuseEnv is newEnv with the strike rule of the spec (2 in 7 days).
func abuseEnv(t *testing.T, trusted ...string) *env {
	t.Helper()
	e := newEnv(t)
	cfg := Config{PublicURL: "https://media.example", Operator: operator,
		Abuse: limits.Abuse{Strikes: 2, StrikeWindow: 7 * 24 * time.Hour}, Trusted: map[string]bool{}}
	for _, pk := range trusted {
		cfg.Trusted[pk] = true
	}
	e.r = New(cfg, Deps{Store: e.s, Bucket: e.bucket, Messenger: e.m,
		Logger: slog.New(slog.NewTextHandler(io.Discard, nil)), Now: func() time.Time { return e.now }})
	return e
}

func (e *env) stored(c string) {
	e.t.Helper()
	b := store.Blob{SHA256: h(c), Size: 10, Type: "image/jpeg", Width: 4, Height: 4, CreatedAt: e.now.Unix() - 50}
	if err := e.s.AddStored(b, h("9"), 0.1); err != nil {
		e.t.Fatal(err)
	}
}

func TestWegCountsAsStrike(t *testing.T) {
	e := abuseEnv(t)
	e.add("a", e.now.Unix()-100, 10)
	e.add("b", e.now.Unix()-99, 10)
	e.stored("c")
	e.sayOp("weg aaaa")
	if b, _ := e.s.PubkeyBanned(h("9")); b {
		t.Fatal("banned after one «weg»")
	}
	e.sayOp("weg bbbb")
	if b, _ := e.s.PubkeyBanned(h("9")); !b {
		t.Fatal("not banned after two")
	}
	if c := e.openCase("c"); c.Delivery != store.DeliverySummary {
		t.Fatalf("case c: %+v", c)
	}
	// the operator hears of the ban right after the answer to «weg»
	n := len(e.m.texts)
	if n < 2 || e.m.texts[n-2] != "gelöscht #bbbb" || !strings.HasPrefix(e.m.texts[n-1], "Konto gesperrt: npub1") {
		t.Fatalf("messages: %q", e.m.texts)
	}
	if notices, _ := e.s.BanNotices(); len(notices) != 0 {
		t.Fatalf("notice still waits: %+v", notices)
	}
}

func TestWegOfATrustedAccountNeverBans(t *testing.T) {
	e := abuseEnv(t, h("9"))
	e.add("a", e.now.Unix()-100, 10)
	e.add("b", e.now.Unix()-99, 10)
	e.sayOp("weg aaaa")
	e.sayOp("weg bbbb")
	if b, _ := e.s.PubkeyBanned(h("9")); b {
		t.Fatal("a trusted account was banned")
	}
}

func TestWegWithoutTheStrikeRuleNeverBans(t *testing.T) {
	e := newEnv(t)
	e.add("a", e.now.Unix()-100, 10)
	e.add("b", e.now.Unix()-99, 10)
	e.sayOp("weg aaaa")
	e.sayOp("weg bbbb")
	if b, _ := e.s.PubkeyBanned(h("9")); b {
		t.Fatal("banned although the rule is off")
	}
}

// strikeOut bans h("9") in the store, with three stored pictures.
func (e *env) strikeOut() {
	e.t.Helper()
	for _, c := range []string{"a", "b", "c"} {
		e.stored(c)
	}
	for _, c := range []string{"e", "f"} {
		if err := e.s.LogRejected(h("9"), h(c), 10, "image/jpeg", 0.9, e.now.Unix()-10); err != nil {
			e.t.Fatal(err)
		}
	}
	if banned, err := e.s.StrikeOut(h("9"), 2, 0, e.now.Unix()); err != nil || !banned {
		e.t.Fatalf("strike out: %v %v", banned, err)
	}
}

func TestBanNoticeIsSent(t *testing.T) {
	e := abuseEnv(t)
	e.strikeOut()
	e.r.Flush(context.Background())
	npub, err := nip19.EncodePublicKey(h("9"))
	if err != nil {
		t.Fatal(err)
	}
	want := "Konto gesperrt: " + npub + "\n" +
		"2 Strikes in 7 Tagen (abgelehnt oder «weg»). 3 gespeicherte Bilder sind jetzt Prüffälle, siehe admin review.\n" +
		"Alles löschen: admin ban-pubkey " + npub + " --purge\n" +
		"Aufheben: admin unban-pubkey " + npub
	if len(e.m.texts) != 1 || e.m.texts[0] != want {
		t.Fatalf("messages:\n%q\nwant\n%q", e.m.texts, want)
	}
	e.r.Flush(context.Background())
	if len(e.m.texts) != 1 {
		t.Fatalf("sent again: %q", e.m.texts)
	}
}

func TestBanNoticeRetriedAfterAFailedSend(t *testing.T) {
	e := abuseEnv(t)
	e.strikeOut()
	e.m.fail = true
	e.r.Flush(context.Background())
	if notices, _ := e.s.BanNotices(); len(notices) != 1 {
		t.Fatalf("the unsent notice is gone: %+v", notices)
	}
	e.m.fail = false
	e.r.Flush(context.Background())
	if len(e.m.texts) != 1 || !strings.HasPrefix(e.m.texts[0], "Konto gesperrt: ") {
		t.Fatalf("messages: %q", e.m.texts)
	}
	if notices, _ := e.s.BanNotices(); len(notices) != 0 {
		t.Fatalf("notices: %+v", notices)
	}
}

// banMany bans n accounts in the store, each with two refusals and no pictures.
func (e *env) banMany(n int, from int) []string {
	e.t.Helper()
	var pubkeys []string
	for i := from; i < from+n; i++ {
		pk := fmt.Sprintf("%064x", i+1)
		for j := 0; j < 2; j++ {
			if err := e.s.LogRejected(pk, fmt.Sprintf("%063x%x", i+1, j), 10, "image/jpeg", 0.9, e.now.Unix()-10); err != nil {
				e.t.Fatal(err)
			}
		}
		if banned, err := e.s.StrikeOut(pk, 2, 0, e.now.Unix()+int64(i)); err != nil || !banned {
			e.t.Fatalf("strike out %d: %v %v", i, banned, err)
		}
		pubkeys = append(pubkeys, pk)
	}
	return pubkeys
}

// Keys are free: two refused pictures per throwaway key must not become one
// message each without end. Ten bans a day get a message of their own, the
// rest comes collected, once an hour at most.
func TestBanNoticesAreCappedPerDay(t *testing.T) {
	e := abuseEnv(t)
	pubkeys := e.banMany(12, 0)
	e.r.Flush(context.Background())
	if len(e.m.texts) != 11 {
		t.Fatalf("%d messages, want 10 single and 1 collected: %q", len(e.m.texts), e.m.texts)
	}
	for i := 0; i < 10; i++ {
		if !strings.HasPrefix(e.m.texts[i], "Konto gesperrt: ") {
			t.Fatalf("message %d: %q", i, e.m.texts[i])
		}
	}
	npub11, _ := nip19.EncodePublicKey(pubkeys[10])
	npub12, _ := nip19.EncodePublicKey(pubkeys[11])
	want := "2 weitere Konten automatisch gesperrt:\n" + npub11 + " · 2 Strikes · 0 Prüffälle\n" + npub12 + " · 2 Strikes · 0 Prüffälle"
	if e.m.texts[10] != want {
		t.Fatalf("collected:\n%q\nwant\n%q", e.m.texts[10], want)
	}
	if notices, _ := e.s.BanNotices(); len(notices) != 0 {
		t.Fatalf("notices left: %+v", notices)
	}

	// more bans within the hour wait
	e.banMany(3, 12)
	e.now = e.now.Add(30 * time.Minute)
	e.r.Flush(context.Background())
	if len(e.m.texts) != 11 {
		t.Fatalf("a message within the hour: %q", e.m.texts[11:])
	}
	e.now = e.now.Add(31 * time.Minute)
	e.r.Flush(context.Background())
	if len(e.m.texts) != 12 || !strings.HasPrefix(e.m.texts[11], "3 weitere Konten automatisch gesperrt:\n") {
		t.Fatalf("after the hour: %q", e.m.texts[11:])
	}

	// the next day single messages come again
	e.banMany(1, 15)
	e.now = e.now.Add(24 * time.Hour)
	e.r.Flush(context.Background())
	if len(e.m.texts) != 13 || !strings.HasPrefix(e.m.texts[12], "Konto gesperrt: ") {
		t.Fatalf("the next day: %q", e.m.texts[12:])
	}
}

func TestCollectedBanNoticeNamesAtMostTwenty(t *testing.T) {
	e := abuseEnv(t)
	e.banMany(35, 0)
	e.r.Flush(context.Background())
	last := e.last()
	if !strings.HasPrefix(last, "25 weitere Konten automatisch gesperrt:\n") || !strings.HasSuffix(last, "\nund 5 weitere, siehe admin bans") {
		t.Fatalf("collected: %q", last)
	}
	if n := strings.Count(last, "npub1"); n != 20 {
		t.Fatalf("%d npubs named, want 20", n)
	}
}
