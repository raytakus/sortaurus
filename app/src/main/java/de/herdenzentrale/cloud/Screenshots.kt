package de.herdenzentrale.cloud

import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.MediaStore
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit

// ── Screenshot-Automatik ──
// Stufe 1: neue Screenshots automatisch in einen Ordner hochladen. Stufe 2: hochladen und in eine Sammlung aufnehmen (z. B. aus der
// Vorlage „Screenshots“); dann meldet sich Sortaurus mit einer Benachrichtigung – antippen öffnet ein kleines Fenster mit genau den
// Feldern dieser Sammlung. Erkannt wird am Screenshot-Ordner des Handys (MediaStore), wie beim Kamera-Upload.
object ScreenshotAuto {
    const val AUS = 0; const val HOCHLADEN = 1; const val SAMMLUNG = 2
    const val KANAL = "screenshots"
    private fun p(c: Context) = c.applicationContext.getSharedPreferences("screenshots", Context.MODE_PRIVATE)
    fun modus(c: Context) = p(c).getInt("modus", AUS)
    fun ziel(c: Context): Ablage? = p(c).getString("repo", null)?.let { Ablage(it, p(c).getString("repoName", "")!!, p(c).getString("pfad", "/")!!) }
    fun sammlung(c: Context): String? = p(c).getString("sammlung", null)

    fun setzen(c: Context, modus: Int, ziel: Ablage? = null, sammlung: String? = null) {
        val e = p(c).edit().putInt("modus", modus)
        ziel?.let { e.putString("repo", it.repo).putString("repoName", it.repoName).putString("pfad", it.pfad) }
        sammlung?.let { e.putString("sammlung", it) }
        // ab jetzt – alte Screenshots bleiben, wo sie sind
        if (p(c).getLong("stand", 0) == 0L || modus != AUS) e.putLong("stand", System.currentTimeMillis() / 1000)
        e.apply()
        planen(c)
    }

    fun planen(c: Context) {
        val wm = WorkManager.getInstance(c)
        if (modus(c) == AUS) { wm.cancelUniqueWork("screenshots"); return }
        wm.enqueueUniqueWork("screenshots", ExistingWorkPolicy.REPLACE, OneTimeWorkRequestBuilder<ScreenshotArbeit>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED)
                .addContentUriTrigger(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true).setTriggerContentMaxDelay(5, TimeUnit.SECONDS).build()).build())
    }

    data class Bild(val uri: android.net.Uri, val name: String, val groesse: Long, val hinzu: Long)

    fun neue(c: Context): List<Bild> {
        val seit = p(c).getLong("stand", System.currentTimeMillis() / 1000)
        val pfadSpalte = if (Build.VERSION.SDK_INT >= 29) MediaStore.MediaColumns.RELATIVE_PATH else MediaStore.MediaColumns.DATA
        val l = ArrayList<Bild>()
        runCatching {
            c.contentResolver.query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.DATE_ADDED),
                "${MediaStore.MediaColumns.DATE_ADDED} > ? AND $pfadSpalte LIKE ?", arrayOf(seit.toString(), "%Screenshots%"),
                "${MediaStore.MediaColumns.DATE_ADDED} ASC")?.use { cur ->
                while (cur.moveToNext()) {
                    val id = cur.getLong(0)
                    l += Bild(ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id), cur.getString(1) ?: "Screenshot_$id.png", cur.getLong(2), cur.getLong(3))
                }
            }
        }
        return l
    }

    // App aus dem Dateinamen, wo das Handy sie hineinschreibt („Screenshot_20261129-213045_Chrome.jpg“ bei Samsung)
    fun appAusName(n: String): String = n.substringBeforeLast('.').split('_').drop(2).joinToString(" ").trim()

    suspend fun runde(c: Context): List<Pair<String, String>> {        // (Sammlung, Eintrag) für die Nachfrage
        val modus = modus(c)
        val liste = neue(c)
        val nachfragen = ArrayList<Pair<String, String>>()
        for (b in liste) {
            when (modus) {
                HOCHLADEN -> ziel(c)?.let { z -> Api.hochladen(z.repo, z.pfad, b.name, b.groesse, { c.contentResolver.openInputStream(b.uri)!! }) { _, _ -> } }
                SAMMLUNG -> {
                    val v = sammlung(c)?.let { Sammlungen.nach(it) } ?: break
                    Api.hochladen(v.repo, v.pfad.ifEmpty { "/" }, b.name, b.groesse, { c.contentResolver.openInputStream(b.uri)!! }) { _, _ -> }
                    runCatching { Sammlungen.aktualisieren(v) }
                    val s = Sammlungen.inhalt[v.schluessel]
                    val rel = "/" + b.name
                    val alt = s?.eintraege?.firstOrNull { it.pfad == rel }
                    val werte = HashMap<String, String>()
                    s?.def?.felder?.forEach { f ->
                        if (f.typ == FeldTyp.DATUM && f.name.equals("Datum", true)) werte[f.id] = java.time.LocalDate.now().toString()
                        if (f.typ == FeldTyp.TEXT && f.name.equals("App", true)) appAusName(b.name).takeIf { it.isNotBlank() }?.let { werte[f.id] = it }
                    }
                    val e = (alt ?: SammelEintrag(SammelEintrag.idFuer(rel), rel, angelegt = System.currentTimeMillis())).let { it.copy(werte = werte + it.werte) }
                    runCatching { Sammlungen.eintragSpeichern(v, e) }
                    nachfragen += v.id to e.id
                }
            }
            p(c).edit().putLong("stand", b.hinzu).apply()
        }
        return nachfragen
    }
}

