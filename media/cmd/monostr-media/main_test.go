package main

import (
	"strings"
	"testing"
	"time"

	"github.com/nbd-wtf/go-nostr/nip19"

	"monostr.com/media/internal/limits"
)

func getenv(m map[string]string) func(string) string {
	return func(k string) string { return m[k] }
}

var minimal = map[string]string{
	"MEDIA_PUBLIC_URL":   "https://media.example/",
	"MEDIA_CONTACT_NPUB": "npub1contact",
}

func with(extra map[string]string) map[string]string {
	out := map[string]string{}
	for k, v := range minimal {
		out[k] = v
	}
	for k, v := range extra {
		out[k] = v
	}
	return out
}

func TestLoadConfigDefaultsAreTheSpecLimits(t *testing.T) {
	c, err := loadConfig(getenv(minimal))
	if err != nil {
		t.Fatal(err)
	}
	// spec 2026-10-27 video §6: 2 GiB per pubkey, 20 GiB a day, videos up to 50 MiB, 5 a day, a word at 200 GB
	want := limits.Limits{MaxBytes: 10 << 20, PubkeyPerDay: 50, PubkeyQuota: 2 << 30, IPPerDay: 100, GlobalBytesPerDay: 20 << 30,
		MaxVideoBytes: 50 << 20, MaxVideoSeconds: 125, PubkeyVideosPerDay: 5, StorageAlertBytes: 200_000_000_000}
	if c.limits != want {
		t.Fatalf("limits: %+v", c.limits)
	}
	if len(c.trusted.Pubkeys) != 0 {
		t.Fatalf("trusted pubkeys by default: %v", c.trusted.Pubkeys)
	}
	if tr := c.trusted; tr.MaxVideoBytes != 314572800 || tr.MaxVideoSeconds != 900 || tr.VideosPerDay != 20 || tr.QuotaBytes != 21474836480 {
		t.Fatalf("trusted limits: %+v", tr)
	}
	if c.threshold != 0.60 || c.publicURL != "https://media.example" || c.dbPath != "/data/media.db" || c.nsfwURL != "http://127.0.0.1:8081" {
		t.Fatalf("config: %+v", c)
	}
	if c.maxInFlight != 16 {
		t.Fatalf("uploads in flight: %d", c.maxInFlight)
	}
}

func TestLoadConfigUploadsInFlight(t *testing.T) {
	c, err := loadConfig(getenv(with(map[string]string{"MEDIA_MAX_UPLOADS_IN_FLIGHT": "4"})))
	if err != nil || c.maxInFlight != 4 {
		t.Fatalf("override: %d %v", c.maxInFlight, err)
	}
	for _, bad := range []string{"0", "-1", "many"} {
		if _, err := loadConfig(getenv(with(map[string]string{"MEDIA_MAX_UPLOADS_IN_FLIGHT": bad}))); err == nil {
			t.Errorf("%q accepted", bad)
		}
	}
}

func TestLoadConfigOverridesAndS3(t *testing.T) {
	c, err := loadConfig(getenv(with(map[string]string{
		"MEDIA_MAX_BYTES": "2048", "MEDIA_PUBKEY_UPLOADS_PER_DAY": "3", "MEDIA_PUBKEY_QUOTA_BYTES": "4096",
		"MEDIA_IP_UPLOADS_PER_DAY": "5", "MEDIA_GLOBAL_BYTES_PER_DAY": "8192", "MEDIA_NSFW_THRESHOLD": "0.33",
		"MEDIA_MAX_VIDEO_BYTES": "16384", "MEDIA_PUBKEY_VIDEOS_PER_DAY": "2", "MEDIA_STORAGE_ALERT_BYTES": "32768",
		"S3_ENDPOINT": "https://s3.example", "S3_REGION": "hel1", "S3_BUCKET": "b", "S3_ACCESS_KEY": "a", "S3_SECRET_KEY": "s",
	})))
	if err != nil {
		t.Fatal(err)
	}
	want := limits.Limits{MaxBytes: 2048, PubkeyPerDay: 3, PubkeyQuota: 4096, IPPerDay: 5, GlobalBytesPerDay: 8192,
		MaxVideoBytes: 16384, MaxVideoSeconds: 125, PubkeyVideosPerDay: 2, StorageAlertBytes: 32768}
	if c.limits != want || c.threshold != 0.33 || c.s3.Bucket != "b" || c.s3.Endpoint != "https://s3.example" {
		t.Fatalf("config: %+v", c)
	}
}

