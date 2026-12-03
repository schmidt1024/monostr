package api

import (
	"testing"
	"time"

	"monostr.com/media/internal/imagetest"
	"monostr.com/media/internal/limits"
	"monostr.com/media/internal/store"
)

// the numbers of the spec (2026-11-29 strikes and probation)
var specAbuse = limits.Abuse{Strikes: 2, StrikeWindow: 7 * 24 * time.Hour,
	ProbationUploads: 5, ProbationAge: 72 * time.Hour, ProbationThreshold: 0.40, ProbationPerDay: 10}

func abuseEnv(t *testing.T, change func(*Config)) *env {
	t.Helper()
	cfg := Config{Limits: generous, Threshold: 0.60, Reject: 0.85, Abuse: specAbuse}
	if change != nil {
		change(&cfg)
	}
	return newEnvWith(t, cfg)
}

// trusting whitelists the user with the ordinary video values.
func trusting(u user) limits.Trusted {
	return limits.Trusted{Pubkeys: map[string]bool{u.pk: true}, MaxVideoBytes: generous.MaxVideoBytes,
		MaxVideoSeconds: limits.DefaultMaxVideoSeconds, VideosPerDay: generous.PubkeyVideosPerDay, QuotaBytes: generous.PubkeyQuota}
}

// establish gives the user five stored pictures from four days ago: off probation.
func (e *env) establish(u user) {
	e.t.Helper()
	at := e.now.Add(-96 * time.Hour).Unix()
	for i := 0; i < 5; i++ {
		b := store.Blob{SHA256: hashOf([]byte{'e', u.pk[0], u.pk[1], byte(i)}), Size: 10, Type: "image/jpeg", Width: 4, Height: 3, CreatedAt: at}
		if err := e.store.AddStored(b, u.pk, 0.05); err != nil {
			e.t.Fatal(err)
		}
	}
}

func (e *env) scored(u user, seed uint8, score float64) result {
	e.t.Helper()
	e.nsfw.score = score
	return e.put(u, imagetest.JPEG(40, 30, seed), "image/jpeg", nil)
}

func TestSecondRefusalBans(t *testing.T) {
	e := abuseEnv(t, nil)
	u := newUser(t)
	e.want(e.scored(u, 1, 0.9), 403, CodeNSFW)
	if b, _ := e.store.PubkeyBanned(u.pk); b {
		t.Fatal("banned after one refusal")
	}
	e.want(e.scored(u, 2, 0.9), 403, CodeNSFW)
	e.want(e.scored(u, 3, 0.05), 403, CodeBanned)
	if n := e.notified.Load(); n != 1 {
		t.Fatalf("notify called %d times, want 1", n)
	}
	// somebody else is not touched
	e.want(e.scored(newUser(t), 4, 0.05), 201, "")
}

func TestBanPutsTheStoredPicturesIntoReview(t *testing.T) {
	e := abuseEnv(t, nil)
	u := newUser(t)
	e.want(e.scored(u, 1, 0.05), 201, "")
	e.want(e.scored(u, 2, 0.9), 403, CodeNSFW)
	e.want(e.scored(u, 3, 0.9), 403, CodeNSFW)
	cases, err := e.store.OpenReviews(10)
	if err != nil || len(cases) != 1 || cases[0].SHA256 != hashOf(imagetest.JPEG(40, 30, 1)) {
		t.Fatalf("cases: %+v, %v", cases, err)
	}
}

func TestSameRefusedPictureTwiceIsOneStrike(t *testing.T) {
	e := abuseEnv(t, nil)
	u := newUser(t)
	e.want(e.scored(u, 1, 0.9), 403, CodeNSFW)
	e.want(e.scored(u, 1, 0.9), 403, CodeNSFW)
	e.want(e.scored(u, 2, 0.05), 201, "")
}

