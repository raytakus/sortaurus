# Sortaurus

Eine Android-App für alle deine Clouds an einem Ort – kostenlos, ohne Werbung, ohne Tracking, quelloffen (GPLv3).

**Clouds:** Seafile (auch mehrere Konten), Nextcloud, ownCloud, WebDAV, S3-Speicher, Netzlaufwerke (SMB: NAS, FritzBox, Windows), Dropbox, OneDrive, Google Drive
(nur der eigene Ordner „Sortaurus“) und „Dieses Handy“ (freigegebene Ordner auf dem Telefon).

**Bereiche:**
- **Dateien** – durchblättern, ansehen (Bilder, PDF, Text, HTML, Musik, Video), hochladen, kopieren und verschieben auch zwischen Clouds, Favoriten, Angepinntes, Offline
- **Fotos** – Zeitachse, Alben, Orte und Karte, Personen (Gesichtserkennung auf dem Handy), Bearbeiten, Kamera-Upload, Impressions (kleine Filme mit Musik)
- **Musik** – Alben, Künstler, Playlists, Liedtexte, Offline
- **Videos** – Kino (Filme und Serien mit Infos von TMDB) und Erinnerungen (eigene Videos), Weiterschauen, alte DivX/XviD-Filme
- **Sammlungen** – Rezepte, Bücher, Verträge, Screenshots oder eigene Sammlungen mit Feldern, Kategorien und Erinnerungen

Alles Gemeinsame (Alben, Bearbeitungen, Personen, Sammlungen, Playlists) liegt als Dateien in deiner eigenen Cloud
(`.sortaurus`-Ordner) – es gibt keinen Sortaurus-Server.

## Datenschutz

Sortaurus sammelt nichts. Die App spricht nur mit den Clouds, die du verbindest, und – je nach Bereich – mit einigen
öffentlichen Diensten für Infos (TMDB, MusicBrainz, Wikimedia, LRCLIB, Open Library, OpenFreeMap, wahlweise Photon).
Details: [Datenschutzerklärung](docs/datenschutz.md).

## Bauen

Gebaut wird mit GitHub Actions (`.github/workflows/apk.yml`): APK und App-Bundle (AAB), signiert mit dem Schlüssel aus den
Secrets `CLOUD_KEYSTORE_B64` und `CLOUD_KEYSTORE_PASSWORD`. Ohne Schlüssel lässt sich lokal die Debug-Fassung bauen:

```
gradle :app:assembleDebug
```

Optionale Kennungen beim Bauen (Umgebungsvariablen): `TMDB_SCHLUESSEL`, `DROPBOX_APP_KEY`, `MICROSOFT_CLIENT_ID`,
`GOOGLE_DRIVE=1`. Fehlt eine, ist der jeweilige Dienst in der App ausgegraut.

Emulator-Tests: `.github/workflows/emulator.yml` (eigene Testserver für WebDAV, Nextcloud und S3 im Lauf).
FFmpeg-Erweiterung (MPEG-4-Decoder, LGPL 2.1): `.github/workflows/ffmpeg.yml`, Quelle in `werkzeuge/ffmpeg-video`.

## Lizenz

Sortaurus steht unter der GNU General Public License v3 (siehe `LICENSE`). Fremde Bestandteile und ihre Lizenzen
stehen in der App unter Konto → „Über Sortaurus“.

Kontakt: sortaurus@web.de