func TestLoadConfigRejects(t *testing.T) {
	for name, env := range map[string]map[string]string{
		"no public url":          {"MEDIA_CONTACT_NPUB": "npub1contact"},
		"relative public url":    with(map[string]string{"MEDIA_PUBLIC_URL": "media.example"}),
		"no contact":             {"MEDIA_PUBLIC_URL": "https://media.example"},
		"contact not an npub":    with(map[string]string{"MEDIA_CONTACT_NPUB": "someone@example.com"}),
		"threshold zero":         with(map[string]string{"MEDIA_NSFW_THRESHOLD": "0"}),
		"threshold above one":    with(map[string]string{"MEDIA_NSFW_THRESHOLD": "1.5"}),
		"threshold not a number": with(map[string]string{"MEDIA_NSFW_THRESHOLD": "strict"}),
		"max bytes zero":         with(map[string]string{"MEDIA_MAX_BYTES": "0"}),
		"quota not a number":     with(map[string]string{"MEDIA_PUBKEY_QUOTA_BYTES": "500MB"}),
		"negative daily limit":   with(map[string]string{"MEDIA_PUBKEY_UPLOADS_PER_DAY": "-1"}),

		"trusted npub":                  with(map[string]string{"MEDIA_TRUSTED_PUBKEYS": "npub1" + strings.Repeat("q", 58)}),
		"trusted short":                 with(map[string]string{"MEDIA_TRUSTED_PUBKEYS": strings.Repeat("a", 63)}),
		"trusted non-hex":               with(map[string]string{"MEDIA_TRUSTED_PUBKEYS": strings.Repeat("a", 63) + "g"}),
		"trusted seconds above ceiling": with(map[string]string{"MEDIA_TRUSTED_MAX_VIDEO_SECONDS": "901"}),
		"trusted bytes above ceiling":   with(map[string]string{"MEDIA_TRUSTED_MAX_VIDEO_BYTES": "314572801"}),
		"video bytes above ceiling":     with(map[string]string{"MEDIA_MAX_VIDEO_BYTES": "314572801"}),
		"video seconds above ceiling":   with(map[string]string{"MEDIA_MAX_VIDEO_SECONDS": "901"}),
		"trusted per day zero":          with(map[string]string{"MEDIA_TRUSTED_VIDEOS_PER_DAY": "0"}),
	} {
		if _, err := loadConfig(getenv(env)); err == nil {
			t.Errorf("%s accepted", name)
		}
	}
}

// operatorNpub is a valid npub for the review tests.
var operatorNpub = func() string {
	n, err := nip19.EncodePublicKey(strings.Repeat("ab", 32))
	if err != nil {
		panic(err)
	}
	return n
}()

func TestConfigReject(t *testing.T) {
	c, err := loadConfig(getenv(with(map[string]string{"MEDIA_REVIEW_NPUB": operatorNpub, "MEDIA_NOSTR_NSEC": "nsec1x"})))
	if err != nil || c.reject != 0.85 || c.threshold != 0.60 {
		t.Fatalf("default: %+v %v", c, err)
	}
	if _, err := loadConfig(getenv(with(map[string]string{"MEDIA_NSFW_REJECT": "0.5"}))); err == nil {
		t.Error("a reject below the threshold was accepted")
	}
	c, err = loadConfig(getenv(with(map[string]string{"MEDIA_NSFW_REJECT": "0.6"})))
	if err != nil || c.reject != c.threshold {
		t.Fatalf("reject equal to the threshold: %+v %v", c, err)
	}
	if _, err := loadConfig(getenv(with(map[string]string{"MEDIA_NSFW_THRESHOLD": "NaN"}))); err == nil {
		t.Error("a NaN threshold was accepted")
	}
	for _, bad := range []string{"x", "1.5", "NaN"} {
		if _, err := loadConfig(getenv(with(map[string]string{"MEDIA_NSFW_REJECT": bad}))); err == nil {
			t.Errorf("reject %q accepted", bad)
		}
	}
}

