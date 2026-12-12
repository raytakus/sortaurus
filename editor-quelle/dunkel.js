// ── Dunkelmodus für Webseiten (Website-Ansicht und Editor-Vorschau) ──
// Nicht alles umdrehen, sondern Element für Element:
//  • nur unbunte Farben (Weiß, Grau, Schwarz) werden angepasst – bunte Farben bleiben
//  • Bilder, Videos, Grafiken bleiben unverändert
//  • helle Hintergründe werden dunkel, dunkle Schrift darauf hell; schon dunkle Seiten bleiben, wie sie sind
// Aufruf: __cloudDunkel(document, true|false). Mehrfach aufrufen ist unschädlich.
(function () {
  const UNBUNT = 48;                 // Abstand größter/kleinster Farbkanal, bis zu dem eine Farbe als grau gilt
  const DUNKEL = 27;                 // Weiß wird zu #1b1b1f (wie der App-Hintergrund)
  const AUSLASSEN = new Set(["IMG", "PICTURE", "VIDEO", "CANVAS", "SVG", "svg", "IFRAME", "OBJECT", "EMBED", "SCRIPT", "STYLE", "NOSCRIPT", "TEMPLATE"]);
  const RAHMEN = ["border-top-color", "border-right-color", "border-bottom-color", "border-left-color", "outline-color"];

  function lesen(s) {
    const m = /rgba?\(\s*([\d.]+)[,\s]+([\d.]+)[,\s]+([\d.]+)(?:\s*[,/]\s*([\d.]+%?))?\s*\)/.exec(s || "");
    if (!m) return null;
    let a = m[4] === undefined ? 1 : parseFloat(m[4]);
    if (m[4] && m[4].endsWith("%")) a /= 100;
    return [+m[1], +m[2], +m[3], a];
  }
  const unbunt = (f) => Math.max(f[0], f[1], f[2]) - Math.min(f[0], f[1], f[2]) <= UNBUNT;
  const hell = (f) => (Math.max(f[0], f[1], f[2]) + Math.min(f[0], f[1], f[2])) / 2;
  // Helligkeit umdrehen, Farbstich behalten: Weiß → #1b1b1f, Schwarz → fast Weiß
  function umdrehen(f) {
    const l = hell(f);
    const k = DUNKEL + (255 - l) * 0.86 - l;
    return [f[0] + k, f[1] + k, f[2] + k, f[3]].map((v, i) => (i < 3 ? Math.max(0, Math.min(255, Math.round(v))) : v));
  }
  // Wahrgenommene Helligkeit (Grün wirkt hell, Blau dunkel) – entscheidet, ob ein Grund hell oder dunkel ist
  const licht = (f) => 0.2126 * f[0] + 0.7152 * f[1] + 0.0722 * f[2];
  const text = (f) => (f[3] >= 1 ? `rgb(${f[0]}, ${f[1]}, ${f[2]})` : `rgba(${f[0]}, ${f[1]}, ${f[2]}, ${f[3]})`);
  // Hintergrund und Rahmen: nur helle Grautöne abdunkeln
  const abdunkeln = (f) => (f && f[3] > 0 && unbunt(f) && hell(f) > 128 ? umdrehen(f) : null);

  const zustand = new WeakMap();     // Dokument → { geaendert: Map(el → alte Werte), beobachter, an }

  function setzen(z, el, eigenschaft, wert) {
    let alt = z.geaendert.get(el);
    if (!alt) { alt = {}; z.geaendert.set(el, alt); }
    if (!(eigenschaft in alt)) alt[eigenschaft] = [el.style.getPropertyValue(eigenschaft), el.style.getPropertyPriority(eigenschaft)];
    el.style.setProperty(eigenschaft, wert, "important");
  }
  function zuruecksetzen(z, wurzel) {
    for (const [el, alt] of z.geaendert) {
      if (wurzel && el !== wurzel && !wurzel.contains(el)) continue;
      for (const e in alt) {
        if (alt[e][0]) el.style.setProperty(e, alt[e][0], alt[e][1]); else el.style.removeProperty(e);
      }
      z.geaendert.delete(el);
    }
  }

  // grund = Helligkeit des (schon angepassten) Hintergrunds hinter diesem Element
  // elternFarbe/geerbt: Schriftfarbe der Eltern und ob die von uns stammt (dann erbt el unsere helle Schrift)
  function faerben(z, el, grund, elternFarbe, geerbt) {
    if (AUSLASSEN.has(el.tagName)) return;
    const w = el.ownerDocument.defaultView;
    const cs = w.getComputedStyle(el);
    let eigen = grund;

    const bild = cs.backgroundImage || "none";
    if (bild !== "none" && !bild.includes("url(")) {
      // Verläufe: nur die hellen Grautöne darin abdunkeln
      let anders = false;
      const neu = bild.replace(/rgba?\([^)]*\)/g, (s) => { const n = abdunkeln(lesen(s)); if (n) { anders = true; return text(n); } return s; });
      if (anders) setzen(z, el, "background-image", neu);
    }
    const bg = lesen(cs.backgroundColor);
    if (bg && bg[3] > 0) {
      const n = abdunkeln(bg);
      if (n) setzen(z, el, "background-color", text(n));
      if (bg[3] >= 0.5) eigen = licht(n || bg);
    }
    if (bild.includes("url(")) eigen = -1;      // Hintergrundbild: Helligkeit unbekannt, Schrift lassen

    // Schrift: dunkles Grau auf dunklem Grund wird hell
    const c = lesen(cs.color);
    if (c && eigen >= 0 && eigen < 128 && unbunt(c) && hell(c) < 128) setzen(z, el, "color", text(umdrehen(c)));
    // Heller bunter Kasten (bleibt hell), aber die Schrift ist unsere geerbte helle: wieder dunkel machen
    const vonUns = geerbt && cs.color === elternFarbe;
    if (c && vonUns && eigen >= 128 && unbunt(c) && hell(c) >= 128) setzen(z, el, "color", text(umdrehen(c)));
    if (eigen >= 0 && eigen < 128) {
      for (const r of RAHMEN) {
        const f = lesen(cs.getPropertyValue(r));
        const n = f && cs.getPropertyValue(r.replace("color", "style")) !== "none" ? abdunkeln(f) : null;
        if (n) setzen(z, el, r, text(n));
      }
    }
    const farbe = w.getComputedStyle(el).color;   // nach dem Anpassen neu lesen
    const weiter = !!(z.geaendert.get(el) && "color" in z.geaendert.get(el)) || (vonUns && farbe === elternFarbe);
    for (const kind of el.children) faerben(z, kind, eigen, farbe, weiter);
  }

  function grundVon(z, el) {
    // Helligkeit hinter el: erster Vorfahr mit deckendem Hintergrund (nach dem Anpassen)
    const w = el.ownerDocument.defaultView;
    for (let p = el.parentElement; p; p = p.parentElement) {
      const f = lesen(w.getComputedStyle(p).backgroundColor);
      if (f && f[3] >= 0.5) return licht(f);
    }
    return DUNKEL;
  }

  function anwenden(doc) {
    const z = zustand.get(doc);
    const html = doc.documentElement;
    if (!html) return;
    zuruecksetzen(z);
    const w = doc.defaultView;
    // Ohne eigenen Seitenhintergrund ist die Seite weiß: dann dunklen Grund setzen
    const leer = (el) => { if (!el) return true; const f = lesen(w.getComputedStyle(el).backgroundColor); return !f || f[3] === 0; };
    if (leer(html) && leer(doc.body)) setzen(z, html, "background-color", `rgb(${DUNKEL}, ${DUNKEL}, ${DUNKEL + 4})`);
    faerben(z, html, leer(html) && leer(doc.body) ? DUNKEL : 255, null, false);
  }

  globalThis.__cloudDunkel = function (doc, an) {
    let z = zustand.get(doc);
    if (!z) { z = { geaendert: new Map(), beobachter: null, an: false, uhr: 0 }; zustand.set(doc, z); }
    z.an = an;
    if (z.beobachter) { z.beobachter.disconnect(); z.beobachter = null; }
    if (!an) { zuruecksetzen(z); return; }
    anwenden(doc);
    // Was die Seite später hinzufügt oder umschaltet (Klassen), nachfärben
    const offen = new Set();
    z.beobachter = new doc.defaultView.MutationObserver((liste) => {
      for (const m of liste) {
        if (m.type === "attributes") offen.add(m.target);
        else m.addedNodes.forEach((n) => { if (n.nodeType === 1) offen.add(n); });
      }
      if (z.uhr) return;
      z.uhr = doc.defaultView.requestAnimationFrame(() => {
        z.uhr = 0;
        if (!z.an) return;
        for (const el of offen) {
          if (!el.isConnected) continue;
          zuruecksetzen(z, el);
          const p = el.parentElement;
          let geerbt = false;
          for (let a = p; a; a = a.parentElement) { const alt = z.geaendert.get(a); if (alt && "color" in alt) { geerbt = true; break; } }
          faerben(z, el, grundVon(z, el), p ? doc.defaultView.getComputedStyle(p).color : null, geerbt);
        }
        offen.clear();
      });
    });
    z.beobachter.observe(doc.documentElement, { childList: true, subtree: true, attributes: true, attributeFilter: ["class"] });
  };
})();
