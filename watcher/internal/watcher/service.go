// Package watcher is the orchestration core: registration, intents, hooks,
// the periodic sweep and startup recovery. It talks to LWS, relays and the
// chain only through small interfaces so tests can use fakes.
package watcher

import (
	"context"
	"encoding/hex"
	"errors"
	"fmt"
	"log/slog"
	"strconv"
	"sync"
	"sync/atomic"
	"time"

	"github.com/nbd-wtf/go-nostr"

	"monostr.com/watcher/internal/api"
	"monostr.com/watcher/internal/lws"
	"monostr.com/watcher/internal/monero"
	"monostr.com/watcher/internal/protocol"
	"monostr.com/watcher/internal/ratelimit"
	"monostr.com/watcher/internal/store"
)

type LWSClient interface {
	EnsureAccount(ctx context.Context, address, viewKeyHex string) error
	ModifyAccountStatus(ctx context.Context, status string, addresses []string) error
	// DeleteAccounts removes addresses with their view keys; lws.ErrNoDelete
	// when the backend has no such command.
	DeleteAccounts(ctx context.Context, addresses []string) error
	ListAccounts(ctx context.Context) (active, inactive, hidden []string, err error)
	WebhookAdd(ctx context.Context, address, paymentID, token, url string, confirmations uint32) (string, error)
	WebhookDeleteUUID(ctx context.Context, eventIDs []string) error
	Rescan(ctx context.Context, height uint64, addresses []string) error
}

// RelayPool is the subset of relays.Pool the watcher needs. Fetch is the
// EOSE-bounded backfill primitive (Task 8 addendum, Ruling A): a live
// subscription resumes with since = now after a reconnect, so intents
// published during an outage must be re-fetched explicitly.
type RelayPool interface {
	Publish(ctx context.Context, urls []string, ev nostr.Event) (int, []error)
	FetchRelayList(ctx context.Context, urls []string, pubkey string) (read, write []string, found bool)
	Fetch(ctx context.Context, urls []string, filter nostr.Filter) []*nostr.Event
}

type HeightSource interface {
	Height(ctx context.Context) (uint64, error)
}

type Config struct {
	SecretKey       string
	Network         monero.Network
	Relays          []string
	PublicRelays    []string // advertised by Info; Relays when empty
	RelayListRelays []string
	HookURL         string
	Version         string
	Now             func() int64
	// MaxNewAccountsPerHour caps registrations of pubkeys without an account
	// across all clients; 0 = DefaultMaxNewAccountsPerHour, < 0 = no cap.
	MaxNewAccountsPerHour int
}

// DefaultMaxNewAccountsPerHour is the global cap on new accounts per hour.
const DefaultMaxNewAccountsPerHour = 100

type Deps struct {
	Store       *store.Store
	LWS         LWSClient
	Relays      RelayPool
	Height      HeightSource
	IntentLimit *ratelimit.Window
	Logger      *slog.Logger
}

const (
	MaxOpenIntentsPerRecipient = 500
	MaxOpenIntentsPerSender    = 20 // per (recipient, sender)
	ReceiptTimeoutSeconds      = 3600
	RelayCacheTTLSeconds       = 86400
	IntentLookbackSeconds      = 3600
	intentsPerSenderPerHour    = 60

	metaLastSeenIntent = "last_seen_intent_ts"
	metaLastHeight     = MetaLastHeight
	metaPendingRescan  = "pending_rescan_height"
	metaLastSeenHeight = "last_seen_height"
)

// MetaLastHeight is the store meta key of the chain height the sweep last
// recorded (decimal); the personal watcher restores new wallets from it.
const MetaLastHeight = "last_height"

type Service struct {
	cfg    Config
	deps   Deps
	pubkey string
	log    *slog.Logger
	// startedAt: intents older than this may have receipts from a run whose database is gone
	startedAt int64
	// accountMu serialises Register and Unregister, so an address is never
	// deactivated at LWS while a concurrent registration adds a user of it
	accountMu sync.Mutex
	// noDelete is set once the backend answered that it cannot delete
	// accounts; until restart addresses are only set inactive.
	noDelete atomic.Bool
	// newAccounts counts new registrations under one key (nil: no cap)
	newAccounts *ratelimit.Window
}

