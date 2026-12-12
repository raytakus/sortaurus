#!/usr/bin/env python3
"""Cloud-App: Dunkelmodus in PDF.js einbauen (nach einem PDF.js-Update erneut ausführen).

Statt die ganze Seite umzudrehen, merkt sich PDF.js beim Zeichnen, wo Bilder liegen.
Am Ende einer Seite werden nur graue/weiße/schwarze Bildpunkte außerhalb der Bilder
in der Helligkeit umgedreht; Farben und Bilder bleiben unverändert.
Aufruf: python3 werkzeuge/pdfjs-dunkel.py app/src/main/assets/pdfjs/build/pdf.mjs
"""
import sys

p = sys.argv[1]
t = open(p, encoding="utf-8").read()
if "cloudDunkelSeite" in t:
    sys.exit("schon angepasst")

HELFER = r'''
// ── Cloud-App: Dunkelmodus ohne Bilder und Farben umzudrehen ──
function cloudBildMerken(g, ctx) {
  if (!globalThis.cloudDunkel || ctx !== g.cloudCtx) return;
  const m = ctx.getTransform();
  const xs = [m.e, m.a + m.e, m.c + m.e, m.a + m.c + m.e];
  const ys = [m.f, m.b + m.f, m.d + m.f, m.b + m.d + m.f];
  // Randpixel, die nur halb zum Bild gehören, mit umfärben – sonst bleibt ein heller Saum
  g.cloudBilder.push([Math.ceil(Math.min(...xs)), Math.ceil(Math.min(...ys)), Math.floor(Math.max(...xs)), Math.floor(Math.max(...ys))]);
}
function cloudDunkelSeite(g) {
  const ctx = g.cloudCtx;
  if (!globalThis.cloudDunkel || !ctx) return;
  const w = ctx.canvas.width, h = ctx.canvas.height;
  if (!w || !h) return;
  const d = ctx.getImageData(0, 0, w, h);
  const px = d.data;
  const frei = new Uint8Array(w * h);
  for (const [x0, y0, x1, y1] of g.cloudBilder) {
    const xa = Math.max(0, x0), xb = Math.min(w, x1), ya = Math.max(0, y0), yb = Math.min(h, y1);
    for (let y = ya; y < yb; y++) frei.fill(1, y * w + xa, y * w + xb);
  }
  for (let i = 0, j = 0; j < frei.length; i += 4, j++) {
    if (frei[j]) continue;
    const r = px[i], gr = px[i + 1], b = px[i + 2];
    const max = r > gr ? (r > b ? r : b) : (gr > b ? gr : b);
    const min = r < gr ? (r < b ? r : b) : (gr < b ? gr : b);
    if (max - min > 48) continue;                 // farbig: so lassen
    const l = (max + min) / 2;
    const k = (27 + (255 - l) * 0.86) - l;        // Helligkeit umdrehen: Weiß → #1b1b1f, Schwarz → fast Weiß
    px[i] = r + k; px[i + 1] = gr + k; px[i + 2] = b + k;
  }
  ctx.putImageData(d, 0, 0);
}
'''

def ersetzen(alt, neu, anzahl=1):
    global t
    n = t.count(alt)
    if n != anzahl:
        sys.exit(f"Stelle {anzahl}x erwartet, {n}x gefunden: {alt[:60]!r}")
    t = t.replace(alt, neu)

ersetzen("class CanvasGraphics {\n", HELFER + "class CanvasGraphics {\n")
# Hauptfläche und Bilderliste beim Start einer Seite merken
ersetzen("  beginDrawing({\n", "  cloudCtx = null;\n  cloudBilder = [];\n  beginDrawing({\n")
i = t.index("  beginDrawing({\n")
j = t.index("  }) {\n", i) + len("  }) {\n")
t = t[:j] + "    this.cloudCtx = this.ctx;\n    this.cloudBilder = [];\n" + t[j:]
# Am Ende der Seite umfärben
ersetzen("    this._cachedBitmapsMap.clear();\n    this.#drawFilter();\n  }\n",
         "    this._cachedBitmapsMap.clear();\n    this.#drawFilter();\n    cloudDunkelSeite(this);\n  }\n")
# Bilder merken
ersetzen("    const ctx = this.ctx;\n    this.save(opIdx);\n    const {\n      filter\n    } = ctx;\n",
         "    const ctx = this.ctx;\n    cloudBildMerken(this, ctx);\n    this.save(opIdx);\n    const {\n      filter\n    } = ctx;\n")
ersetzen("      ctx.transform(...entry.transform);\n      ctx.scale(1, -1);\n      drawImageAtIntegerCoords(ctx, imgToPaint,",
         "      ctx.transform(...entry.transform);\n      cloudBildMerken(this, ctx);\n      ctx.scale(1, -1);\n      drawImageAtIntegerCoords(ctx, imgToPaint,")
open(p, "w", encoding="utf-8").write(t)
print("angepasst")
