#!/usr/bin/env node
// Erzeugt das App-Symbol (adaptiv, Android 8+), die einfarbige Ebene (Android 13+ „Designsymbole“),
// das Logo in der App und das Bild für den App-Store im Dashboard – aus der Vorlage werkzeuge/app-symbol-vorlage.jpg (nicht im öffentlichen Repo)
// (seit 27.11.2026: dunkelblaue Kachel mit leuchtenden Wolken, Bögen, Welle und Abspiel-Dreieck). Aufruf: node werkzeuge/app-symbol.js
//
// Vorgehen:
//  1. Motiv finden: alles, was sich deutlich vom dunkelblauen Kachelgrund abhebt.
//  2. Hintergrund schätzen: Kachelgrund ohne Motiv, weich verwischt (Verlauf bleibt) → Hintergrundebene.
//  3. Vordergrund = Motiv mit Transparenz, so „entmischt“, dass Vorder- über Hintergrundebene genau das Original ergibt.
//  4. Größe: das ganze Motiv liegt im Sicherheitskreis (66 von 108 dp) – keine Maske des Startbildschirms schneidet etwas ab.
const path = require('path');
const fs = require('fs');
const sharp = require(path.join(process.env.HOME, 'dashboard/node_modules/sharp'));

const VORLAGE = path.join(__dirname, 'app-symbol-vorlage.jpg');
const RES = path.join(__dirname, '../app/src/main/res');
const STORE = path.join(process.env.HOME, 'dashboard/public/images/apps/cloud.webp');
const KACHEL = { l: 114, t: 114, r: 910, b: 910, ecke: 100 };   // Innenfläche der Kachel ohne ihren Rand (runde Ecken)
const AUSBLENDEN = 70;                                           // Motiv, das an den Kachelrand stößt (Welle), läuft weich aus
// Liegt der Punkt in der Innenfläche? (abgerundetes Rechteck)
const inKachel = (x, y) => {
  const k = KACHEL;
  if (x < k.l || x >= k.r || y < k.t || y >= k.b) return false;
  const ex = x < k.l + k.ecke ? k.l + k.ecke : x > k.r - k.ecke ? k.r - k.ecke : x;
  const ey = y < k.t + k.ecke ? k.t + k.ecke : y > k.b - k.ecke ? k.b - k.ecke : y;
  return Math.hypot(x - ex, y - ey) <= k.ecke;
};

const glatt = (a, b, x) => { const t = Math.min(1, Math.max(0, (x - a) / (b - a))); return t * t * (3 - 2 * t); };