class ScreenshotArbeit(c: Context, p: WorkerParameters) : CoroutineWorker(c, p) {
    override suspend fun doWork(): Result {
        val c = applicationContext
        try {
            Konto.laden(c)
            if (!Konto.verbunden || ScreenshotAuto.modus(c) == ScreenshotAuto.AUS || !KameraUpload.vollZugriff(c)) return Result.success()
            if (ScreenshotAuto.modus(c) == ScreenshotAuto.SAMMLUNG) Sammlungen.laden(c)
            val nachfragen = ScreenshotAuto.runde(c)
            nachfragen.lastOrNull()?.let { (sid, eid) ->
                val n = nachfragen.size
                Hinweise.zeigen(c, ScreenshotAuto.KANAL, 7400, if (n == 1) "Screenshot gespeichert" else "$n Screenshots gespeichert",
                    "In „${Sammlungen.nach(sid)?.name ?: "Screenshots"}“. Antippen, um Titel, Kategorie und mehr zu ergänzen.",
                    intent = Intent(c, MainActivity::class.java).putExtra("sammlung", sid).putExtra("eintrag", eid).putExtra("kurz", true)
                        .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP))
            }
            return Result.success()
        } catch (e: Exception) {
            android.util.Log.w("CloudScreenshot", "Runde", e)
            return if (runAttemptCount < 3) Result.retry() else Result.success()
        } finally { ScreenshotAuto.planen(c) }          // auf den nächsten Screenshot warten
    }
}

// ── Kleines Fenster: die Felder der Sammlung für einen neuen Eintrag (aus der Screenshot-Benachrichtigung) ──
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun KurzEintragFenster(sid: String, eid: String, schliessen: () -> Unit, oeffnen: () -> Unit) {
    val scope = rememberCoroutineScope()
    val v = Sammlungen.nach(sid)
    if (v == null) { androidx.compose.runtime.LaunchedEffect(sid) { schliessen() }; return }
    val s = Sammlungen.inhalt[v.schluessel]
    val e = s?.eintrag(eid)
    // Eintrag kommt gleich mit dem Abgleich
    if (s == null || e == null) { Fenster(schliessen, "Screenshot ergänzen", Symbole.Bild, "Lädt „${v.name}“ …") { LadeZeilen(2) }; return }
    var titel by remember { mutableStateOf(e.titel) }
    var notiz by remember { mutableStateOf(e.notiz) }
    val werte = remember { mutableStateMapOf<String, String>().apply { putAll(e.werte) } }
    Fenster(schliessen, "Screenshot ergänzen", Symbole.Bild, "In „${v.name}“") {
        Column(Modifier.heightIn(max = 440.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Feld(titel, { titel = it }, "Titel")
            s.def.felder.filter { it.typ != FeldTyp.LANGTEXT || it.name.isNotBlank() }.forEach { f ->
                val w = werte[f.id].orEmpty()
                when (f.typ) {
                    FeldTyp.KATEGORIE, FeldTyp.SCHLAGWORTE -> {
                        Text(f.name, style = Schrift.klein, color = Farbe.leise)
                        val gewaehlt = w.split(',').map { it.trim() }.filter { it.isNotEmpty() }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            s.werteVon(f).distinctBy { norm(it) }.forEach { x ->
                                val an = gewaehlt.any { it.equals(x, true) }
                                Chip(x, gewaehlt = an) { werte[f.id] = (if (an) gewaehlt.filterNot { it.equals(x, true) } else gewaehlt + x).joinToString(", ") }
                            }
                        }
                    }
                    FeldTyp.JANEIN -> Schalter(f.name, w == "1") { werte[f.id] = if (it) "1" else "0" }
                    FeldTyp.STERNE -> Row {
                        val n = w.toIntOrNull() ?: 0
                        (1..5).forEach { i -> RundKnopf(if (i <= n) Symbole.Stern else Symbole.SternLeer, "$i Sterne", farbe = if (i <= n) Farbe.orange else Farbe.leise) {
                            werte[f.id] = if (n == i) "" else i.toString() } }
                    }
                    FeldTyp.DATUM -> Feld(w, { werte[f.id] = it }, "${f.name} (JJJJ-MM-TT)")
                    FeldTyp.ZAHL, FeldTyp.DAUER -> Feld(w, { werte[f.id] = it }, f.name, tastatur = KeyboardType.Number)
                    FeldTyp.LANGTEXT -> Feld(w, { werte[f.id] = it }, f.name, mehrzeilig = true)
                    else -> Feld(w, { werte[f.id] = it }, f.name)
                }
            }
            Feld(notiz, { notiz = it }, "Notiz", mehrzeilig = true)
        }
        FensterKnoepfe {
            Knopf("Ansehen", art = KnopfArt.TEXT) { schliessen(); oeffnen() }
            Knopf("Speichern", art = KnopfArt.HAUPT) {
                val neu = e.copy(titel = titel.trim(), notiz = notiz.trim(), werte = werte.filterValues { it.isNotBlank() }.toMap())
                appScope.launch { runCatching { Sammlungen.eintragSpeichern(v, neu) }.onFailure { Meldungen.zeigen("Nicht gespeichert: ${it.message}") } }
                schliessen()
            }
        }
    }
}

