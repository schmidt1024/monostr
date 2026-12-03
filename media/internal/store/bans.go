package store

import "database/sql"

// BanHash forbids a picture for good. The caller deletes the blob itself.
func (s *Store) BanHash(sha256, note string, now int64) error {
	_, err := s.db.Exec(`INSERT INTO banned_hashes(sha256, at, note) VALUES(?,?,?)
		ON CONFLICT(sha256) DO UPDATE SET note = excluded.note`, sha256, now, note)
	return err
}

func (s *Store) UnbanHash(sha256 string) (was bool, err error) {
	res, err := s.db.Exec(`DELETE FROM banned_hashes WHERE sha256 = ?`, sha256)
	if err != nil {
		return false, err
	}
	n, _ := res.RowsAffected()
	return n > 0, nil
}

func (s *Store) HashBanned(sha256 string) (bool, error) {
	var n int
	err := s.db.QueryRow(`SELECT COUNT(*) FROM banned_hashes WHERE sha256 = ?`, sha256).Scan(&n)
	return n > 0, err
}

// BanPubkey forbids further uploads by the pubkey.
func (s *Store) BanPubkey(pubkey, note string, now int64) error {
	_, err := s.db.Exec(`INSERT INTO banned_pubkeys(pubkey, at, note) VALUES(?,?,?)
		ON CONFLICT(pubkey) DO UPDATE SET note = excluded.note`, pubkey, now, note)
	return err
}

// UnbanPubkey lifts a ban. The strikes before now no longer count and a
// notice of the ban that still waits is dropped, so the account starts
// afresh; was is false, with nothing changed, when there was no ban.
func (s *Store) UnbanPubkey(pubkey string, now int64) (was bool, err error) {
	err = s.tx(func(tx *sql.Tx) error {
		res, err := tx.Exec(`DELETE FROM banned_pubkeys WHERE pubkey = ?`, pubkey)
		if err != nil {
			return err
		}
		if n, _ := res.RowsAffected(); n == 0 {
			return nil
		}
		was = true
		if _, err := tx.Exec(`INSERT INTO strike_resets(pubkey, at) VALUES(?,?)
			ON CONFLICT(pubkey) DO UPDATE SET at = excluded.at`, pubkey, now); err != nil {
			return err
		}
		_, err = tx.Exec(`DELETE FROM ban_notices WHERE pubkey = ?`, pubkey)
		return err
	})
	if err != nil {
		was = false
	}
	return was, err
}

func (s *Store) PubkeyBanned(pubkey string) (bool, error) {
	var n int
	err := s.db.QueryRow(`SELECT COUNT(*) FROM banned_pubkeys WHERE pubkey = ?`, pubkey).Scan(&n)
	return n > 0, err
}

// PubkeyBan is one banned account.
type PubkeyBan struct {
	Pubkey, Note string
	At           int64
}

// BannedPubkeys lists the banned accounts, newest first.
func (s *Store) BannedPubkeys() ([]PubkeyBan, error) {
	rows, err := s.db.Query(`SELECT pubkey, note, at FROM banned_pubkeys ORDER BY at DESC, pubkey`)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	var out []PubkeyBan
	for rows.Next() {
		var b PubkeyBan
		if err := rows.Scan(&b.Pubkey, &b.Note, &b.At); err != nil {
			return nil, err
		}
		out = append(out, b)
	}
	return out, rows.Err()
}