func TestConfigReviewNeedsNsec(t *testing.T) {
	if _, err := loadConfig(getenv(with(map[string]string{"MEDIA_REVIEW_NPUB": operatorNpub}))); err == nil {
		t.Fatal("a review npub without a server key was accepted")
	}
	if _, err := loadConfig(getenv(with(map[string]string{"MEDIA_REVIEW_NPUB": "npub1nonsense", "MEDIA_NOSTR_NSEC": "nsec1x"}))); err == nil {
		t.Fatal("a broken review npub was accepted")
	}
	c, err := loadConfig(getenv(with(map[string]string{"MEDIA_REVIEW_NPUB": operatorNpub, "MEDIA_NOSTR_NSEC": "nsec1x"})))
	if err != nil || c.reviewer != strings.Repeat("ab", 32) || c.noReviewer {
		t.Fatalf("configured: %+v %v", c, err)
	}
}

func TestConfigWithoutReviewer(t *testing.T) {
	c, err := loadConfig(getenv(with(map[string]string{"MEDIA_NSFW_REJECT": "0.9"})))
	if err != nil {
		t.Fatal(err)
	}
	if !c.noReviewer || c.reject != c.threshold {
		t.Fatalf("without a reviewer the grey zone must be off: %+v", c)
	}
}

func TestConfigRelaysAndDMCap(t *testing.T) {
	c, err := loadConfig(getenv(minimal))
	if err != nil || len(c.relays) != 1 || c.relays[0] != "wss://relay.monostr.com" || c.reviewDMsPerDay != 20 {
		t.Fatalf("defaults: %+v %v", c, err)
	}
	c, err = loadConfig(getenv(with(map[string]string{"MEDIA_NOSTR_RELAYS": "wss://a.example, wss://b.example", "MEDIA_REVIEW_DMS_PER_DAY": "3"})))
	if err != nil || len(c.relays) != 2 || c.relays[1] != "wss://b.example" || c.reviewDMsPerDay != 3 {
		t.Fatalf("override: %+v %v", c, err)
	}
	for _, bad := range []string{"http://x", "wss://a.example,ftp://b", ","} {
		if _, err := loadConfig(getenv(with(map[string]string{"MEDIA_NOSTR_RELAYS": bad}))); err == nil {
			t.Errorf("relays %q accepted", bad)
		}
	}
	if _, err := loadConfig(getenv(with(map[string]string{"MEDIA_REVIEW_DMS_PER_DAY": "0"}))); err == nil {
		t.Error("a cap of 0 was accepted")
	}
}

func TestTrustedPubkeysParse(t *testing.T) {
	a := "ABCDEF01" + strings.Repeat("a", 52) + "FEDC"
	b := strings.Repeat("b", 64)
	c, err := loadConfig(getenv(with(map[string]string{"MEDIA_TRUSTED_PUBKEYS": " " + a + " , ," + b + " "})))
	if err != nil {
		t.Fatal(err)
	}
	if len(c.trusted.Pubkeys) != 2 || !c.trusted.Pubkeys[strings.ToLower(a)] || !c.trusted.Pubkeys[b] {
		t.Fatalf("pubkeys: %v", c.trusted.Pubkeys)
	}
}

func TestLoadConfigAbuseDefaults(t *testing.T) {
	c, err := loadConfig(getenv(with(map[string]string{"MEDIA_REVIEW_NPUB": operatorNpub, "MEDIA_NOSTR_NSEC": "nsec1x"})))
	if err != nil {
		t.Fatal(err)
	}
	// spec 2026-11-29 strikes and probation
	want := limits.Abuse{Strikes: 2, StrikeWindow: 7 * 24 * time.Hour,
		ProbationUploads: 5, ProbationAge: 72 * time.Hour, ProbationThreshold: 0.40, ProbationPerDay: 10}
	if c.abuse != want {
		t.Fatalf("abuse: %+v", c.abuse)
	}
}

