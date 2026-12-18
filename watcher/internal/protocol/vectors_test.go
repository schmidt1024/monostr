package protocol

import (
	"bytes"
	"crypto/sha256"
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"sort"
	"strconv"
	"strings"
	"testing"

	"github.com/nbd-wtf/go-nostr"
)

// The shared protocol vectors (docs/protocol/vectors/README.md), watcher side.

const vectorsDir = "../../../docs/protocol/vectors"

// vector is one shared example: a signed event or an HTTP body and what a reader must make of it.
// Fields keep their JSON text (json.RawMessage) so numbers above 2^53 compare exactly.
type vector struct {
	Name    string
	Since   string
	Sides   []string
	Event   *nostr.Event
	Body    *string
	Context map[string]json.RawMessage
	Valid   bool
	Fields  map[string]json.RawMessage
}

// hasSide reports whether side ("client" or "watcher") runs the vector.
func (v vector) hasSide(side string) bool {
	for _, s := range v.Sides {
		if s == side {
			return true
		}
	}
	return false
}

// contextInt64 returns the integer context value key; the test fails when it is missing.
func (v vector) contextInt64(t *testing.T, key string) int64 {
	t.Helper()
	raw, ok := v.Context[key]
	if !ok {
		t.Fatalf("%s: context has no %q", v.Name, key)
	}
	var n int64
	if err := json.Unmarshal(raw, &n); err != nil {
		t.Fatalf("%s: context %q: %v", v.Name, key, err)
	}
	return n
}

// strictObject decodes data as a JSON object whose keys are all of required plus any of optional; a misspelt key
// cannot turn a vector into one that checks nothing.
func strictObject(data []byte, required, optional []string) (map[string]json.RawMessage, error) {
	var o map[string]json.RawMessage
	if err := json.Unmarshal(data, &o); err != nil {
		return nil, err
	}
	allowed := map[string]bool{}
	for _, k := range append(append([]string{}, required...), optional...) {
		allowed[k] = true
	}
	var unknown []string
	for k := range o {
		if !allowed[k] {
			unknown = append(unknown, k)
		}
	}
	if len(unknown) > 0 {
		sort.Strings(unknown)
		return nil, fmt.Errorf("unknown keys %v", unknown)
	}
	for _, k := range required {
		if _, ok := o[k]; !ok {
			return nil, fmt.Errorf("no %q", k)
		}
	}
	return o, nil
}

// decodeStrict decodes raw into out and fails on trailing data.
func decodeStrict(raw json.RawMessage, out any) error {
	dec := json.NewDecoder(bytes.NewReader(raw))
	if err := dec.Decode(out); err != nil {
		return err
	}
	if dec.More() {
		return errors.New("trailing data")
	}
	return nil
}

// loadVectors reads ../../../docs/protocol/vectors/<name>.json, as strictly as the app's loader (Vectors.kt): every
// vector needs name, since, sides (client and/or watcher), context and expect with exactly valid and fields, plus
// exactly one of event and body; any other key fails the test.
func loadVectors(t *testing.T, name string) []vector {
	t.Helper()
	data, err := os.ReadFile(filepath.Join(vectorsDir, name+".json"))
	if err != nil {
		t.Fatalf("%s: %v", name, err)
	}
	vectors, err := parseVectors(data)
	if err != nil {
		t.Fatalf("%s.json: %v", name, err)
	}
	return vectors
}

// parseVectors decodes the text of a vector file; see loadVectors.
func parseVectors(data []byte) ([]vector, error) {
	var raws []json.RawMessage
	if err := json.Unmarshal(data, &raws); err != nil {
		return nil, err
	}
	vectors := make([]vector, 0, len(raws))
	for i, raw := range raws {
		v, err := parseVector(raw)
		if err != nil {
			return nil, fmt.Errorf("[%d] %s: %w", i, v.Name, err)
		}
		vectors = append(vectors, v)
	}
	return vectors, nil
}