func New(cfg Config, deps Deps) (*Service, error) {
	pubkey, err := nostr.GetPublicKey(cfg.SecretKey)
	if err != nil {
		return nil, fmt.Errorf("watcher secret key: %w", err)
	}
	if cfg.Now == nil {
		cfg.Now = func() int64 { return time.Now().Unix() }
	}
	if deps.IntentLimit == nil {
		deps.IntentLimit = ratelimit.New(intentsPerSenderPerHour, time.Hour)
	}
	if deps.Logger == nil {
		deps.Logger = slog.Default()
	}
	if deps.Store == nil || deps.LWS == nil || deps.Relays == nil || deps.Height == nil {
		return nil, errors.New("watcher: missing dependency")
	}
	s := &Service{cfg: cfg, deps: deps, pubkey: pubkey, log: deps.Logger, startedAt: cfg.Now()}
	switch n := cfg.MaxNewAccountsPerHour; {
	case n == 0:
		s.newAccounts = ratelimit.New(DefaultMaxNewAccountsPerHour, time.Hour)
	case n > 0:
		s.newAccounts = ratelimit.New(n, time.Hour)
	}
	return s, nil
}

const newAccountsKey = "new-accounts"

func (s *Service) Pubkey() string { return s.pubkey }

func (s *Service) Info(ctx context.Context) api.InfoResponse {
	height, err := s.deps.Height.Height(ctx)
	if err != nil {
		s.log.Warn("height unavailable", "err", err.Error())
	}
	relays := s.cfg.Relays
	if len(s.cfg.PublicRelays) > 0 {
		relays = s.cfg.PublicRelays
	}
	return api.InfoResponse{Pubkey: s.pubkey, Relays: relays, Network: s.cfg.Network.String(), Height: height, Version: s.cfg.Version, Protocol: protocol.Version}
}

func badRequest(msg string) error { return &api.HTTPError{Status: 400, Message: msg} }

// Register validates address and view key locally, makes the LWS account
// active and stores the mapping. The view key is forwarded once and never
// kept.
func (s *Service) Register(ctx context.Context, pubkey, address, viewKeyHex string) error {
	s.accountMu.Lock()
	defer s.accountMu.Unlock()
	addr, err := monero.ParseStandardAddress(address)
	if errors.Is(err, monero.ErrNotStandardAddress) {
		return badRequest("address must be a standard (primary) address")
	}
	if err != nil {
		return badRequest("invalid address")
	}
	if addr.Network != s.cfg.Network {
		return badRequest("address network does not match watcher network " + s.cfg.Network.String())
	}
	viewKey, err := hex.DecodeString(viewKeyHex)
	if err != nil || !monero.ViewKeyMatches(viewKey, addr.View) {
		return badRequest("view key does not match address")
	}
	// a new pubkey counts against the global cap; it is checked before LWS
	// is touched and recorded only once the account exists, so failed
	// attempts (e.g. the personal watcher's startup retries) cost nothing
	old, known, err := s.deps.Store.GetAccount(pubkey)
	if err != nil {
		return err
	}
	isNew := !known && s.newAccounts != nil
	if isNew && !s.newAccounts.Allowed(newAccountsKey, timeOf(s.cfg.Now())) {
		s.log.Warn("new accounts cap reached")
		return &api.HTTPError{Status: 429, Message: "too many new accounts, try again later"}
	}
	if err := s.deps.LWS.EnsureAccount(ctx, address, viewKeyHex); err != nil {
		s.log.Error("lws ensure account failed", "err", err.Error())
		return &api.HTTPError{Status: 502, Message: "watcher backend unavailable"}
	}
	if known && old.Address != address {
		// noted before the row changes: if the process stops before the old
		// address is deleted at LWS, the sweep finishes it
		if err := s.deps.Store.AddPendingRetire(old.Address); err != nil {
			return err
		}
	}
	prev, err := s.deps.Store.PutAccount(store.Account{Pubkey: pubkey, Address: address, CreatedAt: s.cfg.Now()})
	if err != nil {
		return err
	}
	if isNew {
		s.newAccounts.Allow(newAccountsKey, timeOf(s.cfg.Now()))
	}
	if prev != nil && prev.Address != address {
		s.retireAddress(ctx, pubkey, prev.Address)
	}
	go s.RefreshRelayList(context.Background(), pubkey)
	return nil
}