func TestLoadConfigAbuseOverridesAndOff(t *testing.T) {
	c, err := loadConfig(getenv(with(map[string]string{"MEDIA_REVIEW_NPUB": operatorNpub, "MEDIA_NOSTR_NSEC": "nsec1x",
		"MEDIA_STRIKES": "3", "MEDIA_STRIKE_DAYS": "14", "MEDIA_PROBATION_UPLOADS": "8", "MEDIA_PROBATION_DAYS": "0",
		"MEDIA_PROBATION_THRESHOLD": "0.5", "MEDIA_PROBATION_UPLOADS_PER_DAY": "20"})))
	if err != nil {
		t.Fatal(err)
	}
	want := limits.Abuse{Strikes: 3, StrikeWindow: 14 * 24 * time.Hour,
		ProbationUploads: 8, ProbationAge: 0, ProbationThreshold: 0.5, ProbationPerDay: 20}
	if c.abuse != want {
		t.Fatalf("abuse: %+v", c.abuse)
	}
	c, err = loadConfig(getenv(with(map[string]string{"MEDIA_STRIKES": "0", "MEDIA_PROBATION_UPLOADS": "0"})))
	if err != nil {
		t.Fatal(err)
	}
	if c.abuse.Strikes != 0 || c.abuse.ProbationUploads != 0 {
		t.Fatalf("not switched off: %+v", c.abuse)
	}
}

func TestLoadConfigAbuseRejects(t *testing.T) {
	for key, values := range map[string][]string{
		"MEDIA_STRIKES":                   {"-1", "two"},
		"MEDIA_STRIKE_DAYS":               {"0", "-1", "a week"},
		"MEDIA_PROBATION_UPLOADS":         {"-1", "few"},
		"MEDIA_PROBATION_DAYS":            {"-1", "x"},
		"MEDIA_PROBATION_THRESHOLD":       {"0.61", "0", "-0.1", "low", "NaN"},
		"MEDIA_PROBATION_UPLOADS_PER_DAY": {"0", "-1", "x"},
	} {
		for _, v := range values {
			_, err := loadConfig(getenv(with(map[string]string{"MEDIA_REVIEW_NPUB": operatorNpub, "MEDIA_NOSTR_NSEC": "nsec1x", key: v})))
			if err == nil {
				t.Errorf("%s=%s accepted", key, v)
			} else if !strings.Contains(err.Error(), key) {
				t.Errorf("%s=%s: the error does not name the variable: %v", key, v, err)
			}
		}
	}
}

func TestConfigWithoutReviewerHasNoProbationThreshold(t *testing.T) {
	c, err := loadConfig(getenv(minimal))
	if err != nil {
		t.Fatal(err)
	}
	if c.abuse.ProbationThreshold != 0 || c.abuse.ProbationPerDay != 10 || c.abuse.Strikes != 2 {
		t.Fatalf("abuse without a reviewer: %+v", c.abuse)
	}
}

// An operator who lowers the review threshold below 0.40 must not have to set
// the probation threshold too: its default follows down.
func TestProbationThresholdDefaultFollowsALowerThreshold(t *testing.T) {
	c, err := loadConfig(getenv(with(map[string]string{"MEDIA_REVIEW_NPUB": operatorNpub, "MEDIA_NOSTR_NSEC": "nsec1x",
		"MEDIA_NSFW_THRESHOLD": "0.3"})))
	if err != nil {
		t.Fatal(err)
	}
	if c.abuse.ProbationThreshold != 0.3 {
		t.Fatalf("probation threshold = %v, want 0.3", c.abuse.ProbationThreshold)
	}
}

// The rules reach both places that apply them: without these assignments
// every other test passes and the feature is off in production.
func TestAbuseSettingsReachTheServerAndTheReviewer(t *testing.T) {
	pk := strings.Repeat("ab", 32)
	c, err := loadConfig(getenv(with(map[string]string{"MEDIA_REVIEW_NPUB": operatorNpub, "MEDIA_NOSTR_NSEC": "nsec1x",
		"MEDIA_TRUSTED_PUBKEYS": pk, "MEDIA_STRIKES": "3"})))
	if err != nil {
		t.Fatal(err)
	}
	if c.abuse.Strikes != 3 || c.abuse.ProbationUploads != 5 {
		t.Fatalf("abuse: %+v", c.abuse)
	}
	if got := apiConfig(c); got.Abuse != c.abuse || !got.Trusted.Pubkeys[pk] {
		t.Fatalf("api config: abuse %+v, trusted %v", got.Abuse, got.Trusted.Pubkeys)
	}
	if got := reviewConfig(c); got.Abuse != c.abuse || !got.Trusted[pk] || got.Operator != c.reviewer {
		t.Fatalf("review config: %+v", got)
	}
}
