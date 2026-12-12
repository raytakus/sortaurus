// ── HTML-Editor der Cloud-App ──
// CodeMirror 6 für den Code, ein bearbeitbarer Rahmen für „Visuell“, ein normaler für „Vorschau“.
// Die App steuert alles über window.CloudEditor und bekommt Meldungen über window.Android.
import { basicSetup } from "codemirror";
import { EditorView, keymap } from "@codemirror/view";
import { EditorState, Compartment, EditorSelection } from "@codemirror/state";
import { indentWithTab, undo, redo, undoDepth, redoDepth, indentMore } from "@codemirror/commands";
import { html } from "@codemirror/lang-html";
import { linter, lintGutter, openLintPanel, closeLintPanel, forEachDiagnostic } from "@codemirror/lint";
import { openSearchPanel, gotoLine } from "@codemirror/search";
import { oneDark } from "@codemirror/theme-one-dark";
import beautify from "js-beautify";
import "./dunkel.js";   // setzt globalThis.__cloudDunkel

const A = window.Android || {
  laden: () => "<!DOCTYPE html>\n<html>\n<head>\n  <title>Test</title>\n</head>\n<body>\n  <h1>Hallo</h1>\n</body>\n</html>\n",
  speichern: () => {}, zustand: () => {}, vorschauInhalt: () => {},
};
const SPEICHER_PAUSE = 2500;   // so lange nach dem letzten Tippen wird automatisch gespeichert

// ── Deutsche Beschriftungen für Suche, Hinweise, Einklappen ──
const deutsch = EditorState.phrases.of({
  "Find": "Suchen", "Replace": "Ersetzen", "next": "weiter", "previous": "zurück", "all": "alle",
  "match case": "Groß/klein", "regexp": "RegEx", "by word": "ganzes Wort", "replace": "ersetzen",
  "replace all": "alle ersetzen", "close": "schließen", "current match": "aktueller Treffer",
  "replaced $ matches": "$ Treffer ersetzt", "replaced match on line $": "Treffer in Zeile $ ersetzt",
  "on line": "in Zeile", "Go to line": "Gehe zu Zeile", "go": "los",
  "Folded lines": "Eingeklappte Zeilen", "Unfold line": "Ausklappen", "Fold line": "Einklappen",
  "Diagnostics": "Hinweise", "No diagnostics": "Keine Hinweise", "Error": "Fehler", "Warning": "Warnung",
  "Completions": "Vorschläge", "folded code": "eingeklappter Code", "unfold": "ausklappen",
});

// ── Prüfung: nicht geschlossene / überzählige Tags ──
const LEER = new Set(["area", "base", "br", "col", "embed", "hr", "img", "input", "link", "meta", "param", "source", "track", "wbr", "!doctype"]);
const OPTIONAL = new Set(["html", "head", "body", "p", "li", "dt", "dd", "option", "optgroup", "tr", "td", "th", "thead", "tbody", "tfoot", "colgroup", "rt", "rp"]);