(async () => {
  const { data: o, info } = await sharp(VORLAGE).removeAlpha().raw().toBuffer({ resolveWithObject: true });
  const W = info.width, H = info.height;

  // 1. Grobe Motivmaske: Grund ist dunkelblau (Rot und Grün niedrig)
  const grob = new Float32Array(W * H);
  for (let i = 0; i < W * H; i++) grob[i] = Math.max(o[i * 3], o[i * 3 + 1]) > 95 ? 1 : 0;

  // 2. Grund schätzen: normierte Unschärfe nur über Grundpixel der Kachel (Motiv und Rand ausgespart)
  const behalten = Buffer.alloc(W * H), grundRoh = Buffer.alloc(W * H * 3);
  for (let y = 0; y < H; y++) for (let x = 0; x < W; x++) {
    const i = y * W + x;
    const drin = inKachel(x, y);
    // Motiv großzügig aussparen (Leuchtschein um den Stift): Nachbarschaft prüfen
    let nah = false;
    if (drin) for (let d = -12; d <= 12 && !nah; d += 6) for (let e = -12; e <= 12 && !nah; e += 6) {
      const xx = Math.min(W - 1, Math.max(0, x + d)), yy = Math.min(H - 1, Math.max(0, y + e));
      if (grob[yy * W + xx]) nah = true;
    }
    const k = drin && !nah ? 255 : 0;
    behalten[i] = k;
    for (let c = 0; c < 3; c++) grundRoh[i * 3 + c] = k ? o[i * 3 + c] : 0;
  }
  const SIGMA = 40;
  const verwischt = await sharp(grundRoh, { raw: { width: W, height: H, channels: 3 } }).blur(SIGMA).raw().toBuffer();
  // sharp macht aus einem Kanal drei – darum ausdrücklich wieder einen Kanal nehmen
  const gewicht = await sharp(behalten, { raw: { width: W, height: H, channels: 1 } }).blur(SIGMA).extractChannel(0).raw().toBuffer();
  const grund = new Float32Array(W * H * 3);
  for (let i = 0; i < W * H; i++) {
    const g = Math.max(gewicht[i], 1) / 255;
    for (let c = 0; c < 3; c++) grund[i * 3 + c] = Math.min(255, verwischt[i * 3 + c] / 255 / g * 255);
  }
  // außerhalb der Kachel: Grund vom nächsten Kachelpunkt übernehmen (glatt nach außen fortsetzen)
  for (let y = 0; y < H; y++) for (let x = 0; x < W; x++) {
    if (inKachel(x, y)) continue;
    // nächster Punkt der Innenfläche: erst ins Rechteck, dann in die Ecke ziehen
    let xx = Math.min(KACHEL.r - 1, Math.max(KACHEL.l, x)), yy = Math.min(KACHEL.b - 1, Math.max(KACHEL.t, y));
    const ex = xx < KACHEL.l + KACHEL.ecke ? KACHEL.l + KACHEL.ecke : xx > KACHEL.r - KACHEL.ecke ? KACHEL.r - KACHEL.ecke : xx;
    const ey = yy < KACHEL.t + KACHEL.ecke ? KACHEL.t + KACHEL.ecke : yy > KACHEL.b - KACHEL.ecke ? KACHEL.b - KACHEL.ecke : yy;
    const dd = Math.hypot(xx - ex, yy - ey);
    if (dd > KACHEL.ecke - 2) { const f = (KACHEL.ecke - 2) / dd; xx = Math.round(ex + (xx - ex) * f); yy = Math.round(ey + (yy - ey) * f); }
    for (let c = 0; c < 3; c++) grund[(y * W + x) * 3 + c] = grund[(yy * W + xx) * 3 + c];
  }

  // außerhalb der Kachel kräftig glätten – sonst zieht das Leuchten am Kachelrand Streifen nach außen
  const grundRundBuf = Buffer.from(grund.map(v => Math.round(v)));
  const weich = await sharp(grundRundBuf, { raw: { width: W, height: H, channels: 3 } }).blur(90).raw().toBuffer();
  for (let y = 0; y < H; y++) for (let x = 0; x < W; x++) {
    if (inKachel(x, y)) continue;
    const i = y * W + x;
    for (let c = 0; c < 3; c++) grund[i * 3 + c] = weich[i * 3 + c];
  }

  // 3. Feine Maske = Abstand zum geschätzten Grund; Vordergrund entmischen
  const vorne = Buffer.alloc(W * H * 4), einfarbig = Buffer.alloc(W * H * 4);
  const punkte = [];
  for (let y = 0; y < H; y++) for (let x = 0; x < W; x++) {
    const i = y * W + x;
    const drin = inKachel(x, y);
    let d = 0;
    for (let c = 0; c < 3; c++) d += (o[i * 3 + c] - grund[i * 3 + c]) ** 2;
    d = Math.sqrt(d);
    // Abstand zum Kachelrand: dort weich ausblenden, sonst endete die Welle mit harter Kante
    const randAbstand = Math.min(x - KACHEL.l, KACHEL.r - x, y - KACHEL.t, KACHEL.b - y);
    let a = drin ? glatt(14, 60, d) * glatt(0, AUSBLENDEN, randAbstand) : 0;
    if (a < 0.04) a = 0;
    for (let c = 0; c < 3; c++) {
      const f = a > 0 ? (o[i * 3 + c] - (1 - a) * grund[i * 3 + c]) / a : 0;
      vorne[i * 4 + c] = Math.max(0, Math.min(255, Math.round(f)));
    }
    vorne[i * 4 + 3] = Math.round(a * 255);
    // Einfarbig: nur die hellen Leuchtlinien als Strichzeichnung (der Leuchtschein dazwischen bleibt weg)
    const hell = Math.max(o[i * 3], o[i * 3 + 1], o[i * 3 + 2]);
    const m = drin ? glatt(150, 215, hell) * glatt(0, AUSBLENDEN, randAbstand) : 0;
    einfarbig[i * 4] = einfarbig[i * 4 + 1] = einfarbig[i * 4 + 2] = 255;
    einfarbig[i * 4 + 3] = Math.round(m * 255);
    if (a > 0.5) punkte.push(x, y);
  }

  // 4. Kleinster Kreis um das Motiv (grob gesucht) → Ausschnitt so, dass der Kreis 66 von 108 dp füllt
  let x0 = W, x1 = 0, y0 = H, y1 = 0;
  for (let k = 0; k < punkte.length; k += 2) { x0 = Math.min(x0, punkte[k]); x1 = Math.max(x1, punkte[k]); y0 = Math.min(y0, punkte[k + 1]); y1 = Math.max(y1, punkte[k + 1]); }
  const radius = (cx, cy, schritt) => { let m = 0; for (let k = 0; k < punkte.length; k += 2 * schritt) m = Math.max(m, Math.hypot(punkte[k] - cx, punkte[k + 1] - cy)); return m; };
  let best = { cx: (x0 + x1) / 2, cy: (y0 + y1) / 2 }; best.r = radius(best.cx, best.cy, 25);
  for (let dx = -80; dx <= 80; dx += 4) for (let dy = -80; dy <= 80; dy += 4) {
    const cx = (x0 + x1) / 2 + dx, cy = (y0 + y1) / 2 + dy, r = radius(cx, cy, 25);
    if (r < best.r) best = { cx, cy, r };
  }
  best.r = radius(best.cx, best.cy, 1) + 3;

  // Ebenen auf eine große Fläche legen (Rand mit Grund fortgesetzt), dann ausschneiden
  const seite = Math.round(best.r * 2 * 108 / 66);
  const rand = Math.ceil(seite / 2) + 10;
  const grundBuf = Buffer.from(grund.map(v => Math.round(v)));
  const gross = async (buf, kanaele, hintergrundKopie) => {
    const s = sharp(buf, { raw: { width: W, height: H, channels: kanaele } })
      .extend({ top: rand, bottom: rand, left: rand, right: rand, ...(hintergrundKopie ? { extendWith: 'copy' } : { background: { r: 0, g: 0, b: 0, alpha: 0 } }) });
    return sharp(await s.raw().toBuffer(), { raw: { width: W + 2 * rand, height: H + 2 * rand, channels: kanaele } })
      .extract({ left: Math.round(best.cx - seite / 2) + rand, top: Math.round(best.cy - seite / 2) + rand, width: seite, height: seite })
      .raw().toBuffer();
  };
  const ebene = async (buf, kanaele) => sharp(buf, { raw: { width: seite, height: seite, channels: kanaele } });
  const hinten = await gross(grundBuf, 3, true);
  const vorn = await gross(vorne, 4, false);
  const mono = await gross(einfarbig, 4, false);

  const DICHTE = { mdpi: 1, hdpi: 1.5, xhdpi: 2, xxhdpi: 3, xxxhdpi: 4 };
  for (const [d, f] of Object.entries(DICHTE)) {
    const ordner = path.join(RES, `mipmap-${d}`);
    fs.mkdirSync(ordner, { recursive: true });
    const px = Math.round(108 * f);
    await (await ebene(hinten, 3)).resize(px, px, { kernel: 'lanczos3' }).webp({ quality: 92 }).toFile(path.join(ordner, 'ic_launcher_hinten.webp'));
    await (await ebene(vorn, 4)).resize(px, px, { kernel: 'lanczos3' }).webp({ quality: 92, alphaQuality: 100 }).toFile(path.join(ordner, 'ic_launcher_vorne.webp'));
    await (await ebene(mono, 4)).resize(px, px, { kernel: 'lanczos3' }).webp({ quality: 92, alphaQuality: 100 }).toFile(path.join(ordner, 'ic_launcher_einfarbig.webp'));
  }

  // Zusammengesetztes Bild, sichtbarer Bereich 72 dp (wie auf dem Startbildschirm): Logo in der App + App-Store
  const ganz = await (await ebene(hinten, 3)).composite([{ input: vorn, raw: { width: seite, height: seite, channels: 4 } }]).png().toBuffer();
  const sichtbar = Math.round(seite * 72 / 108), versatz = Math.round((seite - sichtbar) / 2);
  const ausschnitt = await sharp(ganz).extract({ left: versatz, top: versatz, width: sichtbar, height: sichtbar }).png().toBuffer();
  fs.mkdirSync(path.join(RES, 'drawable-nodpi'), { recursive: true });
  await sharp(ausschnitt).resize(256, 256, { kernel: 'lanczos3' }).webp({ quality: 92 }).toFile(path.join(RES, 'drawable-nodpi/logo.webp'));
  fs.mkdirSync(path.dirname(STORE), { recursive: true });
  await sharp(ausschnitt).resize(156, 156, { kernel: 'lanczos3' }).webp({ quality: 90 }).toFile(STORE);
  // Kontrollbild (nicht ins Repo): Ebenen und Ergebnis nebeneinander
  if (process.argv[2]) await sharp(ganz).resize(432, 432).png().toFile(process.argv[2]);
  if (process.argv[3]) await sharp(vorne, { raw: { width: W, height: H, channels: 4 } }).extractChannel(3).resize(512, 512).png().toFile(process.argv[3]);
  console.log("Motivkreis", JSON.stringify(best), "Ausschnitt", seite, "px");
})();
