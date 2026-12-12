// ── Brücke zwischen Cloud-App und PDF.js ──
// Die App blendet die PDF.js-Leiste aus und steuert die Werkzeuge über window.CloudApp.
(function () {
  "use strict";
  const q = new URLSearchParams(location.search);
  const dunkel = q.get("dunkel") === "1";
  const lesen = q.get("lesen") === "1";   // nur anzeigen: keine Werkzeuge, Formularfelder nicht bearbeitbar
  document.documentElement.classList.toggle("appDunkel", dunkel);
  // Der Dunkelmodus steckt in pdf.mjs (werkzeuge/pdfjs-dunkel.py): Bilder und Farben bleiben, nur Grautöne drehen sich um
  globalThis.cloudDunkel = dunkel;

  document.addEventListener("webviewerloaded", () => {
    const o = window.PDFViewerApplicationOptions;
    o.set("disablePreferences", true);
    o.set("enableSignatureEditor", true);
    o.set("defaultUrl", "");
    o.set("localeProperties", { lang: "de" });
    o.set("viewerCssTheme", dunkel ? 2 : 1);
    o.set("sidebarViewOnLoad", 0);
    o.set("defaultZoomValue", "page-width");
    // Seiten im Hauptfenster zeichnen, nicht in einem eigenen Worker – nur dort wirkt der Dunkelmodus
    o.set("rendererSrc", "");
    if (lesen) { o.set("annotationMode", 1); o.set("annotationEditorMode", -1); }
  });

  // Zustand einmal ins Log (adb logcat, Tag chromium) – hilft bei der Fehlersuche ohne Bildschirm
  setTimeout(() => {
    const r = (sel) => { const e = document.querySelector(sel); if (!e) return sel + "=fehlt"; const b = e.getBoundingClientRect(); return sel + "=" + Math.round(b.width) + "x" + Math.round(b.height); };
    const c = document.querySelector(".page canvas");
    console.info("CloudApp-Zustand: " + [r("body"), r("#outerContainer"), r("#viewerContainer"), r(".page"),
      "seiten=" + document.querySelectorAll(".page").length, "canvas=" + (c ? c.width + "x" + c.height : "keins"),
      "bg=" + getComputedStyle(document.body).backgroundColor, "klasse=" + document.documentElement.className,
      "app=" + !!(window.PDFViewerApplication && PDFViewerApplication.pdfDocument), "fenster=" + innerWidth + "x" + innerHeight,
      "htmlH=" + getComputedStyle(document.documentElement).height + "/" + getComputedStyle(document.documentElement).display,
      "bodyH=" + getComputedStyle(document.body).height + "/" + getComputedStyle(document.body).display,
      "blaetter=" + Array.from(document.styleSheets).map((s) => { try { return (s.href || "inline").split("/").pop() + ":" + s.cssRules.length; } catch (e) { return "?"; } }).join(",")].join(" "));
  }, 5000);

  // Seitenanzeige unten (die PDF.js-Leiste ist ausgeblendet)
  document.addEventListener("DOMContentLoaded", () => {
    const s = document.createElement("div");
    s.id = "cloudSeite";
    document.body.appendChild(s);
    const zeigen = () => {
      const a = app();
      if (!a || !a.pdfDocument) return;
      s.textContent = a.page + " / " + a.pagesCount;
      s.style.display = a.pagesCount > 1 ? "block" : "none";
    };
    const warten = setInterval(() => {
      if (!app() || !app().eventBus) return;
      clearInterval(warten);
      bus().on("pagechanging", zeigen);
      bus().on("pagesloaded", zeigen);
    }, 100);
  });

  const T = { NONE: 0, FREETEXT: 3, INK: 15, SIGNATURE: 101 };
  const P = { FREETEXT_SIZE: 11, FREETEXT_COLOR: 12, INK_COLOR: 21, INK_THICKNESS: 22 };
  const app = () => window.PDFViewerApplication;
  const bus = () => app().eventBus;
  let stempel = null;   // "✓" oder "✗", solange der Stempel aktiv ist

  function melden(name, wert) { try { window.Android && window.Android[name](wert); } catch (e) { /* ohne App (Test) */ } }
  function param(type, value) { bus().dispatch("switchannotationeditorparams", { source: window, type, value }); }
  function fertigTippen() {
    const a = document.activeElement;
    if (a && a.closest && a.closest(".freeTextEditor")) a.blur();
  }

  // Stempel: PDF.js legt beim Tippen ein Freitext-Feld an – da schreiben wir ✓/✗ hinein und schließen es gleich
  document.addEventListener("pointerup", (e) => {
    if (!stempel || !e.target.closest || !e.target.closest(".annotationEditorLayer")) return;
    setTimeout(() => {
      const a = document.activeElement;
      if (!a || !a.closest || !a.closest(".freeTextEditor") || a.textContent.trim()) return;
      document.execCommand("insertText", false, stempel);
      a.blur();
    }, 60);
  }, true);

  window.CloudApp = {
    modus(name) {
      fertigTippen();
      stempel = null;
      if (name === "TEXT") { param(P.FREETEXT_SIZE, 12); param(P.FREETEXT_COLOR, "#000000"); }
      if (name === "HAKEN" || name === "KREUZ") {
        stempel = name === "HAKEN" ? "✓" : "✗";
        param(P.FREETEXT_SIZE, 18); param(P.FREETEXT_COLOR, "#000000");
      }
      if (name === "ZEICHNEN") { param(P.INK_COLOR, "#000000"); param(P.INK_THICKNESS, 2); }
      const m = { AUSFUELLEN: T.NONE, TEXT: T.FREETEXT, HAKEN: T.FREETEXT, KREUZ: T.FREETEXT, ZEICHNEN: T.INK, UNTERSCHRIFT: T.SIGNATURE }[name] ?? T.NONE;
      bus().dispatch("switchannotationeditormode", { source: window, mode: m });
      if (m === T.SIGNATURE) setTimeout(() => {
        // Ohne gespeicherte Unterschrift gleich den Dialog „Unterschrift hinzufügen“ öffnen
        const b = document.getElementById("editorSignatureAddSignature");
        if (b && !b.disabled) b.click();
      }, 150);
    },
    rueckgaengig() { fertigTippen(); bus().dispatch("editingaction", { source: window, name: "undo" }); },
    loeschen() { bus().dispatch("editingaction", { source: window, name: "delete" }); },
    geaendert() {
      const d = app().pdfDocument;
      return !!d && d.annotationStorage.size > 0;
    },
    dunkel(an) {
      document.documentElement.classList.toggle("appDunkel", an);
      globalThis.cloudDunkel = an;
      const v = app() && app().pdfViewer;
      if (v && v.pdfDocument) v.refresh();   // Seiten neu zeichnen
    },
    async speichern() {
      try {
        fertigTippen();
        await new Promise((r) => setTimeout(r, 100));
        const d = await app().pdfDocument.saveDocument();
        let s = "";
        for (let i = 0; i < d.length; i += 0x8000) s += String.fromCharCode.apply(null, d.subarray(i, i + 0x8000));
        melden("gespeichert", btoa(s));
        return d.length;
      } catch (e) {
        melden("fehler", String(e && e.message || e));
        throw e;
      }
    },
  };
})();