function tagPruefung(view) {
  const text = view.state.doc.toString();
  const hinweise = [];
  const stapel = [];
  const muster = /<!--[\s\S]*?-->|<(script|style|textarea)\b[^>]*>[\s\S]*?<\/\1\s*>|<(\/?)([A-Za-z][\w:-]*)((?:[^>"']|"[^"]*"|'[^']*')*)>/gi;
  let m;
  while ((m = muster.exec(text))) {
    if (m[0].startsWith("<!--") || m[1]) continue;
    const zu = m[2] === "/";
    const name = m[3].toLowerCase();
    const von = m.index, bis = m.index + m[0].length;
    if (!zu) {
      if (LEER.has(name) || /\/\s*$/.test(m[4])) continue;
      stapel.push({ name, von, bis });
      continue;
    }
    const i = stapel.map((t) => t.name).lastIndexOf(name);
    if (i < 0) {
      if (!OPTIONAL.has(name)) hinweise.push({ from: von, to: bis, severity: "error", message: `</${name}> schließt nichts – es gibt kein offenes <${name}>.` });
      continue;
    }
    for (const t of stapel.splice(i + 1)) {
      if (!OPTIONAL.has(t.name)) hinweise.push({ from: t.von, to: t.bis, severity: "warning", message: `<${t.name}> wird nicht geschlossen (vor </${name}> fehlt </${t.name}>).` });
    }
    stapel.pop();
  }
  for (const t of stapel) {
    if (!OPTIONAL.has(t.name)) hinweise.push({ from: t.von, to: t.bis, severity: "warning", message: `<${t.name}> wird nirgends geschlossen.` });
  }
  return hinweise;
}

// ── Editor ──
const umbruch = new Compartment();
const params = new URLSearchParams(location.search);
let gesendet = null;          // zuletzt an die App zum Speichern gegebener Text
let speicherUhr = null;
let modus = "code";

function melden() {
  const s = view.state;
  let fehler = 0;
  forEachDiagnostic(s, () => fehler++);
  A.zustand(undoDepth(s), redoDepth(s), s.doc.toString() !== gesendet, fehler);
}

function speichernPlanen() {
  clearTimeout(speicherUhr);
  speicherUhr = setTimeout(jetztSpeichern, SPEICHER_PAUSE);
}

function jetztSpeichern() {
  clearTimeout(speicherUhr);
  if (modus === "visuell") visuellUebernehmen();
  const t = view.state.doc.toString();
  if (t === gesendet) return false;
  gesendet = t;
  A.speichern(t);
  melden();
  return true;
}

const startText = A.laden();
gesendet = startText;
const view = new EditorView({
  parent: document.getElementById("code"),
  state: EditorState.create({
    doc: startText,
    extensions: [
      basicSetup,
      keymap.of([indentWithTab]),
      html({ autoCloseTags: true, matchClosingTags: true }),
      linter(tagPruefung, { delay: 600 }),
      lintGutter(),
      umbruch.of(params.get("umbruch") === "0" ? [] : EditorView.lineWrapping),
      oneDark,
      deutsch,
      EditorView.theme({ "&": { height: "100%", fontSize: "14px" }, ".cm-scroller": { fontFamily: "ui-monospace, 'Roboto Mono', monospace" } }),
      EditorView.updateListener.of((u) => {
        if (u.docChanged) speichernPlanen();
        if (u.docChanged || u.transactions.length) melden();
      }),
    ],
  }),
});
setTimeout(melden, 700);
// Ändert die WebView ihre Größe (Tastatur, erstes Layout mit 0 Pixeln), neu vermessen
window.addEventListener("resize", () => view.requestMeasure());
if (window.ResizeObserver) new ResizeObserver(() => view.requestMeasure()).observe(document.getElementById("code"));

function ersetzenAlles(text) {
  view.dispatch({ changes: { from: 0, to: view.state.doc.length, insert: text } });
}

// Schnipsel mit „|“ als Cursorstelle; ist Text markiert, kommt er an die Cursorstelle
function schnipsel(vorlage) {
  view.dispatch(view.state.changeByRange((r) => {
    const markiert = view.state.sliceDoc(r.from, r.to);
    const i = vorlage.indexOf("|");
    const vor = i < 0 ? vorlage : vorlage.slice(0, i);
    const nach = i < 0 ? "" : vorlage.slice(i + 1);
    const text = vor + markiert + nach;
    const cursor = r.from + vor.length;
    return {
      changes: { from: r.from, to: r.to, insert: text },
      range: markiert ? EditorSelection.range(cursor, cursor + markiert.length) : EditorSelection.cursor(cursor),
    };
  }));
  view.focus();
}

// B/I/U: um die Markierung legen – oder wieder entfernen, wenn sie schon drumherum steht
function umschliessen(auf, zu) {
  const s = view.state;
  const r = s.selection.main;
  const davor = s.sliceDoc(Math.max(0, r.from - auf.length), r.from);
  const danach = s.sliceDoc(r.to, r.to + zu.length);
  if (davor === auf && danach === zu) {
    view.dispatch({
      changes: [{ from: r.from - auf.length, to: r.from }, { from: r.to, to: r.to + zu.length }],
      selection: EditorSelection.range(r.from - auf.length, r.to - auf.length),
    });
  } else schnipsel(auf + "|" + zu);
  view.focus();
}

// ── Visuell und Vorschau: Rahmen, die die Seite unter ihrer echten Adresse laden ──
// (so stimmen Bilder/CSS daneben). Den Inhalt liefert die App aus dem Editor, nicht vom Server.
const rahmenVisuell = document.getElementById("visuell");
const rahmenVorschau = document.getElementById("vorschau");
const seite = params.get("seite") || "/";
let visuellGeaendert = false;
let visuellUhr = null;

function laden(rahmen, art) {
  A.vorschauInhalt(view.state.doc.toString());
  rahmen.src = seite + (seite.includes("?") ? "&" : "?") + art + "=" + Date.now();
}

const BODY = /(<body\b[^>]*>)([\s\S]*?)(<\/body\s*>)/i;

// Nur den <body>-Inhalt zurückschreiben: der <head> bleibt genau wie getippt
function visuellUebernehmen() {
  clearTimeout(visuellUhr);
  if (!visuellGeaendert) return;
  visuellGeaendert = false;
  const doc = rahmenVisuell.contentDocument;
  if (!doc || !doc.body) return;
  const innen = doc.body.innerHTML;
  const alt = view.state.doc.toString();
  const neu = BODY.test(alt) ? alt.replace(BODY, (_, a, __, z) => a + innen + z) : innen;
  if (neu !== alt) ersetzenAlles(neu);
}

// Viele Seiten sperren das Scrollen (body { overflow: hidden }, z. B. Dashboards für einen festen Bildschirm).
// Im Rahmen ließe sich dann nichts mehr erreichen – darum hier immer scrollbar machen. Der Stil liegt im <head>,
// wird also nie in den Code zurückgeschrieben.
function scrollbarMachen(doc) {
  if (!doc || !doc.documentElement || doc.getElementById("__cloudRollen")) return;
  const s = doc.createElement("style");
  s.id = "__cloudRollen";
  s.textContent = "html{overflow:auto!important;height:auto!important}body{overflow:visible!important}";
  (doc.head || doc.documentElement).appendChild(s);
}
rahmenVorschau.addEventListener("load", () => scrollbarMachen(rahmenVorschau.contentDocument));

rahmenVisuell.addEventListener("load", () => {
  const doc = rahmenVisuell.contentDocument;
  if (!doc) return;
  scrollbarMachen(doc);
  doc.designMode = "on";
  try { doc.execCommand("styleWithCSS", false, false); doc.execCommand("defaultParagraphSeparator", false, "p"); } catch (e) {}
  doc.addEventListener("input", () => {
    visuellGeaendert = true;
    clearTimeout(visuellUhr);
    visuellUhr = setTimeout(visuellUebernehmen, 800);
  });
  // Links im Visuell-Modus nicht öffnen, sondern bearbeiten
  doc.addEventListener("click", (e) => { if (e.target.closest && e.target.closest("a")) e.preventDefault(); }, true);
});

let vorschauDunkel = params.get("dunkel") === "1";
function dunkelAnwenden() {
  const doc = rahmenVorschau.contentDocument;
  if (doc && doc.documentElement) globalThis.__cloudDunkel(doc, vorschauDunkel);
}
rahmenVorschau.addEventListener("load", dunkelAnwenden);

function visuellBefehl(befehl, wert) {
  const doc = rahmenVisuell.contentDocument;
  if (!doc) return;
  rahmenVisuell.contentWindow.focus();
  doc.execCommand(befehl, false, wert ?? null);
  visuellGeaendert = true;
  clearTimeout(visuellUhr);
  visuellUhr = setTimeout(visuellUebernehmen, 800);
}

// ── Bausteine: [Code-Schnipsel, Befehl im Visuell-Modus] ──
const BAUSTEINE = {
  h1: ["<h1>|</h1>", ["formatBlock", "<h1>"]],
  h2: ["<h2>|</h2>", ["formatBlock", "<h2>"]],
  h3: ["<h3>|</h3>", ["formatBlock", "<h3>"]],
  p: ["<p>|</p>", ["formatBlock", "<p>"]],
  ul: ["<ul>\n  <li>|</li>\n  <li></li>\n</ul>", ["insertUnorderedList"]],
  ol: ["<ol>\n  <li>|</li>\n  <li></li>\n</ol>", ["insertOrderedList"]],
  tabelle: ["<table>\n  <tr>\n    <th>|Spalte 1</th>\n    <th>Spalte 2</th>\n  </tr>\n  <tr>\n    <td></td>\n    <td></td>\n  </tr>\n</table>",
    ["insertHTML", "<table border=\"1\"><tr><th>Spalte 1</th><th>Spalte 2</th></tr><tr><td>&nbsp;</td><td>&nbsp;</td></tr></table><p></p>"]],
  hr: ["<hr>", ["insertHorizontalRule"]],
  umbruch: ["<br>", ["insertLineBreak"]],
  geruest: ["<!DOCTYPE html>\n<html lang=\"de\">\n<head>\n  <meta charset=\"utf-8\">\n  <meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">\n  <title>|</title>\n</head>\n<body>\n\n</body>\n</html>\n", null],
  kommentar: ["<!-- | -->", null],
};

function esc(s) { return String(s).replace(/&/g, "&amp;").replace(/"/g, "&quot;").replace(/</g, "&lt;"); }

window.CloudEditor = {
  modus(m) {
    if (modus === "visuell" && m !== "visuell") visuellUebernehmen();
    modus = m;
    document.body.dataset.modus = m;
    if (m === "visuell") laden(rahmenVisuell, "visuell");
    if (m === "vorschau") laden(rahmenVorschau, "vorschau");
    if (m === "code") { view.requestMeasure(); view.focus(); }
  },
  rueckgaengig() { if (modus === "visuell") visuellBefehl("undo"); else { undo(view); view.focus(); } },
  wiederholen() { if (modus === "visuell") visuellBefehl("redo"); else { redo(view); view.focus(); } },
  suchen() { openSearchPanel(view); },
  zeile() { gotoLine(view); },
  hinweise(an) { an ? openLintPanel(view) : closeLintPanel(view); },
  umbruch(an) { view.dispatch({ effects: umbruch.reconfigure(an ? EditorView.lineWrapping : []) }); },
  aufraeumen() {
    const t = beautify.html(view.state.doc.toString(), {
      indent_size: 2, wrap_line_length: 0, preserve_newlines: true, max_preserve_newlines: 2,
      indent_inner_html: false, extra_liners: [], end_with_newline: true, indent_scripts: "normal",
    });
    if (t !== view.state.doc.toString()) ersetzenAlles(t);
  },
  // Zeichenleiste über der Tastatur
  zeichen(z) {
    if (z === "TAB") indentMore(view) || schnipsel("  ");
    else if (z === "LINKS" || z === "RECHTS") {
      const r = view.state.selection.main;
      const p = Math.max(0, Math.min(view.state.doc.length, r.head + (z === "LINKS" ? -1 : 1)));
      view.dispatch({ selection: EditorSelection.cursor(p), scrollIntoView: true });
    } else schnipsel(z + "|");
    view.focus();
  },
  format(art) {
    const visuell = { fett: "bold", kursiv: "italic", unter: "underline" }[art];
    const code = { fett: ["<strong>", "</strong>"], kursiv: ["<em>", "</em>"], unter: ["<u>", "</u>"] }[art];
    if (modus === "visuell") visuellBefehl(visuell); else umschliessen(code[0], code[1]);
  },
  baustein(name) {
    const [schn, befehl] = BAUSTEINE[name];
    if (modus === "visuell" && befehl) visuellBefehl(befehl[0], befehl[1]);
    else if (modus === "code") schnipsel(schn);
  },
  link(adresse, text) {
    if (modus === "visuell") {
      const sel = rahmenVisuell.contentWindow.getSelection();
      if (sel && !sel.isCollapsed) visuellBefehl("createLink", adresse);
      else visuellBefehl("insertHTML", `<a href="${esc(adresse)}">${esc(text || adresse)}</a>`);
    } else {
      const r = view.state.selection.main;
      if (r.empty) schnipsel(`<a href="${esc(adresse)}">${esc(text || adresse)}|</a>`);
      else umschliessen(`<a href="${esc(adresse)}">`, "</a>");
    }
  },
  bild(pfad, alt) {
    const tag = `<img src="${esc(pfad)}" alt="${esc(alt || "")}">`;
    if (modus === "visuell") visuellBefehl("insertHTML", tag); else schnipsel(tag + "|");
  },
  markierterText() {
    if (modus === "visuell") return String(rahmenVisuell.contentWindow.getSelection() || "");
    const r = view.state.selection.main;
    return view.state.sliceDoc(r.from, r.to);
  },
  vorschauDunkel(an) { vorschauDunkel = an; dunkelAnwenden(); },
  jetztSpeichern,
  ungespeichert() { if (modus === "visuell") visuellUebernehmen(); return view.state.doc.toString() !== gesendet; },
  // Die App meldet: Speichern ist fehlgeschlagen – beim nächsten Mal erneut schicken
  nichtGespeichert() { gesendet = null; melden(); },
};
document.body.dataset.modus = "code";