func TestRefusedVideoIsAStrike(t *testing.T) {
	e := abuseEnv(t, nil)
	u := newUser(t)
	e.want(e.scored(u, 1, 0.9), 403, CodeNSFW)
	e.nsfw.score = 0.9
	e.want(e.put(u, []byte("a video the classifier refuses"), "video/mp4", nil), 403, CodeNSFW)
	e.want(e.scored(u, 2, 0.05), 403, CodeBanned)
}

func TestOldRefusalIsNoStrike(t *testing.T) {
	e := abuseEnv(t, nil)
	u := newUser(t)
	e.want(e.scored(u, 1, 0.9), 403, CodeNSFW)
	e.now = e.now.Add(7*24*time.Hour + time.Second)
	e.want(e.scored(u, 2, 0.9), 403, CodeNSFW)
	e.want(e.scored(u, 3, 0.05), 201, "")
}

func TestTrustedIsNeverBannedByStrikes(t *testing.T) {
	u := newUser(t)
	e := abuseEnv(t, func(c *Config) { c.Trusted = trusting(u) })
	e.want(e.scored(u, 1, 0.9), 403, CodeNSFW)
	e.want(e.scored(u, 2, 0.9), 403, CodeNSFW)
	e.want(e.scored(u, 3, 0.05), 201, "")
}

func TestStrikesOff(t *testing.T) {
	e := abuseEnv(t, func(c *Config) { c.Abuse.Strikes = 0 })
	u := newUser(t)
	for seed := uint8(1); seed <= 3; seed++ {
		e.want(e.scored(u, seed, 0.9), 403, CodeNSFW)
	}
	e.want(e.scored(u, 4, 0.05), 201, "")
}

func TestConcurrentRefusalsBanOnce(t *testing.T) {
	e := abuseEnv(t, nil)
	u := newUser(t)
	e.nsfw.score = 0.9
	statuses := e.parallel(4, func(int) (user, string) { return u, "203.0.113.9" })
	if count(statuses, 403) != 4 {
		t.Fatalf("statuses: %v", statuses)
	}
	notices, err := e.store.BanNotices()
	if err != nil || len(notices) != 1 {
		t.Fatalf("notices: %+v, %v", notices, err)
	}
}

func TestProbationReviewsFromTheLowerScore(t *testing.T) {
	e := abuseEnv(t, nil)
	fresh, old := newUser(t), newUser(t)
	e.establish(old)
	e.want(e.scored(fresh, 1, 0.45), 201, "")
	cases, err := e.store.OpenReviews(10)
	if err != nil || len(cases) != 1 || cases[0].Pubkey != fresh.pk {
		t.Fatalf("cases: %+v, %v", cases, err)
	}
	e.want(e.scored(old, 2, 0.45), 201, "")
	if cases, _ := e.store.OpenReviews(10); len(cases) != 1 {
		t.Fatalf("an established account went to review at 0.45: %+v", cases)
	}
	// below the probation threshold nobody goes to review
	e.want(e.scored(fresh, 3, 0.39), 201, "")
	if cases, _ := e.store.OpenReviews(10); len(cases) != 1 {
		t.Fatalf("0.39 went to review: %+v", cases)
	}
}

func TestProbationEndsWithFiveUploadsAndThreeDays(t *testing.T) {
	e := abuseEnv(t, nil)
	u := newUser(t)
	for seed := uint8(1); seed <= 5; seed++ {
		e.want(e.scored(u, seed, 0.05), 201, "")
	}
	e.now = e.now.Add(72*time.Hour - time.Second)
	e.want(e.scored(u, 6, 0.45), 201, "")
	if cases, _ := e.store.OpenReviews(10); len(cases) != 1 {
		t.Fatalf("one second before three days: %+v", cases)
	}
	e.now = e.now.Add(time.Second)
	e.want(e.scored(u, 7, 0.45), 201, "")
	if cases, _ := e.store.OpenReviews(10); len(cases) != 1 {
		t.Fatalf("at three days: %+v", cases)
	}
}

