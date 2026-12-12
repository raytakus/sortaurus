#!/bin/bash
# Läuft im Emulator-Schritt (emulator.yml). Alle Ergebnisse landen in ergebnis/.
# Ein hängender Test wird nach $ZEITLIMIT Sekunden abgebrochen; dann kommt ein Fehlerbericht mit den Stapeln dazu.
# Kein „adb root“: der Neustart von adbd stört den Emulator-Runner (Abbrüche ohne Meldung).
klasse="$1"
# Gilt für den ganzen Lauf: eine Klasse 15 Minuten, alle zusammen (seit Runde 7 über 15 Minuten) 35 Minuten
if [ -n "$klasse" ]; then ZEITLIMIT=900; else ZEITLIMIT=2100; fi
APP=app.sortaurus              # App-Kennung (seit Runde 10)
PAKET=de.herdenzentrale.cloud   # Kotlin-Paket der Testklassen
mkdir -p ergebnis

adb logcat -c || true
adb shell input keyevent 82 || true
adb shell wm dismiss-keyguard || true
adb shell svc power stayon true || true
# Fehlerfenster anderer Apps („… antwortet nicht“) verdecken sonst die Bildschirmfotos
adb shell settings put global hide_error_dialogs 1 || true
adb shell pm disable-user --user 0 com.google.android.googlesdksetup >/dev/null 2>&1 || true
adb install -r -g app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk

# Netz einschalten: Ohne das hatte der Emulator keine Route („Network is unreachable“) – weder Internet noch 10.0.2.2
adb shell settings put global airplane_mode_on 0 || true
adb shell cmd connectivity airplane-mode disable >/dev/null 2>&1 || true
adb shell svc wifi enable || true
adb shell svc data enable || true
# Das virtuelle WLAN des Emulators („AndroidWifi“, offen) verbindet sich in diesem Abbild nicht von selbst
adb shell cmd -w wifi connect-network AndroidWifi open >/dev/null 2>&1 || true
for i in $(seq 1 45); do adb shell ping -c 1 -W 1 10.0.2.2 >/dev/null 2>&1 && break; sleep 2
  [ "$i" = 15 ] && adb shell cmd -w wifi connect-network AndroidWifi open >/dev/null 2>&1; done
# Netz prüfen: Rechner (10.0.2.2, Testserver) und DNS – landet in ergebnis/netz.txt
adb shell ip route > ergebnis/netz-route.txt 2>&1 || true
adb shell ip addr >> ergebnis/netz-route.txt 2>&1 || true
adb shell dumpsys connectivity | head -60 >> ergebnis/netz-route.txt 2>&1 || true
{ adb shell ping -c 1 -W 3 10.0.2.2; adb shell "echo -e 'GET / HTTP/1.0\r\n\r\n' | toybox nc -w 3 10.0.2.2 8090 | head -1"; adb shell ping -c 1 -W 3 musicbrainz.org; adb shell getprop net.dns1; } > ergebnis/netz.txt 2>&1 || true

# Protokoll fortlaufend mitschreiben – bleibt auch erhalten, wenn ein Test hängt
adb logcat -v time > ergebnis/logcat.txt 2>&1 < /dev/null &
logpid=$!

# Testklassen: „VideoTest,AbspielTest“ → volle Namen
liste=$(echo "$klasse" | tr ',' '\n' | sed '/^$/d; /\./!s/^/'"$PAKET"'./' | paste -sd, -)
if [ -n "$liste" ]; then auswahl=(-e class "$liste"); else auswahl=(); fi

timeout "$ZEITLIMIT" adb shell am instrument -w "${auswahl[@]}" "$APP.test/androidx.test.runner.AndroidJUnitRunner" > ergebnis/instrument.txt 2>&1 < /dev/null
rc=$?
if [ "$rc" = 124 ]; then
  echo "ZEITLIMIT: Test nach $ZEITLIMIT s abgebrochen – Stapel in fehlerbericht.zip" | tee -a ergebnis/instrument.txt
  # Stapel aller Fäden: App ist debugfähig, also per run-as SIGQUIT schicken; der Fehlerbericht enthält die Stapel (ohne root)
  pid=$(adb shell pidof "$APP" | tr -d '\r')
  [ -n "$pid" ] && adb shell run-as "$APP" kill -3 "$pid" || true
  sleep 5
  timeout 240 adb bugreport ergebnis/fehlerbericht.zip >/dev/null 2>&1 || true
fi

sleep 2
kill "$logpid" 2>/dev/null || true
adb pull /data/local/tmp/fotos ergebnis/ >/dev/null 2>&1 || true
cp /tmp/dav.log /tmp/s3.log ergebnis/ 2>/dev/null || true
sudo cp /tmp/smb.log ergebnis/ 2>/dev/null && sudo chmod a+r ergebnis/smb.log 2>/dev/null || true
adb shell dumpsys package com.google.android.webview | grep versionName > ergebnis/webview.txt || true
# Zusammenfassung ins Protokoll – damit das Ergebnis auch sichtbar ist, wenn das Hochladen der Dateien scheitert (Speicher voll)
echo "===== ZUSAMMENFASSUNG ====="
echo "OK-Prüfungen: $(grep CloudTest ergebnis/logcat.txt 2>/dev/null | grep -c ': OK ')"
grep CloudTest ergebnis/logcat.txt 2>/dev/null | grep ': FALSCH ' | sed 's/^.*CloudTest[^:]*: /  /' || true
echo "Letzte Zeile: $(grep CloudTest ergebnis/logcat.txt 2>/dev/null | tail -1 | sed 's/^.*CloudTest[^:]*: //')"
tail -8 ergebnis/instrument.txt 2>/dev/null || true
echo "===== ENDE ====="
exit 0