// Unregister removes the account, drops the recipient's open intents and
// webhooks and deletes address and view key at LWS when no other account
// uses the address. It is idempotent.
func (s *Service) Unregister(ctx context.Context, pubkey string) error {
	s.accountMu.Lock()
	defer s.accountMu.Unlock()
	acc, ok, err := s.deps.Store.GetAccount(pubkey)
	if err != nil {
		return err
	}
	if !ok {
		return nil
	}
	// noted before the row goes: if the process stops before the address is
	// deleted at LWS, the sweep finishes it
	if err := s.deps.Store.AddPendingRetire(acc.Address); err != nil {
		return err
	}
	if _, _, err := s.deps.Store.DeleteAccount(pubkey); err != nil {
		return err
	}
	s.retireAddress(ctx, pubkey, acc.Address)
	return nil
}

// retireAddress removes the recipient's webhooks and open intents (seen and
// confirmed rows are kept) and then, unless another account still uses the
// address (accounts.address is not unique: one wallet may serve several
// npubs), deletes address and view key at LWS. The caller holds accountMu
// and has noted the address as a pending retire.
func (s *Service) retireAddress(ctx context.Context, pubkey, address string) {
	s.dropRecipientIntents(ctx, pubkey)
	users, err := s.deps.Store.CountAccountsWithAddress(address)
	if err != nil {
		s.log.Error("count address users failed, address left active", "err", err.Error())
		return
	}
	if users > 0 {
		s.forgetPendingRetire(address)
		return
	}
	s.deleteAtLWS(ctx, address)
}

// deleteAtLWS deletes an address that no account uses any more, view key
// included. The address is noted as pending (by Register and Unregister
// before they change the account row, and here once more), so the sweep
// finishes what fails or is interrupted. A backend without the command (upstream
// monero-lws) only gets the address set inactive. It reports whether the
// address needs no further attempt. The caller holds accountMu.
func (s *Service) deleteAtLWS(ctx context.Context, address string) bool {
	if s.noDelete.Load() {
		s.deactivateAtLWS(ctx, address)
		s.forgetPendingRetire(address)
		return true
	}
	if err := s.deps.Store.AddPendingRetire(address); err != nil {
		s.log.Error("note pending retire failed", "err", err.Error())
	}
	err := s.deps.LWS.DeleteAccounts(ctx, []string{address})
	if err == nil {
		s.forgetPendingRetire(address)
		return true
	}
	if errors.Is(err, lws.ErrNoDelete) {
		s.noDelete.Store(true)
		s.log.Warn("monero-lws cannot delete accounts, addresses are only set inactive")
		s.deactivateAtLWS(ctx, address)
		s.forgetPendingRetire(address)
		return true
	}
	s.log.Error("lws delete account failed, retried by the sweep", "err", err.Error())
	s.deactivateAtLWS(ctx, address) // stopgap: at least no more scanning
	return false
}

func (s *Service) deactivateAtLWS(ctx context.Context, address string) {
	if err := s.deps.LWS.ModifyAccountStatus(ctx, "inactive", []string{address}); err != nil {
		s.log.Error("lws deactivate failed", "err", err.Error())
	}
}

func (s *Service) forgetPendingRetire(address string) {
	if err := s.deps.Store.ForgetPendingRetire(address); err != nil {
		s.log.Error("forget pending retire failed", "err", err.Error())
	}
}