func TestProbationDailyLimit(t *testing.T) {
	e := abuseEnv(t, nil)
	fresh, old := newUser(t), newUser(t)
	e.establish(old)
	for seed := uint8(1); seed <= 10; seed++ {
		e.want(e.scored(fresh, seed, 0.05), 201, "")
	}
	e.want(e.scored(fresh, 11, 0.05), 429, CodeRate)
	for seed := uint8(21); seed <= 31; seed++ {
		e.want(e.scored(old, seed, 0.05), 201, "")
	}
}

func TestTrustedIsNeverOnProbation(t *testing.T) {
	u := newUser(t)
	e := abuseEnv(t, func(c *Config) { c.Trusted = trusting(u) })
	e.want(e.scored(u, 1, 0.45), 201, "")
	if cases, _ := e.store.OpenReviews(10); len(cases) != 0 {
		t.Fatalf("cases: %+v", cases)
	}
	for seed := uint8(2); seed <= 12; seed++ {
		e.want(e.scored(u, seed, 0.05), 201, "")
	}
}

func TestProbationOff(t *testing.T) {
	e := abuseEnv(t, func(c *Config) { c.Abuse.ProbationUploads = 0 })
	u := newUser(t)
	e.want(e.scored(u, 1, 0.45), 201, "")
	if cases, _ := e.store.OpenReviews(10); len(cases) != 0 {
		t.Fatalf("cases: %+v", cases)
	}
	for seed := uint8(2); seed <= 12; seed++ {
		e.want(e.scored(u, seed, 0.05), 201, "")
	}
}

func TestProbationWithoutItsThresholdKeepsTheLimit(t *testing.T) {
	e := abuseEnv(t, func(c *Config) { c.Abuse.ProbationThreshold = 0 })
	u := newUser(t)
	e.want(e.scored(u, 1, 0.45), 201, "")
	if cases, _ := e.store.OpenReviews(10); len(cases) != 0 {
		t.Fatalf("cases: %+v", cases)
	}
	for seed := uint8(2); seed <= 10; seed++ {
		e.want(e.scored(u, seed, 0.05), 201, "")
	}
	e.want(e.scored(u, 11, 0.05), 429, CodeRate)
}

func TestProbationThresholdMustNotPassThreshold(t *testing.T) {
	for _, bad := range []float64{0.7, -0.1} {
		cfg := Config{PublicURL: publicURL, Limits: generous, Threshold: 0.60, Reject: 0.85, Abuse: specAbuse, TempDir: t.TempDir()}
		cfg.Abuse.ProbationThreshold = bad
		if _, err := New(cfg, Deps{}); err == nil {
			t.Fatalf("ProbationThreshold %v accepted", bad)
		}
	}
}

// An upload that passed admission before the ban and is checked after it must
// not be stored: the ban's review cases were made without it, so nobody would
// ever look at it.
func TestUploadInFlightWhenTheBanLandsIsNotStored(t *testing.T) {
	e := abuseEnv(t, nil)
	u := newUser(t)
	data := imagetest.JPEG(40, 30, 1)
	release := e.hold()
	done := make(chan result, 1)
	go func() { done <- e.put(u, data, "image/jpeg", nil) }()
	for deadline := time.Now().Add(5 * time.Second); e.nsfw.waiting() == 0; {
		if time.Now().After(deadline) {
			t.Fatal("the upload never reached the classifier")
		}
		time.Sleep(time.Millisecond)
	}
	if err := e.store.BanPubkey(u.pk, "meanwhile", e.now.Unix()); err != nil {
		t.Fatal(err)
	}
	release()
	e.want(<-done, 403, CodeBanned)
	if _, found, _ := e.store.Blob(hashOf(data)); found {
		t.Fatal("the picture of a banned account was stored")
	}
	if e.bucket.Len() != 0 {
		t.Fatalf("%d objects left in the bucket", e.bucket.Len())
	}
}