func parseVector(raw json.RawMessage) (vector, error) {
	var v vector
	o, err := strictObject(raw, []string{"name", "since", "sides", "context", "expect"}, []string{"event", "body"})
	if err != nil {
		return v, err
	}
	if err := decodeStrict(o["name"], &v.Name); err != nil || v.Name == "" {
		return v, fmt.Errorf("bad name: %v", err)
	}
	if err := decodeStrict(o["since"], &v.Since); err != nil {
		return v, fmt.Errorf("since: %w", err)
	}
	if err := decodeStrict(o["sides"], &v.Sides); err != nil || len(v.Sides) == 0 {
		return v, fmt.Errorf("sides must be a non-empty list: %v", err)
	}
	for _, s := range v.Sides {
		if s != "client" && s != "watcher" {
			return v, fmt.Errorf("sides must be client and/or watcher, are %v", v.Sides)
		}
	}
	_, hasEvent := o["event"]
	_, hasBody := o["body"]
	if hasEvent == hasBody {
		return v, errors.New("exactly one of event and body")
	}
	if hasEvent {
		v.Event = &nostr.Event{}
		if err := decodeStrict(o["event"], v.Event); err != nil {
			return v, fmt.Errorf("event: %w", err)
		}
	} else {
		v.Body = new(string)
		if err := decodeStrict(o["body"], v.Body); err != nil {
			return v, fmt.Errorf("body: %w", err)
		}
	}
	if err := decodeStrict(o["context"], &v.Context); err != nil || v.Context == nil {
		return v, fmt.Errorf("context must be an object: %v", err)
	}
	expect, err := strictObject(o["expect"], []string{"valid", "fields"}, nil)
	if err != nil {
		return v, fmt.Errorf("expect needs exactly valid and fields: %w", err)
	}
	if err := decodeStrict(expect["valid"], &v.Valid); err != nil {
		return v, fmt.Errorf("expect.valid: %w", err)
	}
	if err := decodeStrict(expect["fields"], &v.Fields); err != nil || v.Fields == nil {
		return v, fmt.Errorf("expect.fields must be an object: %v", err)
	}
	return v, nil
}

// runVectors judges every watcher vector of file with judge (nil map = not valid) and reports every mismatch. A
// key in fields that judge does not produce fails, unless it is in clientOnly (a value only a client reads).
func runVectors(t *testing.T, file string, clientOnly []string, judge func(v vector) map[string]any) {
	t.Helper()
	skip := map[string]bool{}
	for _, k := range clientOnly {
		skip[k] = true
	}
	ran := 0
	for _, v := range loadVectors(t, file) {
		if !v.hasSide("watcher") {
			continue
		}
		ran++
		got := judge(v)
		if (got != nil) != v.Valid {
			t.Errorf("%s: expected valid=%v, got valid=%v", v.Name, v.Valid, got != nil)
			continue
		}
		keys := make([]string, 0, len(v.Fields))
		for k := range v.Fields {
			keys = append(keys, k)
		}
		sort.Strings(keys)
		for _, k := range keys {
			if skip[k] {
				continue
			}
			value, ok := got[k]
			if !ok {
				t.Errorf("%s: field %q is not known for this kind", v.Name, k)
				continue
			}
			actual, err := json.Marshal(value)
			if err != nil {
				t.Fatalf("%s: field %q: %v", v.Name, k, err)
			}
			var want bytes.Buffer
			if err := json.Compact(&want, v.Fields[k]); err != nil {
				t.Fatalf("%s: field %q: %v", v.Name, k, err)
			}
			if !bytes.Equal(actual, want.Bytes()) {
				t.Errorf("%s: field %q expected %s, got %s", v.Name, k, want.String(), actual)
			}
		}
	}
	if ran == 0 {
		t.Fatalf("%s: no watcher vectors", file)
	}
}

// TestIntentVectors: ParseIntent at context.now. `note` is null for a profile tip and `amount` null when the tag is
// missing (ParseIntent keeps 0, which a present amount can never be). `comment` (the content) is read by clients only.
func TestIntentVectors(t *testing.T) {
	runVectors(t, "intent", []string{"comment"}, func(v vector) map[string]any {
		in, err := ParseIntent(v.Event, v.contextInt64(t, "now"))
		if err != nil {
			if !errors.Is(err, ErrInvalidIntent) {
				t.Fatalf("%s: %v", v.Name, err)
			}
			return nil
		}
		var note, amount any
		if in.NoteID != "" {
			note = in.NoteID
		}
		if in.Amount != 0 {
			amount = in.Amount
		}
		return map[string]any{
			"recipient": in.Recipient, "sender": in.Sender, "note": note, "amount": amount, "pid": in.PID,
			"bound": in.Bound, "anon": in.Anon, "type": in.Type, "expiration": in.Expiration,
		}
	})
}

