package store

import (
	"database/sql"
	"fmt"
)

// A strike of an account is an upload the classifier refused, counted once
// per hash, or a review case of the account that the operator closed with
// «weg» (spec 2026-11-29 strikes and probation). Lifting a ban forgets the
// strikes before it: strike_resets holds that time.

type queryRower interface {
	QueryRow(query string, args ...any) *sql.Row
}

func countStrikes(q queryRower, pubkey string, since int64) (int, error) {
	var n int
	err := q.QueryRow(`WITH r(at) AS (SELECT COALESCE((SELECT at FROM strike_resets WHERE pubkey = ?1), -1))
		SELECT (SELECT COUNT(DISTINCT sha256) FROM uploads, r
		         WHERE pubkey = ?1 AND outcome = ?3 AND uploads.at >= ?2 AND uploads.at > r.at)
		     + (SELECT COUNT(*) FROM review, r
		         WHERE pubkey = ?1 AND outcome = ?4 AND closed >= ?2 AND closed > r.at)`,
		pubkey, since, OutcomeNSFW, ClosedWeg).Scan(&n)
	return n, err
}

// Strikes counts the account's strikes at or after since.
func (s *Store) Strikes(pubkey string, since int64) (int, error) {
	return countStrikes(s.db, pubkey, since)
}

// StrikeOut bans the account when it has need or more strikes at or after
// since. In one transaction it writes the ban, opens a review case for every
// picture the account stored itself and still owns that has none (already
// marked as reported: the ban notice names their number) and queues that
// notice. A picture the account only took over by uploading somebody else's
// bytes again is left alone: under the banned account's name a «weg» would
// delete it for the one who posted it. banned is false,
// with nothing written, when need is 0 or less, when the strikes do not
// reach it, or when the account is banned already.
func (s *Store) StrikeOut(pubkey string, need int, since, now int64) (banned bool, err error) {
	if need <= 0 {
		return false, nil
	}
	err = s.tx(func(tx *sql.Tx) error {
		n, err := countStrikes(tx, pubkey, since)
		if err != nil || n < need {
			return err
		}
		res, err := tx.Exec(`INSERT OR IGNORE INTO banned_pubkeys(pubkey, at, note) VALUES(?,?,?)`,
			pubkey, now, fmt.Sprintf("auto: %d strikes", n))
		if err != nil {
			return err
		}
		if added, _ := res.RowsAffected(); added == 0 {
			return nil
		}
		res, err = tx.Exec(`INSERT INTO review(sha256, score, pubkey, type, at, delivery, notified)
			SELECT o.sha256,
			       (SELECT u.score FROM uploads u WHERE u.pubkey = o.pubkey AND u.sha256 = o.sha256
			         AND u.outcome IN (?4, ?5) ORDER BY u.id DESC LIMIT 1),
			       o.pubkey, b.type, ?2, ?3, ?2
			FROM owners o JOIN blobs b ON b.sha256 = o.sha256
			WHERE o.pubkey = ?1
			  AND EXISTS (SELECT 1 FROM uploads u WHERE u.pubkey = o.pubkey AND u.sha256 = o.sha256 AND u.outcome IN (?4, ?5))
			  AND NOT EXISTS (SELECT 1 FROM review r WHERE r.sha256 = o.sha256 AND r.closed = 0)`,
			pubkey, now, DeliverySummary, OutcomeStored, OutcomeReview)
		if err != nil {
			return err
		}
		pictures, _ := res.RowsAffected()
		if _, err := tx.Exec(`INSERT OR REPLACE INTO ban_notices(pubkey, at, strikes, pictures) VALUES(?,?,?,?)`,
			pubkey, now, n, pictures); err != nil {
			return err
		}
		banned = true
		return nil
	})
	if err != nil {
		banned = false
	}
	return banned, err
}

// BanNotice is an automatic ban the operator has not heard of yet.
type BanNotice struct {
	Pubkey   string
	Strikes  int
	Pictures int // stored pictures that became review cases with the ban
	At       int64
}

// BanNotices returns the notices still to be sent, oldest first.
func (s *Store) BanNotices() ([]BanNotice, error) {
	rows, err := s.db.Query(`SELECT pubkey, strikes, pictures, at FROM ban_notices ORDER BY at, pubkey`)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	var out []BanNotice
	for rows.Next() {
		var n BanNotice
		if err := rows.Scan(&n.Pubkey, &n.Strikes, &n.Pictures, &n.At); err != nil {
			return nil, err
		}
		out = append(out, n)
	}
	return out, rows.Err()
}

// BanNoticeSent records that the operator was told.
func (s *Store) BanNoticeSent(pubkey string) error {
	_, err := s.db.Exec(`DELETE FROM ban_notices WHERE pubkey = ?`, pubkey)
	return err
}

// Probation reports whether the account is still new: it is off probation
// only with minStored or more stored uploads, a first upload (of any
// outcome) at or before firstBefore, and no strike at or after strikesSince.
func (s *Store) Probation(pubkey string, minStored int, firstBefore, strikesSince int64) (bool, error) {
	var stored int
	var first sql.NullInt64
	if err := s.db.QueryRow(`SELECT COALESCE(SUM(outcome = ?), 0), MIN(at) FROM uploads WHERE pubkey = ?`,
		OutcomeStored, pubkey).Scan(&stored, &first); err != nil {
		return true, err
	}
	if stored < minStored || !first.Valid || first.Int64 > firstBefore {
		return true, nil
	}
	n, err := countStrikes(s.db, pubkey, strikesSince)
	return err != nil || n > 0, err
}