// ── Einstellungen: Karte im Fotobereich, gleich unter dem Kamera-Upload ──
@Composable
fun ScreenshotKarte(ordnerWaehlen: (String, (Ablage) -> Unit) -> Unit) {
    val c = LocalContext.current
    var modus by remember { mutableStateOf(ScreenshotAuto.modus(c)) }
    var sammlungWahl by remember { mutableStateOf(false) }
    var neueSammlung by remember { mutableStateOf(false) }
    val erlaubnis = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions()) { }
    fun berechtigen() { if (!KameraUpload.vollZugriff(c)) erlaubnis.launch(KameraUpload.berechtigungen()) }
    Karte {
        Text("Screenshots", style = Schrift.abschnitt, color = Farbe.text)
        Text("Neue Screenshots von selbst sichern – auf Wunsch gleich in eine Sammlung, mit kurzer Nachfrage nach Titel und Kategorie.", style = Schrift.klein, color = Farbe.leise)
        val sv = ScreenshotAuto.sammlung(c)?.let { Sammlungen.nach(it) }
        listOf(
            Triple(ScreenshotAuto.AUS, "Aus", "Screenshots bleiben nur auf dem Handy"),
            Triple(ScreenshotAuto.HOCHLADEN, "Automatisch hochladen", ScreenshotAuto.ziel(c)?.let { "Nach „${it.name}“" } ?: "In einen Ordner deiner Wahl"),
            Triple(ScreenshotAuto.SAMMLUNG, "Hochladen und in eine Sammlung", sv?.let { "In „${it.name}“ – mit Nachfrage" } ?: "Mit Nachfrage per Benachrichtigung"),
        ).forEach { (m, t, u) ->
            Row(Modifier.antippen(federn = false) {
                when (m) {
                    ScreenshotAuto.AUS -> { ScreenshotAuto.setzen(c, m); modus = m }
                    ScreenshotAuto.HOCHLADEN -> ordnerWaehlen("Screenshots hochladen nach") { a -> berechtigen(); ScreenshotAuto.setzen(c, m, ziel = a); modus = m }
                    else -> sammlungWahl = true
                }
            }, verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                AuswahlPunkt(modus == m, groesse = 22.dp)
                Column(Modifier.weight(1f)) {
                    Text(t, style = Schrift.zeile, color = Farbe.text)
                    Text(u, style = Schrift.klein, color = Farbe.leise)
                }
            }
        }
    }
    if (neueSammlung) SammlungSchnellNeu("screenshots", { neueSammlung = false }) { v ->
        neueSammlung = false; berechtigen(); ScreenshotAuto.setzen(c, ScreenshotAuto.SAMMLUNG, sammlung = v.id); modus = ScreenshotAuto.SAMMLUNG
    }
    if (sammlungWahl) Blatt({ sammlungWahl = false }) {
        BlattKopf("Welche Sammlung?", "Neue Screenshots landen in ihrem Ordner") { NeuKachel(Symbole.Sammlung) }
        val liste = Sammlungen.verweise.filter { !it.nurLesen }
        BlattPunkt(Symbole.Plus, "Neue Sammlung anlegen", unter = "Mit der Vorlage „Screenshots“") { sammlungWahl = false; neueSammlung = true }
        liste.forEach { v ->
            BlattPunkt(Symbole.Sammlung, v.name, unter = ortText(v.repoName, v.pfad)) {
                sammlungWahl = false; berechtigen(); ScreenshotAuto.setzen(c, ScreenshotAuto.SAMMLUNG, sammlung = v.id); modus = ScreenshotAuto.SAMMLUNG
            }
        }
    }
}
