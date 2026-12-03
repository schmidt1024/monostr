# media.monostr.com

> Öffentliches Repository: `deploy.sh` und `ops/` (Hosts, Cron, Backups) bleiben im privaten Repository. Ein eigenes Deployment braucht nur die `compose.yml` hier, eine `.env` und `docker compose up -d` auf dem Host.


Bild-Hoster für Monostr: ein Blossom-Server (Go) mit NSFW-Prüfung (Python-Container `nsfw`)
hinter Caddy auf einem eigenen Hetzner-VPS (media.monostr.com). Die Bilder
liegen im Bucket `monostr-media` (Hetzner Object Storage, hel1, privat), der Server reicht sie
durch. Design: `docs/superpowers/specs/2026-10-02-plan-10e-media-upload-design.md`.

## Was der Server tut

| Methode und Pfad | Auth | Zweck |
|---|---|---|
| `GET`, `HEAD /<sha256>[.ext]` | nein | Bild ausliefern |
| `PUT /upload` | kind 24242, `t=upload` | Bild hochladen (roh, kein Formular) |
| `HEAD /upload` | kind 24242, `t=upload` | Vorabprüfung ohne Daten |
| `DELETE /<sha256>` | kind 24242, `t=delete` | eigenen Besitz entfernen |
| `GET /` | nein | Regeln, Limits, Meldeadresse |
| `GET /healthz` | nein | prüft Datenbank, Bucket und `nsfw` |

Angenommen werden JPEG, PNG, WebP und GIF bis 10 MB und MP4-Videos bis 50 MiB (H.264, Ton AAC oder keiner,
höchstens 125 s, kürzere Seite höchstens 720 px; Spec `docs/superpowers/specs/2026-10-27-video-upload-design.md`).
Ein Video landet beim Upload in `/data/tmp` (nie im Arbeitsspeicher) und ist danach auf jedem Weg wieder weg.
Jede Ablehnung trägt `X-Reason` (Text) und
`X-Monostr-Reason` (festes Kürzel: `auth`, `banned`, `banned-content`, `nsfw`, `hash-mismatch`,
`length`, `too-large`, `quota`, `type`, `rate`, `unavailable`, `not-found`, `bad-request`, `internal`,
`video-rate`, `video-too-long`, `video-format`, `video-too-large`).

Der Server speichert keine IP-Adressen: das Limit pro Adresse zählt nur im Arbeitsspeicher,
das Log nennt Methode, Pfad, Status und Dauer, Caddy schreibt weder ein Zugriffsprotokoll noch das
Fehlerprotokoll der Handler (dort stünde bei einem Ausfall die Adresse des Clients). Das Compose-Netz
hat IPv6, damit Caddy auch bei IPv6-Clients die echte Adresse sieht und nicht alle unter einer zählen.

## Erstinstallation (einmalig, als root auf dem Host)

1. `apt-get install -y docker.io docker-compose-v2 docker-buildx`; `/etc/docker/daemon.json` mit
   `{"log-driver":"json-file","log-opts":{"max-size":"50m","max-file":"5"}}`, dann `systemctl restart docker`.
2. Swap 2 GB: `fallocate -l 2G /swapfile && chmod 600 /swapfile && mkswap /swapfile && swapon /swapfile`,
   `/swapfile none swap sw 0 0` in `/etc/fstab`, `vm.swappiness=10` in `/etc/sysctl.d/90-monostr.conf`.
3. Firewall: `ufw allow OpenSSH && ufw allow 80/tcp && ufw allow 443/tcp && ufw --force enable`.
4. `/opt/monostr/media/.env` (Modus 600) mit `S3_ENDPOINT`, `S3_REGION`, `S3_BUCKET`, `S3_ACCESS_KEY`,
   `S3_SECRET_KEY`. Die Datei liegt nur auf dem Host; `deploy.sh` überträgt und löscht sie nie.
5. Lokal `./deploy.sh check`, dann `./deploy.sh up`. Der erste Bau lädt das Modell (22 MB) und die
   Python-Pakete; Caddy holt das Zertifikat, sobald `media.monostr.com` auf den Host zeigt.
