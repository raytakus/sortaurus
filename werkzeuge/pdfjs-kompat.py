#!/usr/bin/env python3
"""Cloud-App: PDF.js 6 (auch der Legacy-Build) setzt Promise.withResolvers (Chrome 119), AbortSignal.any (116)
und for-await über Streams (124) voraus, die Seitengröße nutzt CSS round() (125).
Ältere Android-WebViews kennen es nicht – dann bleibt das PDF leer. Diese Zeile ergänzt es
am Anfang von pdf.mjs, pdf.worker.mjs und viewer.mjs (der Worker hat eine eigene Umgebung).
Aufruf: python3 werkzeuge/pdfjs-kompat.py app/src/main/assets/pdfjs
"""
import sys, os

ZEILE = ("/* Cloud-App: Ersatz für ältere WebViews */ "
         "if (!Promise.withResolvers) Promise.withResolvers = function () { let a, b; const p = new this((r, j) => { a = r; b = j; }); return { promise: p, resolve: a, reject: b }; }; "
         "if (typeof AbortSignal !== 'undefined' && !AbortSignal.any) AbortSignal.any = function (liste) { const c = new AbortController(); "
         "for (const s of liste) { if (s.aborted) { c.abort(s.reason); break; } s.addEventListener('abort', () => c.abort(s.reason), { once: true }); } return c.signal; }; "
         "if (typeof ReadableStream !== 'undefined' && !ReadableStream.prototype[Symbol.asyncIterator]) ReadableStream.prototype[Symbol.asyncIterator] = async function* () { "
         "const r = this.getReader(); try { for (;;) { const { done, value } = await r.read(); if (done) return; yield value; } } finally { r.releaseLock(); } };\n")
for datei in ("build/pdf.mjs", "build/pdf.worker.mjs", "web/viewer.mjs"):
    p = os.path.join(sys.argv[1], datei)
    t = open(p, encoding="utf-8").read()
    if t.startswith("/* Cloud-App: Ersatz"):
        t = t.split("\n", 1)[1]          # ältere Fassung der Zeile ersetzen
    if datei == "build/pdf.mjs":
        # Seitengröße: round() in CSS gibt es erst ab Chrome 125 – sonst calc() (ohne Runden aufs Pixel)
        alt = "const widthStr = `round(down, var(--total-scale-factor) * ${pageWidth}px, var(--scale-round-x))`,\n      heightStr = `round(down, var(--total-scale-factor) * ${pageHeight}px, var(--scale-round-y))`;"
        neu = ("const cloudRund = globalThis.CSS?.supports?.(\"width\", \"round(down, 1px, 1px)\"),\n"
               "      widthStr = cloudRund ? `round(down, var(--total-scale-factor) * ${pageWidth}px, var(--scale-round-x))` : `calc(var(--total-scale-factor) * ${pageWidth}px)`,\n"
               "      heightStr = cloudRund ? `round(down, var(--total-scale-factor) * ${pageHeight}px, var(--scale-round-y))` : `calc(var(--total-scale-factor) * ${pageHeight}px)`;")
        if alt in t:
            t = t.replace(alt, neu)
        elif "cloudRund" not in t:
            sys.exit("Stelle setLayerDimensions nicht gefunden – PDF.js-Version geändert?")
    open(p, "w", encoding="utf-8").write(ZEILE + t)
    print(datei, "angepasst")
