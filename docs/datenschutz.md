---
title: Datenschutzerklärung – Sortaurus
---

# Datenschutzerklärung für die App „Sortaurus“

Stand: Dezember 2026

Sortaurus ist eine private, nicht kommerzielle und quelloffene App (GPLv3). Es gibt keine Werbung, keine Statistik,
kein Tracking und **keinen Sortaurus-Server**. Der Herausgeber erhält keine Daten von dir.

Kontakt: **sortaurus@web.de** · Quellcode: https://github.com/raytakus/sortaurus

## 1. Was auf deinem Handy bleibt

- **Zugangsdaten** zu deinen Clouds (Adressen, Benutzernamen, Anmelde-Token, Passwörter): nur auf dem Handy, verschlüsselt
  mit einem Schlüssel aus dem Android-Schlüsselspeicher. Sie werden nur an die jeweilige Cloud geschickt.
- **Einstellungen**, Zwischenspeicher (Vorschaubilder, Musik, Videos), Offline-Kopien.
- **Gesichtserkennung** (Personen in Fotos) und **Dokumentenscanner** rechnen auf dem Handy. Es werden keine Bilder an
  Sortaurus oder an Dritte geschickt (der Scanner gehört zu den Google-Play-Diensten und läuft auf dem Gerät).
- **Absturzberichte** bleiben auf dem Handy. Geteilt werden sie nur, wenn du selbst auf „Bericht teilen“ tippst.

## 2. Deine Clouds

Sortaurus verbindet sich direkt mit den Speichern, die du selbst einrichtest: Seafile, Nextcloud, ownCloud, WebDAV,
Netzlaufwerke (SMB), S3-Speicher, Dropbox, Microsoft OneDrive, Google Drive und freigegebene Ordner auf dem Handy. Dabei gelten die
Datenschutzbestimmungen des jeweiligen Anbieters bzw. deines eigenen Servers. Gemeinsame Angaben der App (Alben,
Bearbeitungen, erkannte Personen, Sammlungen, Playlists, Fortschritt bei Videos) legt Sortaurus als Dateien in einem
Ordner `.sortaurus` **in deiner eigenen Cloud** ab.

Für Google Drive nutzt Sortaurus nur den eingeschränkten Zugriff „drive.file“: Die App sieht ausschließlich den Ordner
„Sortaurus“ und die Dateien, die sie selbst angelegt hat.

## 3. Öffentliche Dienste für Infos

Je nachdem, welche Bereiche du nutzt, fragt die App öffentliche Dienste direkt vom Handy aus. Dabei sieht der Dienst
deine IP-Adresse und die Anfrage:

| Dienst | Wofür | Was übermittelt wird |
|---|---|---|
| The Movie Database (TMDB) | Infos und Bilder zu Filmen und Serien (Bereich Videos → Kino) | Film-/Serientitel und Jahr, aus den Dateinamen gelesen |
| MusicBrainz, Cover Art Archive | Album- und Künstlerinfos, Cover (in den Musik-Einstellungen abschaltbar) | Künstler- und Albumnamen |
| Wikidata / Wikimedia Commons | Künstlerbilder | Kennung des Künstlers |
| LRCLIB | Liedtexte (abschaltbar wie oben) | Titel, Künstler, Album, Dauer |
| Open Library | Bücher in Sammlungen | ISBN oder Buchtitel |
| OpenFreeMap | Kartenbilder (Fotos → Karte) | der angezeigte Kartenausschnitt |
| Photon (komoot) – nur wenn eingeschaltet | genauere Ortsnamen für Fotos | Koordinaten der Fotos |
| YouTube | Trailer (nur beim Antippen) | Kennung des Trailers |

Ortsnamen kommen standardmäßig aus einer Liste in der App (GeoNames) – ohne Anfrage ins Netz.

## 4. Berechtigungen

- **Fotos und Videos** (Medienzugriff): für den Kamera-Upload und die Screenshot-Automatik – nur wenn du sie einschaltest.
- **Standort in Fotos** (Medien-Standort): damit beim Hochladen die Ortsangaben im Foto erhalten bleiben.
- **Benachrichtigungen**: für laufende Vorgänge, Fristen in Sammlungen und neue Impressions.
- **Ordner auf dem Handy**: nur die Ordner, die du über die Android-Auswahl ausdrücklich freigibst („Dieses Handy“).
- **Internet**, **Vordergrunddienste** (Hochladen, Musik, Umrechnen von Videos).

## 5. Deine Rechte

Da beim Herausgeber keine Daten über dich vorliegen, gibt es dort nichts auszukunften oder zu löschen. Was die App auf
dem Handy speichert, löschst du mit dem Entfernen der App oder unter Android → Apps → Sortaurus → Speicher. Daten in
deinen Clouds verwaltest du dort selbst. Für Fragen zu den in Abschnitt 2 und 3 genannten Diensten wende dich bitte an
diese. Du hast das Recht, dich bei einer Datenschutz-Aufsichtsbehörde zu beschweren.

## 6. Ohne Gewähr

Sortaurus wird unentgeltlich und ohne Gewähr bereitgestellt (siehe GPLv3, Abschnitte 15 und 16). Gelöschtes landet, wo
der Anbieter es kann, im Papierkorb; trotzdem gilt: Wichtige Daten bitte zusätzlich sichern.