6. Cron: `cp ops/media.cron /etc/cron.d/monostr-media`, `mkdir -p /var/backups/monostr-media && chmod 700 /var/backups/monostr-media`.

## Updates

`./deploy.sh up` (rsync, `docker compose build`, `up -d`, Neustart von Caddy). Die Version in
`GET /healthz` ist `git describe` zum Zeitpunkt des Deploys: vor einem Release erst taggen.
Image-Digest von Caddy im `compose.yml` ändern, dann deployen. Kein Watchtower.

## Konfiguration

Alles in `compose.yml` unter `media.environment`, ausser dem S3-Zugang, `MEDIA_REVIEW_NPUB`, `MEDIA_NOSTR_NSEC` und `MEDIA_TRUSTED_PUBKEYS` (`.env`):

| Variable | Standard | Bedeutung |
|---|---|---|
| `MEDIA_MAX_BYTES` | 10485760 | größtes Bild |
| `MEDIA_MAX_VIDEO_BYTES` | 52428800 | größtes Video |
| `MEDIA_MAX_VIDEO_SECONDS` | 125 | längstes Video in Sekunden (höchstens 900) |
| `MEDIA_TRUSTED_PUBKEYS` | – | vertrauenswürdige Pubkeys (64 Zeichen Hex, kommagetrennt), nur in `.env`; sie bekommen die vier `MEDIA_TRUSTED_*`-Werte statt der Video-Werte oben und des Kontingents |
| `MEDIA_TRUSTED_MAX_VIDEO_BYTES` | 314572800 | größtes Video eines vertrauenswürdigen Pubkeys (höchstens 314572800) |
| `MEDIA_TRUSTED_MAX_VIDEO_SECONDS` | 900 | längstes Video eines vertrauenswürdigen Pubkeys in Sekunden (höchstens 900) |
| `MEDIA_TRUSTED_VIDEOS_PER_DAY` | 20 | Videos pro UTC-Tag und vertrauenswürdigem Pubkey |
| `MEDIA_TRUSTED_QUOTA_BYTES` | 21474836480 | Kontingent eines vertrauenswürdigen Pubkeys |
| `MEDIA_PUBKEY_VIDEOS_PER_DAY` | 5 | Videos pro Pubkey und UTC-Tag (zählen auch bei den Uploads mit) |
| `MEDIA_STORAGE_ALERT_BYTES` | 200000000000 | übersteigt der gesamte Speicher diesen Wert, bekommt der Betreiber einmal eine DM (erst nach einem Absinken wieder); braucht `MEDIA_REVIEW_NPUB` |
| `MEDIA_PUBKEY_UPLOADS_PER_DAY` | 50 | Uploads pro Pubkey und UTC-Tag (gespeicherte und als NSFW abgelehnte) |
| `MEDIA_PUBKEY_QUOTA_BYTES` | 2147483648 | Kontingent pro Pubkey (Bilder und Videos) |
| `MEDIA_IP_UPLOADS_PER_DAY` | 100 | Uploads pro Adresse und UTC-Tag (IPv6 pro /64), nur im Arbeitsspeicher |
| `MEDIA_GLOBAL_BYTES_PER_DAY` | 21474836480 | neu gespeicherte Bytes pro UTC-Tag insgesamt (Kostenbremse) |
| `MEDIA_MAX_UPLOADS_IN_FLIGHT` | 16 | Uploads, die gleichzeitig bearbeitet werden (jeder hält sein Bild im Speicher); darüber `503` mit `Retry-After`. Pro Adresse höchstens 4 zugleich |
| `MEDIA_NSFW_THRESHOLD` | 0.60 | ab diesem Wert ist ein Bild ein Prüffall (ohne `MEDIA_REVIEW_NPUB`: wird es abgelehnt) |
| `MEDIA_NSFW_REJECT` | 0.85 | ab diesem Wert wird ein Bild abgelehnt; dazwischen wird es gespeichert und dem Betreiber gemeldet |
| `MEDIA_REVIEW_NPUB` | – | npub des Betreibers, an den die Meldungen gehen und dessen «weg» zählt (`.env`). Fehlt sie, gibt es keinen Graubereich und der Server warnt beim Start |
| `MEDIA_NOSTR_NSEC` | – | eigener Schlüssel des Servers für die Meldungen, nur in `.env`; Pflicht mit `MEDIA_REVIEW_NPUB` |
| `MEDIA_NOSTR_RELAYS` | `wss://relay.monostr.com` | eigene Relays des Servers für DMs (kommagetrennte `wss://`-URLs) |
| `MEDIA_REVIEW_DMS_PER_DAY` | 20 | einzelne Meldungen pro UTC-Tag; weitere Prüffälle kommen gesammelt, höchstens einmal pro Stunde |
| `MEDIA_STRIKES` | 2 | so viele Strikes sperren ein Konto automatisch; 0 schaltet die Regel ab |
| `MEDIA_STRIKE_DAYS` | 7 | Zeitraum in Tagen, in dem Strikes zählen |
| `MEDIA_PROBATION_UPLOADS` | 5 | gespeicherte Uploads, bis ein Konto nicht mehr neu ist; 0 schaltet die Probezeit ab |
| `MEDIA_PROBATION_DAYS` | 3 | Tage seit dem ersten Upload, bis ein Konto nicht mehr neu ist |
| `MEDIA_PROBATION_THRESHOLD` | 0.40 | ab diesem Wert ist ein Bild eines neuen Kontos ein Prüffall (höchstens `MEDIA_NSFW_THRESHOLD`; ohne `MEDIA_REVIEW_NPUB` wirkungslos) |
| `MEDIA_PROBATION_UPLOADS_PER_DAY` | 10 | Uploads pro UTC-Tag für ein neues Konto |
| `MEDIA_CONTACT_NPUB` | Projekt-npub | Meldeadresse auf der Startseite |