// dropRecipientIntents removes the recipient's LWS webhooks and deletes the
// open intents; seen/confirmed rows are kept.
func (s *Service) dropRecipientIntents(ctx context.Context, pubkey string) {
	rows, err := s.deps.Store.IntentsForRecipient(pubkey)
	if err != nil {
		s.log.Error("list intents failed", "err", err.Error())
		return
	}
	for _, row := range rows {
		if row.LWSEventID != "" {
			if err := s.deps.LWS.WebhookDeleteUUID(ctx, []string{row.LWSEventID}); err != nil {
				s.log.Error("lws webhook delete failed", "intent", row.ID, "err", err.Error())
				continue
			}
			if err := s.deps.Store.ClearIntentWebhook(row.ID); err != nil {
				s.log.Error("clear webhook failed", "intent", row.ID, "err", err.Error())
			}
		}
		if row.State == store.StateOpen {
			// conditional (I4): an intent that just got a live receipt is kept
			if _, err := s.deps.Store.DeleteIntentIfOpen(row.ID); err != nil {
				s.log.Error("delete intent failed", "intent", row.ID, "err", err.Error())
			}
		}
	}
}

// RefreshRelayList fetches the recipient's NIP-65 list and caches it. A
// failed fetch (found == false) never overwrites an existing cache entry
// (F3): a transient relay outage must not drop the recipient's relays for
// RelayCacheTTLSeconds. A recipient with no NIP-65 list at all still gets
// an empty cache written once, so it isn't retried on every sweep.
func (s *Service) RefreshRelayList(ctx context.Context, pubkey string) bool {
	ctx, cancel := context.WithTimeout(ctx, 10*time.Second)
	defer cancel()
	urls := append(append([]string{}, s.cfg.RelayListRelays...), s.cfg.Relays...)
	read, write, found := s.deps.Relays.FetchRelayList(ctx, urls, pubkey)
	if !found {
		_, _, readExists, _ := s.deps.Store.GetRelayCache(pubkey + ":read")
		_, _, writeExists, _ := s.deps.Store.GetRelayCache(pubkey + ":write")
		if readExists || writeExists {
			return false
		}
	}
	now := s.cfg.Now()
	if err := s.deps.Store.PutRelayCache(pubkey+":read", read, now); err != nil {
		s.log.Error("relay cache", "err", err.Error())
	}
	if err := s.deps.Store.PutRelayCache(pubkey+":write", write, now); err != nil {
		s.log.Error("relay cache", "err", err.Error())
	}
	return found
}

func (s *Service) cachedRelays(pubkey, kind string) []string {
	relays, _, ok, err := s.deps.Store.GetRelayCache(pubkey + ":" + kind)
	if err != nil || !ok {
		return nil
	}
	return relays
}

func union(base []string, more ...[]string) []string {
	seen := map[string]bool{}
	var out []string
	add := func(u string) {
		if u == "" || seen[u] {
			return
		}
		seen[u] = true
		out = append(out, u)
	}
	for _, u := range base {
		add(u)
	}
	for _, list := range more {
		for _, u := range list {
			add(u)
		}
	}
	return out
}

// publishRelays are the watcher relays plus the recipient's write relays.
func (s *Service) publishRelays(recipient string) []string {
	return union(s.cfg.Relays, s.cachedRelays(recipient, "write"))
}

// SubscriptionRelays are the watcher relays plus every recipient's read relays.
func (s *Service) SubscriptionRelays() []string {
	accounts, err := s.deps.Store.ListAccounts()
	if err != nil {
		s.log.Error("list accounts", "err", err.Error())
		return s.cfg.Relays
	}
	lists := make([][]string, 0, len(accounts))
	for _, a := range accounts {
		lists = append(lists, s.cachedRelays(a.Pubkey, "read"))
	}
	return union(s.cfg.Relays, lists...)
}

// IntentFilter is the relay subscription: kind 9738 since the last seen
// intent minus one hour (or one day back on a fresh database).
func (s *Service) IntentFilter() nostr.Filter {
	since := s.cfg.Now() - 86400
	if v, ok, _ := s.deps.Store.GetMeta(metaLastSeenIntent); ok {
		if ts, err := strconv.ParseInt(v, 10, 64); err == nil {
			since = ts - IntentLookbackSeconds
		}
	}
	ts := nostr.Timestamp(since)
	return nostr.Filter{Kinds: []int{protocol.KindTipIntent}, Since: &ts}
}

func (s *Service) sign(ev *nostr.Event) error { return ev.Sign(s.cfg.SecretKey) }

var _ api.Service = (*Service)(nil)