// TestReceiptVectors: the watcher side of a receipt vector is BuildReceipt. It parses context.intent at the receipt's
// created_at, builds the receipt for context.received at that time and signs as the receipt's author: the event id
// must be the vector's, so the tags (which, in which order, unknown intent tags left out), kind, content and created_at
// are exactly what the watcher writes. `count` and `total` (sums over several receipts) are read by clients only.
func TestReceiptVectors(t *testing.T) {
	runVectors(t, "receipt", []string{"count", "total"}, func(v vector) map[string]any {
		var intentEvent nostr.Event
		if err := json.Unmarshal(v.Context["intent"], &intentEvent); err != nil {
			t.Fatalf("%s: context intent: %v", v.Name, err)
		}
		in, err := ParseIntent(&intentEvent, int64(v.Event.CreatedAt))
		if err != nil {
			t.Fatalf("%s: intent: %v", v.Name, err)
		}
		built := BuildReceipt(in, v.contextInt64(t, "received"), int64(v.Event.CreatedAt))
		built.PubKey = v.Event.PubKey
		if built.GetID() != v.Event.ID {
			t.Logf("%s: watcher builds kind %d tags %v content %q, vector has kind %d tags %v content %q", v.Name,
				built.Kind, built.Tags, built.Content, v.Event.Kind, v.Event.Tags, v.Event.Content)
			return nil
		}
		fields := map[string]any{"watcher_pubkey": built.PubKey, "note": nil, "sender": nil, "amount": nil}
		for _, tag := range built.Tags {
			switch tag[0] {
			case "e":
				fields["note"] = tag[1]
			case "p":
				fields["recipient"] = tag[1]
			case "P":
				fields["sender"] = tag[1]
			case "amount":
				n, err := strconv.ParseInt(tag[1], 10, 64)
				if err != nil {
					t.Fatalf("%s: amount %q: %v", v.Name, tag[1], err)
				}
				fields["amount"] = n
			case "intent":
				fields["intent"] = tag[1]
			case "type":
				fields["type"] = tag[1]
			}
		}
		return fields
	})
}

// TestReceiptDeletionVectors: a kind 5 in a receipt vector's context that the watcher signed is what BuildDeletion
// writes for that receipt.
func TestReceiptDeletionVectors(t *testing.T) {
	checked := 0
	for _, v := range loadVectors(t, "receipt") {
		raw, ok := v.Context["deletions"]
		if !ok {
			continue
		}
		var deletions []nostr.Event
		if err := json.Unmarshal(raw, &deletions); err != nil {
			t.Fatalf("%s: deletions: %v", v.Name, err)
		}
		for _, d := range deletions {
			if d.PubKey != v.Event.PubKey {
				continue
			}
			built := BuildDeletion(v.Event.ID, int64(d.CreatedAt))
			built.PubKey = d.PubKey
			if built.GetID() != d.ID {
				t.Errorf("%s: watcher builds kind 5 tags %v content %q, vector has tags %v content %q", v.Name,
					built.Tags, built.Content, d.Tags, d.Content)
			}
			checked++
		}
	}
	if checked == 0 {
		t.Fatal("no kind 5 by a receipt's watcher in receipt.json")
	}
}

// TestVectorChecksums: the vector files are locked. SHA256SUMS (the output of `sha256sum *.json` in the folder) names
// every *.json file of the folder and its SHA-256; a changed, added or removed vector file fails until the list is
// written again on purpose.
func TestVectorChecksums(t *testing.T) {
	data, err := os.ReadFile(filepath.Join(vectorsDir, "SHA256SUMS"))
	if err != nil {
		t.Fatal(err)
	}
	listed := map[string]bool{}
	for _, line := range strings.Split(strings.TrimRight(string(data), "\n"), "\n") {
		sum, file, ok := strings.Cut(line, "  ")
		if !ok || len(sum) != 64 || strings.ContainsAny(file, "/\\") {
			t.Fatalf("SHA256SUMS: bad line %q", line)
		}
		listed[file] = true
		content, err := os.ReadFile(filepath.Join(vectorsDir, file))
		if err != nil {
			t.Errorf("%s: %v", file, err)
			continue
		}
		if got := fmt.Sprintf("%x", sha256.Sum256(content)); got != sum {
			t.Errorf("%s: SHA-256 %s, SHA256SUMS says %s", file, got, sum)
		}
	}
	files, err := filepath.Glob(filepath.Join(vectorsDir, "*.json"))
	if err != nil {
		t.Fatal(err)
	}
	for _, f := range files {
		if !listed[filepath.Base(f)] {
			t.Errorf("%s is not in SHA256SUMS", filepath.Base(f))
		}
	}
	if len(files) == 0 {
		t.Fatal("no vector files")
	}
}

// TestVectorsLoaderIsStrict: a misspelt or unknown key fails the load.
func TestVectorsLoaderIsStrict(t *testing.T) {
	good := `{"name":"x","since":"1.0","sides":["watcher"],"body":"{}","context":{},"expect":{"valid":true,"fields":{}}}`
	bad := map[string]string{
		"unknown top-level key": strings.Replace(good, `"since"`, `"mood":1,"since"`, 1),
		"misspelt fields":       strings.Replace(good, `"fields"`, `"feilds"`, 1),
		"unknown side":          strings.Replace(good, `["watcher"]`, `["relay"]`, 1),
		"no context":            strings.Replace(good, `"context":{},`, ``, 1),
		"event and body":        strings.Replace(good, `"body":"{}"`, `"body":"{}","event":{}`, 1),
	}
	for what, text := range bad {
		if _, err := parseVectors([]byte("[" + text + "]")); err == nil {
			t.Errorf("%s: loaded without error", what)
		}
	}
	if _, err := parseVectors([]byte("[" + good + "]")); err != nil {
		t.Errorf("good vector: %v", err)
	}
}