Nach einer Änderung `./deploy.sh up`.

## Limits-Endpunkt

`GET /limits` (auch `HEAD`) nennt dem angemeldeten Konto seine eigenen Grenzen, damit die App sie nicht fest verdrahten muss. Auth: Blossom-Event Kind 24242 mit genau einem `t`-Tag `limits`, `expiration` in der Zukunft und einem `server`-Tag mit dem Host dieses Servers (Pflicht, kein `x`-Tag nötig). Upload- und Delete-Tokens oder Tokens für andere Server werden mit 401 `auth` abgewiesen.

```json
{"max_video_seconds":125,"max_video_bytes":52428800,"videos_per_day":5,"quota_bytes":2147483648,"used_bytes":0}
```

Die Antwort gilt nur für den Aufrufer (Standard- oder Trusted-Werte, `used_bytes` = belegter Speicher) und trägt `Cache-Control: no-store`. Die Whitelist ist nicht abfragbar: niemand erfährt die Grenzen eines anderen Kontos, und der Server loggt dazu keinen Pubkey.

## Betrieb

- Prüfen: `curl -s https://media.monostr.com/healthz`, `docker compose ps`, `docker compose logs --tail 50 media`.
- Admin-Befehle (auf dem Host, in `/opt/monostr/media`): `docker compose exec media /monostr-media admin <Befehl>`
  - `delete <sha256>` – Bild und alle Besitzer entfernen.
  - `ban-hash <sha256> [Notiz]` – entfernen und dauerhaft sperren. `unban-hash <sha256>`.
  - `ban-pubkey <npub|hex> [--purge] [Notiz]` – keine Uploads mehr; `--purge` entfernt seine Bilder,
    soweit kein anderer sie besitzt. `unban-pubkey <npub|hex>`.
  - `bans` – gesperrte Konten, neueste zuerst: Zeit, Pubkey, Notiz (`auto: N strikes` = von der Strike-Regel).
  - `log <npub|hex> [n]` – die letzten Uploads und Ablehnungen eines Pubkeys.
  - `stats` – Anzahl, Belegung, Zahlen des Tages, größte Uploader, offene Prüffälle (`open reviews`).
  - `near <wert> [n]` – angenommene Bilder mit einem NSFW-Wert zwischen `<wert>` und der Schwelle
    (`MEDIA_NSFW_THRESHOLD`). Prüffälle zeigt `review`.
  - `review [--all] [n]` – Prüffälle, neueste zuerst: Code, Wert, Meldung (`sent`, `pending`, `summary`),
    Zeit, Adresse, Pubkey. Der Rückweg, wenn DMs nicht ankommen. `--all` zeigt auch geschlossene Fälle mit
    Ergebnis (`weg`, `removed`).
  - `gc` – Objekte im Bucket ohne Datenbankzeile entfernen (älter als eine Stunde; läuft sonntags per Cron)
    und gemerkte Nachrichten-IDs nach 30 Tagen vergessen.
