#!/usr/bin/env python3
"""Ortsliste für Sortaurus aus GeoNames (CC BY 4.0) bauen – Ortsnamen ohne Internet.

Aufruf:  python3 -I werkzeuge/orte.py <ordner mit cities500.zip und alternateNamesV2.zip> app/src/main/assets/orte.bin
Quelle:  https://download.geonames.org/export/dump/  (cities500.zip, alternateNamesV2.zip)

Aufbau von orte.bin (alles big-endian):
  "ORTE" · int Version (2) · int n
  int[64801] Anfang jeder 1°-Zelle (Zelle = (floor(Breite)+90)·360 + floor(Länge)+180), die Orte liegen nach Zellen sortiert
  int[n] Breite ×100000 · int[n] Länge ×100000
  byte[n] Größe (Wurzel der Einwohnerzahl / 10, höchstens 255) · int[n+1] Anfang des Namens · UTF-8-Namen hintereinander
Ortsteile (PPLX), historische und verlassene Orte fehlen. Deutsche Namen: in DE/AT/CH immer, wenn GeoNames einen kennt
(dort steht sonst oft der englische, „Munich“); im Ausland bevorzugte deutsche Namen und bei Städten ab 40 000 Einwohnern.
Langformen ersetzen nie den kurzen Namen („Freiburg“ bleibt, nicht „Freiburg im Breisgau“).
"""
import io
import math
import struct
import sys
import zipfile

ohne = {"PPLX", "PPLH", "PPLQ", "PPLW", "PPLCH"}
deutschsprachig = {"DE", "AT", "CH", "LI"}

quelle, ziel = sys.argv[1], sys.argv[2]

orte = {}   # geonameid -> [breite, laenge, groesse, name, land]
with zipfile.ZipFile(f"{quelle}/cities500.zip") as z:
    with io.TextIOWrapper(z.open("cities500.txt"), encoding="utf-8") as f:
        for zeile in f:
            t = zeile.rstrip("\n").split("\t")
            if t[6] != "P" or t[7] in ohne:
                continue
            einwohner = int(t[14] or 0)
            orte[t[0]] = [float(t[4]), float(t[5]), min(255, int(math.sqrt(einwohner) / 10)), t[1], t[8]]
print(f"Orte: {len(orte)}", file=sys.stderr)

# Deutsche Namen für Orte außerhalb des deutschen Sprachraums (Firenze → Florenz)
deutsch = {}
with zipfile.ZipFile(f"{quelle}/alternateNamesV2.zip") as z:
    with io.TextIOWrapper(z.open("alternateNamesV2.txt"), encoding="utf-8") as f:
        for zeile in f:
            t = zeile.split("\t")
            if len(t) < 8 or t[2] != "de" or t[1] not in orte:
                continue
            bevorzugt, kurz, umgangssprachlich, historisch = t[4] == "1", t[5] == "1", t[6] == "1", t[7] == "1"
            if umgangssprachlich or historisch:
                continue
            rang = 3 if bevorzugt else 2 if kurz else 1
            if rang > deutsch.get(t[1], (0, ""))[0]:
                deutsch[t[1]] = (rang, t[3])
# Bevorzugte deutsche Namen immer; sonst nur bei Städten ab 40 000 Einwohnern (Florenz, Mailand, Lissabon) –
# bei kleinen Orten sind deutsche Namen oft alte, heute ungebräuchliche Bezeichnungen
def langform(a, b):
    """Ist der längere Name nur der kürzere mit Zusatz („Freiburg im Breisgau“)? „Prague“/„Prag“ ist keine Langform."""
    kurz, lang = sorted((a.lower(), b.lower()), key=len)
    if kurz not in lang:
        return False
    rest = lang.replace(kurz, "", 1)
    return any(z in rest for z in " ()/-.,")


ersetzt = 0
for gid, o in orte.items():
    if gid not in deutsch:
        continue
    rang, name = deutsch[gid]
    # nur echte andere Namen (Munich → München), keine Langformen („Freiburg“ → „Freiburg im Breisgau“, „Bezirk Hamburg-Nord“)
    if langform(name, o[3]):
        continue
    if o[4] in deutschsprachig or rang == 3 or o[2] >= 20:   # 20 ≈ Wurzel(40 000)/10
        o[3] = name
        ersetzt += 1
print(f"Deutsche Namen: {ersetzt}", file=sys.stderr)

def zelle(o):
    return (min(179, math.floor(o[0]) + 90)) * 360 + (math.floor(o[1]) + 180) % 360

liste = sorted(orte.values(), key=lambda o: (zelle(o), o[0]))
n = len(liste)
zellen = [0] * 64801
for o in liste:
    zellen[zelle(o) + 1] += 1
for i in range(1, 64801):
    zellen[i] += zellen[i - 1]
namen = bytearray()
anfang = []
for o in liste:
    anfang.append(len(namen))
    namen += o[3].encode("utf-8")
anfang.append(len(namen))

with open(ziel, "wb") as aus:
    aus.write(b"ORTE" + struct.pack(">ii", 2, n))
    aus.write(struct.pack(">64801i", *zellen))
    aus.write(struct.pack(f">{n}i", *(round(o[0] * 100000) for o in liste)))
    aus.write(struct.pack(f">{n}i", *(round(o[1] * 100000) for o in liste)))
    aus.write(bytes(o[2] for o in liste))
    aus.write(struct.pack(f">{n + 1}i", *anfang))
    aus.write(namen)
print(f"Geschrieben: {ziel} ({n} Orte)", file=sys.stderr)

# Stichproben
for name in ("München", "Köln", "Nürnberg", "Wien", "Zürich", "Genf", "Freiburg", "Florenz", "Rom", "Mailand", "Venedig", "Prag", "Kopenhagen", "Breslau", "Zingst", "Palma", "Lissabon", "Brüssel", "Athen", "Peking"):
    print(f"  {name}: {'ja' if any(o[3] == name for o in liste) else 'NEIN'}", file=sys.stderr)