- Eine Meldung bearbeiten: Adresse des Bildes ansehen, `ban-hash <sha256> <Notiz>`; bei Wiederholung
  `log <npub>` und `ban-pubkey <npub> --purge`.
- Graubereich (Spec `docs/superpowers/specs/2026-10-22-media-nsfw-review-design.md`): Bilder mit einem Wert
  von `MEDIA_NSFW_THRESHOLD` bis unter `MEDIA_NSFW_REJECT` werden gespeichert; der Uploader merkt nichts.
  Der Server schickt dem Betreiber eine DM (NIP-17) mit Adresse und Code, nach 20 am Tag höchstens stündlich
  eine Sammelmeldung. Antwort `weg` (das jüngste Bild mit eigener Meldung) oder `weg <code>`: Bild gelöscht und der Hash
  gesperrt. Ohne Antwort bleibt es stehen. Einrichten: Schlüssel mit `nak key generate` erzeugen,
  `MEDIA_NOSTR_NSEC` (der nsec) und `MEDIA_REVIEW_NPUB` (die persönliche npub des Betreibers) in `.env` auf
  dem Host, `./deploy.sh up`. Der Server schreibt seine npub beim Start ins Log (`server_npub`) und
  veröffentlicht sein Profil und seine DM-Relays selbst. Probe: ein Bild im Graubereich hochladen, DM
  abwarten, `weg` antworten, dasselbe Bild erneut hochladen (abgelehnt).
- Strikes und Probezeit (Spec `docs/superpowers/specs/2026-11-29-media-strikes-probation-design.md`):
  Ein Strike ist ein abgelehnter Upload (pro Hash einmal) oder ein «weg» des Betreibers. Mit `MEDIA_STRIKES`
  Strikes in `MEDIA_STRIKE_DAYS` Tagen sperrt der Server das Konto selbst (Notiz `auto: N strikes`), macht
  jedes Bild, das das Konto selbst gespeichert hat, zum Prüffall und schickt dem Betreiber eine DM. Bilder,
  die das Konto nur von anderen übernommen hat (gleiche Bytes nochmals hochgeladen), bleiben unberührt.
  Alles löschen: `ban-pubkey <npub> --purge`. Aufheben: `unban-pubkey <npub>`; die alten Strikes zählen
  danach nicht mehr. Ein neues Konto (weniger als `MEDIA_PROBATION_UPLOADS` gespeicherte Uploads, erster
  Upload jünger als `MEDIA_PROBATION_DAYS` Tage oder ein Strike im Zeitraum) wird schon ab
  `MEDIA_PROBATION_THRESHOLD` zum Prüffall und darf `MEDIA_PROBATION_UPLOADS_PER_DAY` Uploads am Tag; der
  Uploader merkt davon nur das Tageslimit. Konten in `MEDIA_TRUSTED_PUBKEYS` sind von beidem ausgenommen.
  Zehn Sperren pro UTC-Tag melden sich einzeln, weitere gesammelt und höchstens stündlich (`bans` zeigt alle).
  Ein Upload, der beim Sperren noch läuft, wird nicht mehr gespeichert.
- Schwelle prüfen: nach den ersten Wochen `near 0.40` ansehen. Stehen dort nur harmlose Bilder (Diagramme,
  Comics, einfarbige Flächen), passt die Schwelle; stehen dort bedenkliche, Schwelle senken.

## NSFW-Prüfung

Container `nsfw` (`nsfw/server.py`): `POST /classify` mit den Bild-Bytes antwortet
`{"score": 0..1, "frames": n}`. Modell: Marqo `nsfw-image-detection-384` (Apache-2.0) als ONNX-Export
`ICIJ/nsfw-image-detection-384-onnx`, Revision und SHA-256 in `nsfw/fetch_model.py` bzw. `nsfw/server.py`
festgenagelt. Bei animierten GIF und WebP zählt der höchste Wert von bis zu acht verteilten Einzelbildern.
Ein Bild mit Transparenz wird auf weißem und auf schwarzem Grund bewertet. Der Container bewertet ein Bild zur Zeit;
eine Animation, deren Einzelbilder mal Fläche 250 Millionen Pixel übersteigen, lehnt schon der Server ab (`413 too-large`),
der Container ein zweites Mal. Antwortet der Container nicht, nimmt der Server nichts an (503); ein fehlgeschlagener
Prüfversuch zählt für die Adresse, nicht für den Pubkey.

Videos: `POST /video` mit der MP4. Der Container liest die Datei nur als MP4/MOV (keine Formaterkennung, nur das
Dateiprotokoll, keine externen Verweise, vorher die `ftyp`-Box), verlangt genau eine Videospur, liest die Dauer aus
den Paketen (höchstens 7500) und bewertet ein Einzelbild je 10 s (mindestens 3, höchstens 12); der höchste Wert zählt,
ein Einzelbild, das sich nicht ziehen lässt, lässt die Prüfung scheitern. Zwei Videos zugleich, 120 s für alles.
Der Container hängt nur am internen Netz `scorer` und erreicht nichts ausserhalb.

Die Schwelle und wie sie gemessen wurde: `nsfw/CALIBRATION.md`. Neu messen:

```
cd media/nsfw
python3 -m venv .venv && .venv/bin/pip install -r requirements.txt
.venv/bin/python fetch_model.py marqo-nsfw-384.onnx
.venv/bin/python fetch_calibration.py calib
NSFW_MODEL=marqo-nsfw-384.onnx .venv/bin/python calibrate.py calib scores.csv
```

Tests des Containers (ffmpeg und ffprobe im `PATH`): `NSFW_MODEL=marqo-nsfw-384.onnx .venv/bin/python -m unittest -v test_server test_hardening test_video`.

## Backups

- `ops/media.cron`: 03:30 Online-Backup von `media.db` nach `/var/backups/monostr-media` (7 Generationen),
  03:45 Kopie auf den Relay-VPS, sonntags 04:15 `admin gc`.
- Auf dem Relay-VPS (relay.monostr.com) nimmt der Systemuser `mediabackup` die Kopie entgegen: Home `/srv/backup-media`,
  Ziel `/srv/backup-media/data`, `~/.ssh/authorized_keys` mit
  `command="/usr/bin/rrsync -wo /srv/backup-media/data",restrict <media-key>` – der Media-Host kann nur dorthin
  schreiben, nichts lesen. Der Schlüssel liegt auf dem Media-Host in `/root/.ssh/monostr-backup`.
- Der Bucket selbst hat kein Backup: geht er verloren, sind alle Bilder weg (für die Beta hingenommen,
  Spec Abschnitt 7). Die S3-Schlüssel werden nicht mitkopiert; sie lassen sich in der Hetzner-Console neu erzeugen.

## Tests

`go test ./...` in `media/`. Zwei Tests laufen nur mit einer Gegenstelle:

- `NSFW_URL=http://127.0.0.1:8081 go test ./internal/classify/ -run Running -v` gegen einen laufenden Container `nsfw`.
- `S3_TEST_ENDPOINT=… S3_TEST_REGION=… S3_TEST_BUCKET=… S3_TEST_ACCESS_KEY=… S3_TEST_SECRET_KEY=… go test ./internal/storage/ -run RealBucket -v`
  gegen einen echten Bucket (legt ein Objekt `selftest-…` an und löscht es wieder).
