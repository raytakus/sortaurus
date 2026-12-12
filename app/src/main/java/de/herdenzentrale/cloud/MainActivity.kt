package de.herdenzentrale.cloud

import android.content.res.Configuration
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.scaleIn
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

// ── Navigation: drei Bereiche (untere Leiste), jeder mit eigenem Seitenstapel; „zurück“ nimmt die oberste weg ──
sealed class Seite {
    abstract val schluessel: String
    object Start : Seite() { override val schluessel = "start" }
    // hervor: diese Datei kurz hervorheben (nach „Im Ordner zeigen“); herkunft: Bereich, in den Zurück führt
    data class Ordner(val bib: Bibliothek, val pfad: String, val hervor: String? = null, val herkunft: String? = null) : Seite() { override val schluessel get() = "o:${bib.id}:$pfad" }
    data class Cloud(val id: String) : Seite() { override val schluessel get() = "c:$id" }
    data class Suche(val wort: String) : Seite() { override val schluessel get() = "s:$wort" }
    object OfflineStart : Seite() { override val schluessel = "offline" }
    object FavoritenStart : Seite() { override val schluessel = "favoriten" }
    data class LokalOrdner(val fav: Favorit, val ordner: File) : Seite() { override val schluessel get() = "l:${ordner.path}" }
    object KontoStart : Seite() { override val schluessel = "konto" }
    object Ueber : Seite() { override val schluessel = "ueber" }
    data class Ansicht(val q: Quelle, val unter: String) : Seite() { override val schluessel get() = "a:${q.name}:${q.hashCode()}" }
}

// Konto liegt seit dem Videobereich hinter dem runden Namensknopf (Startseiten), nicht mehr in der Leiste
// Ein Platz in der unteren Leiste: fester Bereich oder angeheftete Sammlung (Name „s:<id>“)
class Reiter private constructor(val name: String, val titel: String) {
    val sammlung: String? get() = if (name.startsWith("s:")) name.removePrefix("s:") else null
    override fun equals(other: Any?) = other is Reiter && other.name == name
    override fun hashCode() = name.hashCode()
    override fun toString() = name

    companion object {
        val DATEIEN = Reiter("DATEIEN", "Dateien")
        val FOTOS = Reiter("FOTOS", "Fotos")
        val MUSIK = Reiter("MUSIK", "Musik")
        val VIDEOS = Reiter("VIDEOS", "Videos")
        val SAMMLUNGEN = Reiter("SAMMLUNGEN", "Sammlungen")
        val OFFLINE = Reiter("OFFLINE", "Offline")
        val FAVORITEN = Reiter("FAVORITEN", "Favoriten")
        // feste Bereiche in der Standard-Reihenfolge
        val entries: List<Reiter> = listOf(DATEIEN, FOTOS, MUSIK, VIDEOS, SAMMLUNGEN, FAVORITEN, OFFLINE)
        fun sammlung(id: String, titel: String) = Reiter("s:$id", titel)
    }
}

// Seiten, die beim Wechsel des Bereichs zugehen (keine Eingaben, die verloren gingen – Bearbeiten-Formulare bleiben offen)
fun voruebergehend(s: Seite): Boolean = s is MusikSeite.Einstellungen || s is MusikSeite.OrdnerWahl || s is VideoSeite.Einstellungen ||
    s is VideoSeite.OrdnerWahl || s is FotoSeite.Einstellungen || s is SammlungSeite.Neu || s is SammlungSeite.Einstellungen ||
    s is Seite.KontoStart || s is Seite.Ueber

// Vollbild-Werkzeuge (Mehrere umbenennen) blenden die untere Leiste aus
object Oberflaeche { var ohneLeiste by mutableStateOf(false) }

// Von außen angestoßen (z. B. „Hochladen + öffnen“ aus dem Teilen-Blatt): diese Cloud-Datei öffnen (Bibliothek, Pfad)
object Auftraege {
    val oeffnen = mutableStateOf<Pair<String, String>?>(null)
    val ordnerZeigen = mutableStateOf<Pair<String, String>?>(null)  // „Im Ordner zeigen“: (Bibliothek, Pfad der Datei)
    // nach dem Löschen eines Sammlungs-Eintrags: Bearbeiten und Eintragsseite schließen, zurück zur Sammlung
    val zurSammlung = mutableStateOf<String?>(null)
    fun sammlungZurueck(id: String) { zurSammlung.value = id }
    fun imOrdnerZeigen(repo: String, pfad: String) { ordnerZeigen.value = repo to pfad }
    val eintrag = mutableStateOf<Pair<String, String>?>(null)      // (Sammlung, Eintrag) – aus einer Fristen-Benachrichtigung
    val impression = mutableStateOf<String?>(null)       // Tippen auf „Neue Impression“
    val kurz = mutableStateOf<Pair<String, String>?>(null)  // Screenshot ergänzen: (Sammlung, Eintrag) im kleinen Fenster
    fun aus(i: android.content.Intent?) {
        i?.getStringExtra("sammlung")?.let { s ->
            if (i.getBooleanExtra("kurz", false)) kurz.value = s to (i.getStringExtra("eintrag") ?: "") else eintrag.value = s to (i.getStringExtra("eintrag") ?: "")
        }
        i?.getStringExtra("impression")?.let { impression.value = it }
        val repo = i?.getStringExtra("oeffnen_repo") ?: return
        val pfad = i.getStringExtra("oeffnen_pfad") ?: return
        oeffnen.value = repo to pfad
    }
}

// Zuletzt geladene Listen: beim Zurückgehen sofort da, im Hintergrund wird neu geladen
object Zwischenspeicher {
    var bibliotheken: List<Bibliothek>? = null
    val ordner = HashMap<String, List<Eintrag>>()
    fun leeren() { bibliotheken = null; ordner.clear() }
}

// Wofür das Aktionen-Blatt gerade offen ist
data class Ziel(val bib: Bibliothek?, val repo: String, val repoName: String, val pfad: String, val ordner: Boolean,
                val quelle: Quelle?, val fav: Favorit? = null, val umbenennen: (() -> Unit)? = null) {
    val name get() = pfad.trimEnd('/').substringAfterLast('/').ifEmpty { repoName }
    fun objekt() = Objekt(repo, repoName, pfad, ordner)
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Konto.laden(this)
        Sperre.laden(this); Kinder.laden(this); Videos.laden(this)
        // PIN-Sperre/Kindermodus: beim Start (kalt) und nach > 5 Min. im Hintergrund; bei aktiver App-Sperre nichts in der Übersicht zeigen
        if (savedInstanceState == null) Sperre.zurueck(kalt = true)
        lifecycle.addObserver(androidx.lifecycle.LifecycleEventObserver { _, e ->
            when (e) {
                androidx.lifecycle.Lifecycle.Event.ON_STOP -> Sperre.weg()
                androidx.lifecycle.Lifecycle.Event.ON_START -> Sperre.zurueck(kalt = false)
                else -> {}
            }
            if (Sperre.modus.value == Sperre.Modus.APP) window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
            else window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        })
        Offline.laden(this)
        Ansichten.laden(this)
        MedienAnsichten.laden(this)
        // Bestehende Installation (vor Runde 12): Heimat für eigene Daten bleibt wie bisher (siehe Api.standardBibliothek)
        if (Merker.text("heimat-repo", "").isBlank() && Merker.text("neuigkeiten-gesehen", "").isNotBlank()) Merker.setzen("heimat-wie-bisher", "1")
        Thema.laden(this)
        Sammlungen.laden(this)
        Fotos.laden(this)
        Bereiche.laden(this)
        Fristen.planen(this)
        Wachdienst.planen(this)
        Impressions.laden(this)
        ImpressionWerk.planen(this)
        ScreenshotAuto.planen(this)
        Musik.laden(this)
        Videos.laden(this)
        VideoLaden.laden(this)
        MusikLaden.laden(this)
        if (intent?.getBooleanExtra("musik", false) == true) Spieler.offen.value = true
        Auftraege.aus(intent)
        enableEdgeToEdge()
        File(cacheDir, "ansicht").deleteRecursively()   // Ansichts-Zwischenspeicher vom letzten Mal
        // Löschen auf dem Handy (Fotos/Videos): Android fragt selbst nach, das Ergebnis geht an den wartenden Vorgang
        val papierkorb = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.StartIntentSenderForResult()) {
            HandyPapierkorb.ergebnis(it.resultCode == RESULT_OK)
        }
        // nur solange sichtbar (onStart/onStop) – im Hintergrund kann Android das Fenster nicht zeigen
        val starter: (android.content.IntentSender) -> Unit = { s -> papierkorb.launch(androidx.activity.result.IntentSenderRequest.Builder(s).build()) }
        lifecycle.addObserver(androidx.lifecycle.LifecycleEventObserver { _, e ->
            when (e) {
                androidx.lifecycle.Lifecycle.Event.ON_START -> HandyPapierkorb.starter = starter
                androidx.lifecycle.Lifecycle.Event.ON_STOP -> { if (HandyPapierkorb.starter === starter) HandyPapierkorb.starter = null }
                else -> {}
            }
        })
        setContent { App() }
    }

    // Tippen auf die Musik-Benachrichtigung öffnet den Player
    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        if (intent.getBooleanExtra("musik", false)) Spieler.offen.value = true
        Auftraege.aus(intent)
    }

    // Favoriten und Verlauf beim Verlassen der App in die Cloud schreiben
    override fun onStart() { super.onStart(); Vorgaenge.appSichtbar = true }

    override fun onStop() {
        super.onStop()
        Vorgaenge.appSichtbar = false
        if (Musik.ordner.value != null) MusikNutzer.jetztSichern()
        VideoNutzer.jetztSichern()
    }

    // Hell/Dunkel des Handys wechselt, ohne dass die App neu startet (configChanges=uiMode)
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        Thema.systemLesen(newConfig)
    }
}

private fun leistenStil(dunkel: Boolean) =
    if (dunkel) SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
    else SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)

@Composable
fun App() {
    var angemeldet by remember { mutableStateOf(Konto.verbunden) }
    val akt = LocalContext.current as? ComponentActivity
    // Symbole der Statusleiste: dunkel auf hellem Grund, hell auf dunklem (der Player ist immer dunkel)
    val dunkel = Thema.dunkel || Spieler.offen.value
    LaunchedEffect(dunkel) { akt?.enableEdgeToEdge(statusBarStyle = leistenStil(dunkel), navigationBarStyle = leistenStil(dunkel)) }
    CloudThema {
        Box(Modifier.fillMaxSize().background(Farbe.grund)) {
            Crossfade(angemeldet, label = "anmeldung") { an ->
                if (!an) Box(Modifier.fillMaxSize().systemBarsPadding().imePadding()) { Anmeldung { angemeldet = true } }
                else Hauptteil { Konto.abmelden(); Zwischenspeicher.leeren(); angemeldet = Konto.verbunden }
            }
            AbsturzHinweis()
            // Sperre liegt über allem
            KinderFenster()
            if (Sperre.gesperrt.value) SperrBildschirm()
        }
    }
}

// Markenzeichen: das App-Symbol (erzeugt mit werkzeuge/app-symbol.js)
@Composable
fun Logo(groesse: Dp) {
    androidx.compose.foundation.Image(androidx.compose.ui.res.painterResource(R.drawable.logo), "Sortaurus",
        Modifier.size(groesse).clip(RoundedCornerShape(groesse * 0.3f)))
}

// ── Anmeldung ──
@Composable
fun Anmeldung(fertig: () -> Unit) {
    // Willkommen: alle Anbieter gleichrangig – Seafile ist einer davon (früher stand hier nur die Seafile-Anmeldung)
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Spacer(Modifier.height(28.dp))
        Logo(64.dp)
        Text("Willkommen", style = Schrift.anzeige.copy(fontSize = 34.sp, lineHeight = 40.sp), color = Farbe.text, modifier = Modifier.padding(top = 16.dp))
        Text("Verbinde deine erste Cloud. Die Dateien bleiben beim Anbieter – Sortaurus zeigt sie nur an. Weitere Clouds kannst du jederzeit dazunehmen.",
            style = Schrift.text, color = Farbe.leise)
        Spacer(Modifier.height(8.dp))
        SpeicherVerbinden("Cloud verbinden", { if (Konto.verbunden) fertig() }, eingebettet = true)
    }
}

// ── Nach der Anmeldung ──
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun Hauptteil(abmelden: () -> Unit) {
    val c = LocalContext.current
    val scope = rememberCoroutineScope()
    // Seitenstapel je Bereich (angeheftete Sammlungen bekommen ihren eigenen, sobald man sie öffnet)
    val stapelKarte = remember { HashMap<Reiter, androidx.compose.runtime.snapshots.SnapshotStateList<Seite>>() }
    fun stapelVon(r: Reiter) = stapelKarte.getOrPut(r) {
        mutableStateListOf(when {
            r == Reiter.MUSIK -> MusikSeite.Start
            r == Reiter.FOTOS -> FotoSeite.Start
            r == Reiter.VIDEOS -> VideoSeite.Start
            r == Reiter.SAMMLUNGEN -> SammlungSeite.Start
            r == Reiter.OFFLINE -> Seite.OfflineStart
            r == Reiter.FAVORITEN -> Seite.FavoritenStart
            r.sammlung != null -> SammlungSeite.Uebersicht(r.sammlung!!, wurzel = true)
            else -> Seite.Start
        })
    }
    var reiter by remember { mutableStateOf(Bereiche.startReiter()) }
    LaunchedEffect(reiter) { Bereiche.zuletztMerken(reiter) }
    var richtung by remember { mutableIntStateOf(0) }   // 1 vor, -1 zurück, 0 Bereich gewechselt
    var verbindung by remember { mutableStateOf<String?>(null) }   // null = prüft noch
    // Beim Wechsel in einen Bereich einmal nachsehen, ob in seinen Ordnern etwas Neues liegt
    LaunchedEffect(reiter, verbindung) { if (verbindung != null && verbindung != "offline") Pruefen.bereich(c, reiter) }
    var menue by remember { mutableStateOf<Ziel?>(null) }
    var mehrOffen by remember { mutableStateOf(false) }
    var pinsBearbeiten by remember { mutableStateOf(false) }
    val halter = rememberSaveableStateHolder()   // Scrollstand jeder Seite bleibt beim Zurückkommen erhalten

    LaunchedEffect(Unit) { Spieler.verbinden(c) }
    // Nach einem Update einmal zeigen, was neu ist
    val version = remember { runCatching { c.packageManager.getPackageInfo(c.packageName, 0).versionName }.getOrNull() ?: "" }
    // Erster Start: kurze Tour. Wer schon eine ältere Version hatte, bekommt nur die Neuigkeiten (die Tour bleibt unter Konto)
    val bisher = remember { Merker.text("neuigkeiten-gesehen", "") }
    val tourStand = remember { Einfuehrung.stand("tour") }
    // nur bei „nie entschieden“ als gesehen merken – wer sie unter Konto wieder wünscht ("0"), bekommt sie
    LaunchedEffect(Unit) { if (bisher.isNotEmpty() && tourStand.isEmpty() && !Einfuehrung.gesehen("tour")) Einfuehrung.merken("tour") }
    var tour by remember { mutableStateOf(!Einfuehrung.gesehen("tour") && (bisher.isEmpty() || tourStand == "0")) }
    var neuigkeiten by remember { mutableStateOf(version.isNotEmpty() && Neuigkeiten.zeigen(c, version)) }
    if (neuigkeiten) NeuigkeitenBlatt(remember { Neuigkeiten.laden(c) }, version, true) { neuigkeiten = false }
    // Benachrichtigungen (Vorgänge, Speicher, neue Dateien, Kamera-Upload): einmal fragen
    val hinweisErlaubnis = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    LaunchedEffect(Unit) {
        val p = c.getSharedPreferences("app", android.content.Context.MODE_PRIVATE)
        if (android.os.Build.VERSION.SDK_INT >= 33 && !p.getBoolean("hinweiseGefragt", false) &&
            androidx.core.content.ContextCompat.checkSelfPermission(c, android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            p.edit().putBoolean("hinweiseGefragt", true).apply()
            hinweisErlaubnis.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        }
        Hinweise.kanaele(c)
    }
    LaunchedEffect(Unit) {
        verbindung = Konto.verbindungPruefen()
        Musik.ordner.value?.let { MusikNutzer.laden(it); if (verbindung != "offline") Einlesen.beiBedarf(c) }
    }
    val aktuell = stapelVon(reiter)
    fun schluessel(r: Reiter, i: Int, s: Seite) = "${r.name}/$i/${s.schluessel}"
    fun oeffnen(s: Seite) {
        // Audiodateien spielt der Musik-Player (läuft im Hintergrund weiter), Videos der Video-Player
        if (s is Seite.Ansicht && s.q.art == Art.AUDIO) { Spieler.quelleAbspielen(s.q); return }
        if (s is Seite.Ansicht && s.q.art == Art.VIDEO) { VideoAuftrag.datei(c, s.q); return }
        richtung = 1; aktuell += s
    }
    fun musikOeffnen(s: Seite) { richtung = if (reiter == Reiter.MUSIK) 1 else 0; reiter = Reiter.MUSIK; stapelVon(Reiter.MUSIK) += s }
    fun zumAnfang() {
        val st = stapelVon(reiter)
        if (st.size > 1) { richtung = -1; while (st.size > 1) { val i = st.lastIndex; halter.removeState(schluessel(reiter, i, st.removeAt(i))) } }
    }
    fun zurueck() {
        if (aktuell.size > 1) {
            // kam man über „Im Ordner zeigen“ hierher, führt Zurück in den Bereich von vorher
            val herkunft = (aktuell.last() as? Seite.Ordner)?.herkunft?.let { h -> Bereiche.reihenfolge.firstOrNull { it.name == h } }
            richtung = -1; val r = reiter; val i = aktuell.lastIndex; halter.removeState(schluessel(r, i, aktuell.removeAt(i)))
            if (herkunft != null && herkunft != r) { richtung = 0; reiter = herkunft }
        }
    }
    fun reiterWaehlen(r: Reiter) {
        if (r != reiter) {
            // Einstellungen, „Neu“, Ordnerwahl, Konto: beim Verlassen des Bereichs schließen (Ordner, Alben usw. bleiben)
            val alt = stapelVon(reiter)
            while (alt.size > 1 && voruebergehend(alt.last())) { val i = alt.lastIndex; halter.removeState(schluessel(reiter, i, alt.removeAt(i))) }
            richtung = 0; reiter = r; return
        }
        val st = stapelVon(r)   // nochmal tippen: zurück zum Anfang des Bereichs
        if (st.size > 1) { richtung = -1; while (st.size > 1) { val i = st.lastIndex; halter.removeState(schluessel(r, i, st.removeAt(i))) } }
    }
    // Datei öffnen, die gerade aus einer anderen App hochgeladen wurde
    val auftrag = Auftraege.oeffnen.value
    LaunchedEffect(auftrag, verbindung) {
        val (repo, pfad) = auftrag ?: return@LaunchedEffect
        if (verbindung == null) return@LaunchedEffect
        Auftraege.oeffnen.value = null
        runCatching {
            val bib = Api.bibliotheken().first { it.id == repo }
            val ordner = pfad.substringBeforeLast('/').ifEmpty { "/" }
            val e = Api.ordner(repo, ordner).first { !it.ordner && it.name == pfad.substringAfterLast('/') }
            if (Reiter.DATEIEN in Bereiche.sichtbar && reiter != Reiter.DATEIEN) { richtung = 0; reiter = Reiter.DATEIEN }
            stapelVon(reiter) += Seite.Ansicht(Quelle.Fern(bib, pfad, e), ortText(bib.name, ordner))
            richtung = 1
        }.onFailure { Meldungen.zeigen("Datei nicht gefunden: ${it.message}") }
    }
    val sammlungAuftragZurueck = Auftraege.zurSammlung.value
    LaunchedEffect(sammlungAuftragZurueck) {
        val sid = sammlungAuftragZurueck ?: return@LaunchedEffect
        Auftraege.zurSammlung.value = null
        val st = aktuell
        while (st.size > 1 && st.last().let { (it is SammlungSeite.EintragS && it.id == sid) || (it is SammlungSeite.Bearbeiten && it.id == sid) }) {
            richtung = -1; val i = st.lastIndex; halter.removeState(schluessel(reiter, i, st.removeAt(i)))
        }
    }
    // „Im Ordner zeigen“ aus Fotos, Musik, Videos, Sammlungen, Favoriten …: Dateien im Ordner der Datei, Datei hervorgehoben
    val ordnerAuftrag = Auftraege.ordnerZeigen.value
    LaunchedEffect(ordnerAuftrag) {
        val (repo, pfad) = ordnerAuftrag ?: return@LaunchedEffect
        Auftraege.ordnerZeigen.value = null
        if (Kinder.aktiv) return@LaunchedEffect                 // Kindermodus: kein Weg nach „Dateien“
        runCatching {
            val bib = Clouds.alleAblagen().firstOrNull { it.id == repo } ?: Api.bibliotheken().first { it.id == repo }
            val ordner = pfad.trimEnd('/').substringBeforeLast('/').ifEmpty { "/" }
            val von = reiter
            if (von != Reiter.DATEIEN) { richtung = 0; reiter = Reiter.DATEIEN }
            stapelVon(Reiter.DATEIEN) += Seite.Ordner(bib, ordner, hervor = pfad.trimEnd('/').substringAfterLast('/'), herkunft = von.name.takeIf { von != Reiter.DATEIEN })
            richtung = 1
        }.onFailure { Meldungen.zeigen("Ordner nicht gefunden: ${it.message}") }
    }
    // Eintrag einer Sammlung öffnen (Tippen auf eine Fristen-Benachrichtigung)
    val sammlungsAuftrag = Auftraege.eintrag.value
    LaunchedEffect(sammlungsAuftrag) {
        val (sid, eid) = sammlungsAuftrag ?: return@LaunchedEffect
        Auftraege.eintrag.value = null
        if (Sammlungen.nach(sid) == null) return@LaunchedEffect
        val ziel = Bereiche.sichtbar.firstOrNull { it.sammlung == sid } ?: Reiter.SAMMLUNGEN
        richtung = 0; reiter = ziel
        val st = stapelVon(ziel)
        if (ziel.sammlung == null && (st.lastOrNull() as? SammlungSeite.Uebersicht)?.id != sid) st += SammlungSeite.Uebersicht(sid)
        if (eid.isNotEmpty()) st += SammlungSeite.EintragS(sid, eid)
    }
    BackHandler(aktuell.size > 1 || reiter != Bereiche.heim()) {
        when {
            aktuell.size > 1 -> zurueck()
            // als eigener Bereich angeheftete Sammlung: Zurück führt zur Übersicht aller Sammlungen (nicht zum Start-Bereich)
            reiter.sammlung != null -> { richtung = -1; reiter = Reiter.SAMMLUNGEN; val st = stapelVon(Reiter.SAMMLUNGEN)
                while (st.size > 1) { val i = st.lastIndex; halter.removeState(schluessel(Reiter.SAMMLUNGEN, i, st.removeAt(i))) } }
            else -> { richtung = 0; reiter = Bereiche.heim() }
        }
    }

    // Fehler nur melden – eine abgelaufene Anmeldung zeigt die betroffene Cloud selbst an (sonst flöge man bei einem
    // Dropbox-Fehler aus Seafile heraus)
    fun fehler(e: Throwable) { Meldungen.zeigen(Clouds.grund(e)) }
    // Impression abspielen (aus der Benachrichtigung oder gerade erstellt): im Fotos-Bereich, sonst im aktuellen
    val impressionAuftrag = Auftraege.impression.value
    LaunchedEffect(impressionAuftrag) {
        val id = impressionAuftrag ?: return@LaunchedEffect
        Auftraege.impression.value = null
        if (Reiter.FOTOS in Bereiche.sichtbar && reiter != Reiter.FOTOS) { richtung = 0; reiter = Reiter.FOTOS }
        stapelVon(reiter) += FotoSeite.Impression(id); richtung = 1
    }
    // Nach dem Verbinden einer Cloud: in „Dateien“ zu ihr springen
    val neueCloud = Clouds.oeffnen.value
    LaunchedEffect(neueCloud) {
        val id = neueCloud ?: return@LaunchedEffect
        Clouds.oeffnen.value = null
        val r = if (Reiter.DATEIEN in Bereiche.sichtbar) Reiter.DATEIEN else reiter
        richtung = 0; reiter = r
        val st = stapelVon(r)
        while (st.size > 1) { val i = st.lastIndex; halter.removeState(schluessel(r, i, st.removeAt(i))) }
        if (r == Reiter.DATEIEN) { st += Seite.Cloud(id); richtung = 1 }
    }
    val melden: (String) -> Unit = { Meldungen.zeigen(it) }

    val seite = aktuell.last()
    val ziel = schluessel(reiter, aktuell.lastIndex, seite)
    val vollbild = seite is FotoSeite.Vollbild || seite is FotoSeite.Bearbeiten || seite is FotoSeite.Impression
    // Ausgeblendete Bereiche fehlen in der Leiste – außer dem, in dem man gerade ist; mit nur einem Bereich braucht es keine Leiste
    // Kindermodus: nur Musik und Videos
    LaunchedEffect(Kinder.aktiv, reiter) { if (Kinder.aktiv && reiter != Reiter.MUSIK && reiter != Reiter.VIDEOS) { richtung = 0; reiter = Reiter.VIDEOS } }
    val leiste = if (Kinder.aktiv) listOf(Reiter.VIDEOS, Reiter.MUSIK) else Bereiche.reihenfolge.filter { it !in Bereiche.aus || it == reiter }
    BackHandler(mehrOffen) { mehrOffen = false }
    val mitLeiste = seite !is Seite.Ansicht && !vollbild && !Oberflaeche.ohneLeiste && !WindowInsets.isImeVisible

    Box(Modifier.fillMaxSize()) {
    Column(Modifier.fillMaxSize()) {
        // Fotos im Vollbild reichen bis unter die Statusleiste (schwarz); ihre Leisten halten selbst Abstand
        Box(Modifier.weight(1f).fillMaxWidth().then(if (vollbild) Modifier else Modifier.statusBarsPadding())
            .then(if (mitLeiste || vollbild) Modifier else Modifier.navigationBarsPadding().imePadding())) {
            // Angepinnte Ordner: im ganzen Bereich Dateien unten (Start, Clouds, Ordner) – nicht in geöffneten Dateien
            val pinsHier = reiter == Reiter.DATEIEN && (seite is Seite.Start || seite is Seite.Ordner || seite is Seite.Cloud)
            val pins = if (pinsHier) Schnellzugriff.pins() else emptyList()
            AnimatedContent(
                modifier = Modifier.padding(bottom = Schnellzugriff.hoehe("dateien", pins.size)),
                targetState = ziel to seite, contentKey = { it.first }, label = "seite",
                transitionSpec = {
                    val t = 280
                    when (richtung) {
                        1 -> (slideInHorizontally(tween(t, easing = FastOutSlowInEasing)) { it / 4 } + fadeIn(tween(t))) togetherWith
                            (slideOutHorizontally(tween(t, easing = FastOutSlowInEasing)) { -it / 8 } + fadeOut(tween(t / 2)))
                        -1 -> (slideInHorizontally(tween(t, easing = FastOutSlowInEasing)) { -it / 8 } + fadeIn(tween(t))) togetherWith
                            (slideOutHorizontally(tween(t, easing = FastOutSlowInEasing)) { it / 4 } + fadeOut(tween(t / 2)))
                        else -> fadeIn(tween(220)) togetherWith fadeOut(tween(140))
                    }.using(SizeTransform(clip = false))
                },
            ) { (k, s) ->
                halter.SaveableStateProvider(k) {
                    Box(Modifier.fillMaxSize().background(Farbe.grund)) {
                        when (s) {
                            is Seite.Start -> StartSeite(verbindung, ::oeffnen, { menue = it }, ::fehler) { oeffnen(Seite.KontoStart) }
                            is Seite.Ordner -> OrdnerSeite(s, ::oeffnen, ::zurueck, { menue = it }, ::fehler, melden)
                            is Seite.Cloud -> CloudSeite(s.id, ::oeffnen, ::zurueck, { menue = it }, ::fehler, melden)
                            is Seite.Suche -> SucheSeite(s.wort, ::oeffnen, ::zurueck, ::fehler)
                            is Seite.OfflineStart -> OfflineSeite(::oeffnen) { menue = it }
                            is Seite.FavoritenStart -> FavoritenSeite(::oeffnen) { menue = it }
                            is Seite.LokalOrdner -> LokalOrdnerSeite(s, ::oeffnen, ::zurueck)
                            is Seite.KontoStart -> if (Kinder.aktiv) KinderGesperrt(::zurueck) else KontoSeite(verbindung, abmelden, ::zurueck) { oeffnen(Seite.Ueber) }
                            is Seite.Ueber -> UeberSeite(::zurueck)
                            is MusikSeite -> MusikSeiteZeigen(s, ::oeffnen, ::zurueck, ::zumAnfang)
                            is VideoSeite -> VideoSeiteZeigen(s, ::oeffnen, ::zurueck, ::zumAnfang)
                            is SammlungSeite -> SammlungSeiteZeigen(s, ::oeffnen, ::zurueck, ::zumAnfang)
                            is FotoSeite -> FotoSeiteZeigen(s, ::oeffnen, ::zurueck, ::zumAnfang)
                            is Seite.Ansicht -> BetrachterSeite(s.q, s.unter, ::zurueck, melden) {
                                val q = s.q
                                menue = if (q is Quelle.Fern) Ziel(q.bib, q.bib.id, q.bib.name, q.pfad, false, q)
                                        else Ziel(null, "", "", q.name, false, q)
                            }
                        }
                    }
                }
            }
            if (pinsHier) AngepinntLeiste("dateien", pins.map { m ->
                LeistenEintrag(m.schluessel, m.titel, { RundKachel(if (m.pfad.trimEnd('/').isEmpty()) Symbole.Bibliothek else Symbole.Ordner, Api.anbieter(m.repo)) }) {
                    val b = Clouds.alleAblagen().firstOrNull { it.id == m.repo } ?: Bibliothek(m.repo, m.repoName, false, 0, 0, false, false)
                    oeffnen(Seite.Ordner(b, m.pfad.ifEmpty { "/" }))
                }
            }, Modifier.align(Alignment.BottomCenter)) { pinsBearbeiten = true }
            // Beim ersten Besuch eines Bereichs: ein paar Tipps (nicht über geöffneten Dateien)
            if (seite !is Seite.Ansicht && !vollbild) BereichTipps(reiter.name, Modifier.align(Alignment.BottomCenter))
            // im Vollbild (ohne Leiste) über der Gestenleiste des Systems, sonst fängt Android das Antippen ab
            MeldungsLeiste(Modifier.align(Alignment.BottomCenter).then(if (vollbild) Modifier.navigationBarsPadding() else Modifier))
        }
        if (mitLeiste && Spieler.aktuell.value != null) MiniSpieler()
        // Ausgeblendete Bereiche fehlen in der Leiste – außer dem, in dem man gerade ist; mit nur einem Bereich braucht es keine Leiste
        AnimatedVisibility(mitLeiste && leiste.size > 1, enter = expandVertically(expandFrom = Alignment.Top), exit = shrinkVertically(shrinkTowards = Alignment.Top)) {
            UntereLeiste(reiter, leiste, mehrOffen, { mehrOffen = !mehrOffen }) { mehrOffen = false; reiterWaehlen(it) }
        }
    }
    if (mehrOffen && mitLeiste) MehrMenue(reiter, Bereiche.aufteilen(leiste).second, { mehrOffen = false }) { mehrOffen = false; reiterWaehlen(it) }
    if (tour || Einfuehrung.tourJetzt.value) EinfuehrungTour { tour = false; Einfuehrung.tourJetzt.value = false }
    // Vollbild-Player über allem
    AnimatedVisibility(Spieler.offen.value, enter = slideInVertically(tween(320)) { it } + fadeIn(), exit = slideOutVertically(tween(260)) { it } + fadeOut()) {
        Box(Modifier.fillMaxSize()) {
            VollSpieler(::musikOeffnen)
            // Meldungen (z. B. Wiedergabefehler) auch über dem Player zeigen
            MeldungsLeiste(Modifier.align(Alignment.BottomCenter).navigationBarsPadding())
        }
    }
    }

    menue?.let { z ->
        // „Im Ordner zeigen“ überall, wo man nicht schon im Ordner steht (Favoriten, Offline, Suche, geöffnete Datei, Angepinnt …)
        AktionenBlatt(z, { menue = null }, imOrdnerZeigen = seite !is Seite.Ordner && seite !is Seite.Cloud) { aktion ->
            menue = null
            scope.launch {
                try {
                    when (aktion) {
                        "offline" -> {
                            Meldungen.zeigen("Wird aufs Handy geholt …")
                            Offline.hinzufuegen(Favorit(z.repo, z.repoName, z.pfad, z.ordner))
                            Offline.meldung.value?.let { Meldungen.zeigen(it) }
                        }
                        "nicht-offline" -> {
                            val f = z.fav ?: Offline.favoriten.first { it.repo == z.repo && it.pfad == z.pfad }
                            Offline.entfernen(f); Meldungen.zeigen("Nicht mehr offline")
                        }
                        "teilen" -> teilen(c, Api.freigabeLink(z.repo, if (z.ordner) z.pfad.trimEnd('/') + "/" else z.pfad))
                        "senden" -> DateiAktionen.teilen(c, listOf(z.objekt()))
                        "andere" -> z.quelle?.let { q -> inAndererAppOeffnen(c, alsDatei(c, q) { Meldungen.zeigen(it) })?.let { Meldungen.zeigen(it) } }
                        "umbenennen" -> z.umbenennen?.invoke()
                        "herunterladen" -> DateiAktionen.herunterladen(c, listOf(z.objekt()))
                        "kopieren" -> DateiAktionen.zielWahl.value = DateiAktionen.ZielAuftrag(listOf(z.objekt()), false)
                        "verschieben" -> DateiAktionen.zielWahl.value = DateiAktionen.ZielAuftrag(listOf(z.objekt()), true)
                        "umbenennen1" -> DateiAktionen.umbenennen.value = z.objekt()
                        "loeschen" -> DateiAktionen.loeschenFrage.value = listOf(z.objekt())
                        "bildbearbeiten" -> (z.quelle as? Quelle.Fern)?.let { q ->
                            val k = Fotos.eintrag("${z.repo}:${z.pfad}")?.schluessel ?: LoseFotos.merken(z.repo, z.pfad, q.eintrag)
                            oeffnen(FotoSeite.Bearbeiten(k))
                        }
                        "favorit" -> Meldungen.zeigen(if (Schnellzugriff.favoritUmschalten(Merkpunkt.von(z))) "„${z.name}“ ist jetzt ein Favorit" else "„${z.name}“ ist kein Favorit mehr")
                        "anpinnen" -> Meldungen.zeigen(if (Schnellzugriff.pinUmschalten(Merkpunkt.von(z))) "„${z.name}“ angepinnt" else "„${z.name}“ gelöst")
                        "beobachten" -> Meldungen.zeigen(if (Beobachtet.umschalten(c, z.objekt())) "„${z.name}“ wird beobachtet" else "„${z.name}“ nicht mehr beobachtet")
                    }
                } catch (e: Exception) { fehler(e) }
            }
        }
    }
    DateiAktionenFenster()
    if (pinsBearbeiten) Schnellzugriff.pins().let { pins ->
        PinsBearbeiten("Angepinnte Ordner", pins.map { it.titel }, { pinsBearbeiten = false },
            nachVorn = { i -> Schnellzugriff.pinsSetzen(pins.toMutableList().apply { add(i - 1, removeAt(i)) }) },
            loesen = { i -> Schnellzugriff.pinsSetzen(pins.filterIndexed { j, _ -> j != i }); if (pins.size <= 1) pinsBearbeiten = false })
    }
    // Screenshot ergänzen (aus der Benachrichtigung): kleines Fenster mit den Feldern der Sammlung
    Auftraege.kurz.value?.let { (sid, eid) ->
        LaunchedEffect(sid) { Sammlungen.nach(sid)?.let { runCatching { Sammlungen.aktualisieren(it) } } }
        KurzEintragFenster(sid, eid, { Auftraege.kurz.value = null }) { Auftraege.eintrag.value = sid to eid }
    }
}

// Untere Leiste mit den sichtbaren Bereichen; der gewählte bekommt eine violette Kapsel und ein gefülltes Symbol.
// Ab 6 Bereichen: 4 vorn, ganz rechts „Mehr“ (öffnet die übrigen nach oben)
@Composable
fun UntereLeiste(reiter: Reiter, leiste: List<Reiter> = Reiter.entries, mehrOffen: Boolean = false, mehr: () -> Unit = {}, waehlen: (Reiter) -> Unit) {
    val haptik = LocalHapticFeedback.current
    val (vorn, uebrige) = Bereiche.aufteilen(leiste)
    Column(Modifier.fillMaxWidth().background(Farbe.flaeche)) {
        if (!Thema.dunkel) Box(Modifier.fillMaxWidth().height(1.dp).background(Farbe.rand))
        Row(Modifier.fillMaxWidth().navigationBarsPadding().height(80.dp), verticalAlignment = Alignment.CenterVertically) {
            vorn.forEach { r ->
                val (aus, voll) = reiterSymbole(r)
                LeistenPlatz(aus, voll, r.titel, r == reiter && !mehrOffen) { haptik.performHapticFeedback(HapticFeedbackType.TextHandleMove); waehlen(r) }
            }
            if (uebrige.isNotEmpty()) LeistenPlatz(Symbole.MehrBereiche, Symbole.MehrBereiche, "Mehr", mehrOffen || reiter in uebrige) {
                haptik.performHapticFeedback(HapticFeedbackType.TextHandleMove); mehr()
            }
        }
    }
}

@Composable
private fun RowScope.LeistenPlatz(aus: androidx.compose.ui.graphics.vector.ImageVector, voll: androidx.compose.ui.graphics.vector.ImageVector,
                                  titel: String, an: Boolean, onClick: () -> Unit) {
    Column(Modifier.weight(1f).fillMaxHeight().antippen(federn = false, onClick = onClick),
        verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        val hg by animateColorAsState(if (an) Farbe.akzentFlaeche else Color.Transparent, tween(220), label = "reiter")
        val breite by animateDpAsState(if (an) 64.dp else 36.dp, tween(260, easing = FastOutSlowInEasing), label = "kapsel")
        Box(Modifier.width(64.dp).height(32.dp), contentAlignment = Alignment.Center) {
            Box(Modifier.width(breite).height(32.dp).clip(CircleShape).background(hg))
            Icon(if (an) voll else aus, null, tint = if (an) Farbe.aufAkzentFlaeche else Farbe.leise, modifier = Modifier.size(24.dp))
        }
        // lange Namen („Sammlungen“) werden etwas kleiner statt umzubrechen
        androidx.compose.foundation.text.BasicText(titel,
            style = Schrift.mini.copy(fontWeight = if (an) FontWeight.Bold else FontWeight.SemiBold, color = if (an) Farbe.text else Farbe.leise),
            maxLines = 1, softWrap = false,
            autoSize = androidx.compose.foundation.text.TextAutoSize.StepBased(minFontSize = 8.sp, maxFontSize = 12.sp, stepSize = 0.5.sp),
            modifier = Modifier.padding(top = 4.dp, start = 2.dp, end = 2.dp))
    }
}

// „Mehr“: die übrigen Bereiche (bis 5) als Bubbles über dem Knopf – gleiten nacheinander von unten hoch (wie bei Google Notizen)
@Composable
fun MehrMenue(reiter: Reiter, liste: List<Reiter>, schliessen: () -> Unit, waehlen: (Reiter) -> Unit) {
    var da by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { da = true }
    val abdunkeln by animateFloatAsState(if (da) 0.35f else 0f, tween(220), label = "mehr-grund")
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = abdunkeln)).pointerInput(Unit) { detectTapGestures { schliessen() } }) {
        Column(Modifier.align(Alignment.BottomEnd).navigationBarsPadding().padding(end = 14.dp, bottom = 92.dp),
            horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            liste.forEachIndexed { i, r ->
                val an = r == reiter
                val (aus, voll) = reiterSymbole(r)
                val nr = liste.size - 1 - i                     // die unterste Bubble kommt zuerst
                // eigene Animation (verschieben, einblenden, wachsen) – AnimatedVisibility hätte die Schatten unten abgeschnitten
                val fort = remember { androidx.compose.animation.core.Animatable(0f) }
                LaunchedEffect(Unit) { kotlinx.coroutines.delay(nr * 45L); fort.animateTo(1f, tween(280, easing = FastOutSlowInEasing)) }
                run {
                    Row(Modifier.graphicsLayer {
                        alpha = fort.value; translationY = (1f - fort.value) * 64.dp.toPx()
                        scaleX = 0.7f + 0.3f * fort.value; scaleY = scaleX; transformOrigin = androidx.compose.ui.graphics.TransformOrigin(1f, 1f)
                    }.antippen(form = CircleShape, federn = true) { waehlen(r) }, verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(r.titel, style = Schrift.zeile.copy(fontWeight = if (an) FontWeight.Bold else FontWeight.SemiBold), color = Farbe.text, maxLines = 1,
                            modifier = Modifier.shadow(6.dp, CircleShape).clip(CircleShape).background(Farbe.flaeche).padding(horizontal = 16.dp, vertical = 9.dp))
                        Box(Modifier.size(54.dp).shadow(8.dp, CircleShape).clip(CircleShape).background(if (an) Farbe.akzent else Farbe.akzentFlaeche),
                            contentAlignment = Alignment.Center) {
                            Icon(if (an) voll else aus, r.titel, tint = if (an) Farbe.aufAkzent else Farbe.aufAkzentFlaeche, modifier = Modifier.size(26.dp))
                        }
                    }
                }
            }
        }
    }
}

// Aktionen für eine Datei, einen Ordner oder eine Bibliothek – als Blatt von unten
@Composable
fun AktionenBlatt(z: Ziel, schliessen: () -> Unit, imOrdnerZeigen: Boolean = false, waehlen: (String) -> Unit) {
    val istOffline = Offline.ist(z.repo, z.pfad) || z.fav != null
    Blatt(schliessen) {
        val ort = when {
            z.fav != null -> "Offline · " + ortText(z.fav.repoName, z.pfad.substringBeforeLast('/'))
            z.repo.isEmpty() -> null
            z.pfad.trimEnd('/').isEmpty() -> "Bibliothek"
            else -> ortText(z.repoName, z.pfad.trimEnd('/').substringBeforeLast('/'))
        }
        BlattKopf(z.name, ort) {
            if (z.bib != null && z.pfad.trimEnd('/').isEmpty()) BibKachel(z.bib) else TypKachel(if (z.ordner) Art.ORDNER else Art.von(z.name))
        }
        if (z.umbenennen != null) BlattPunkt(Symbole.Bearbeiten, "Mehrere umbenennen", unter = "Suchen & Ersetzen, Nummerieren, Datum") { waehlen("umbenennen") }
        if (imOrdnerZeigen && z.repo.isNotEmpty() && z.pfad.trimEnd('/').isNotEmpty())
            BlattPunkt(Symbole.OrdnerOffen, "Im Ordner zeigen", unter = ort) { schliessen(); Auftraege.imOrdnerZeigen(z.repo, z.pfad) }
        if (z.repo.isNotEmpty() && z.fav == null) {
            if (istOffline) BlattPunkt(Symbole.Offline, "Nicht mehr offline", Farbe.rot) { waehlen("nicht-offline") }
            else BlattPunkt(Symbole.Herunterladen, "Offline verfügbar machen", unter = "Auf dem Handy speichern, geht auch ohne Netz") { waehlen("offline") }
        }
        if (z.fav != null) BlattPunkt(Symbole.Offline, "Nicht mehr offline", Farbe.rot) { waehlen("nicht-offline") }
        if (z.fav != null && z.repo.isNotEmpty()) BlattPunkt(Symbole.Herunterladen, "Herunterladen", unter = "In den Download-Ordner des Handys") { waehlen("herunterladen") }
        if (!z.ordner && z.repo.isNotEmpty()) BlattPunkt(Symbole.Teilen, "Datei senden", unter = "Mail, Messenger … – die Datei selbst") { waehlen("senden") }
        if (z.repo.isNotEmpty()) BlattPunkt(Symbole.Link, "Freigabelink teilen", unter = "Nur ein Link zum Herunterladen") { waehlen("teilen") }
        if (!z.ordner && z.quelle != null) BlattPunkt(Symbole.AndereApp, "In anderer App öffnen") { waehlen("andere") }
        // Bildbearbeitung für jede Bilddatei (nicht nur im Fotobereich)
        if (!z.ordner && z.quelle is Quelle.Fern && Art.von(z.name) == Art.BILD && z.bib?.nurLesen != true)
            BlattPunkt(Symbole.Bearbeiten, "Bild bearbeiten", unter = "Verbessern, Zuschneiden, Anpassen, Filter, Markieren") { waehlen("bildbearbeiten") }
        // Dateien und Ordner in der Cloud: herunterladen, kopieren, verschieben, umbenennen, beobachten, löschen
        if (z.repo.isNotEmpty() && z.fav == null) {
            val wurzel = z.pfad.trimEnd('/').isEmpty()
            val schreibbar = z.bib?.nurLesen != true
            BlattPunkt(Symbole.Herunterladen, "Herunterladen", unter = if (z.ordner) "Als ZIP in den Download-Ordner" else "In den Download-Ordner des Handys") { waehlen("herunterladen") }
            if (!wurzel) BlattPunkt(Symbole.Kopieren, "Kopieren …", unter = "In einen anderen Ordner – auch in eine andere Cloud") { waehlen("kopieren") }
            if (!wurzel && schreibbar) {
                BlattPunkt(Symbole.Verschieben, "Verschieben …") { waehlen("verschieben") }
                BlattPunkt(Symbole.Bearbeiten, "Umbenennen") { waehlen("umbenennen1") }
            }
            val fav = Schnellzugriff.istFavorit(z.repo, z.pfad)
            BlattPunkt(if (fav) Symbole.Stern else Symbole.SternLeer, if (fav) "Aus den Favoriten" else "Zu den Favoriten", unter = if (fav) null else "Im Bereich „Favoriten“ immer griffbereit") { waehlen("favorit") }
            if (z.ordner) {
                val pin = Schnellzugriff.istPin(z.repo, z.pfad)
                BlattPunkt(Symbole.Anheften, if (pin) "Nicht mehr anpinnen" else "Anpinnen", unter = if (pin) null else "Unten in „Dateien“, mit dem Daumen erreichbar") { waehlen("anpinnen") }
            }
            if (z.ordner) {
                val beob = Beobachtet.ist(z.repo, z.pfad)
                BlattPunkt(Symbole.Glocke, if (beob) "Nicht mehr beobachten" else "Beobachten", unter = if (beob) null else "Benachrichtigung, wenn neue Dateien dazukommen") { waehlen("beobachten") }
            }
            if (!wurzel && schreibbar) BlattPunkt(Symbole.Loeschen, "Löschen", Farbe.rot) { waehlen("loeschen") }
        }
    }
}

// ── Start: Marke, Suche, Verbindung, Clouds ──
@Composable
fun StartSeite(verbindung: String?, oeffnen: (Seite) -> Unit, menue: (Ziel) -> Unit, fehler: (Throwable) -> Unit, kontoZeigen: () -> Unit) {
    val scope = rememberCoroutineScope()
    val clouds = Clouds.liste()
    var cloudMenue by remember { mutableStateOf<Cloud?>(null) }
    var entsperren by remember { mutableStateOf<Bibliothek?>(null) }
    var standardWahl by remember { mutableStateOf(false) }
    var bibWahl by remember { mutableStateOf<Cloud?>(null) }          // Seafile: Bibliothek für Neues wählen
    var neueBib by remember { mutableStateOf<Cloud?>(null) }
    var neuIn by remember { mutableStateOf<Pair<Bibliothek, Cloud>?>(null) }
    var neuBlatt by remember { mutableStateOf(false) }

    LaunchedEffect(verbindung, Konten.liste.size) {
        if (verbindung != null) { Clouds.alleLaden(frisch = 30_000); Zwischenspeicher.bibliotheken = Clouds.alleAblagen() }
    }
    // „Neu“: in der Standard-Cloud; ist keine festgelegt (und mehrere da), erst fragen. Seafile: jedes Mal die Bibliothek wählen.
    fun neu(std: Cloud? = Clouds.standard()) {
        when {
            std == null -> standardWahl = true
            std.anbieter == Anbieter.SEAFILE -> bibWahl = std
            else -> {
                val b = Clouds.stand[std.id]?.einzeln(std.anbieter)
                if (b == null || b.nurLesen) Meldungen.zeigen("„${std.name}“ ist gerade nicht erreichbar") else { neuIn = b to std; neuBlatt = true }
            }
        }
    }
    fun cloudOeffnen(c: Cloud) = oeffnen(Seite.Cloud(c.id))

    Aktualisieren({ Konto.verbindungPruefen(); Clouds.alleLaden(); Zwischenspeicher.bibliotheken = Clouds.alleAblagen() }) {
        StartInhalt(clouds, Clouds.stand, verbindung, suchen = { oeffnen(Seite.Suche(it)) }, oeffnenCloud = ::cloudOeffnen,
            cloudAktionen = { cloudMenue = it }, erneut = { c -> scope.launch { Clouds.laden(c.id) } }, kontoZeigen = kontoZeigen,
            oeffnenEintrag = { m ->
                when {
                    m.e == null && m.bib.verschluesselt -> entsperren = m.bib
                    m.ordner -> oeffnen(Seite.Ordner(m.bib, m.pfad))
                    m.e!!.art == Art.AUDIO -> Spieler.ordnerAbspielen(m.bib.id, "/", Clouds.stand[m.cloud.id]?.wurzel ?: listOf(m.e), m.e.name)
                    else -> oeffnen(Seite.Ansicht(Quelle.Fern(m.bib, m.pfad, m.e), ortText(m.bib.name, "/")))
                }
            },
            eintragAktionen = { m -> menue(Ziel(m.bib, m.bib.id, m.bib.name, m.pfad, m.ordner, m.e?.takeIf { !it.ordner }?.let { Quelle.Fern(m.bib, m.pfad, it) })) },
            neu = if (clouds.isNotEmpty()) ({ neu() }) else null,
)
    }

    if (standardWahl) StandardWahlFenster(clouds, { standardWahl = false }) { standardWahl = false; neu() }
    bibWahl?.let { c ->
        BibliothekWahlFenster(c, { bibWahl = null }, neueBibliothek = { bibWahl = null; neueBib = c }) { b -> bibWahl = null; neuIn = b to c; neuBlatt = true }
    }
    neuIn?.let { (b, c) ->
        NeuAktionen(b, "/", b.name, if (c.anbieter == Anbieter.SEAFILE) "Bibliothek in „${c.name}“" else "Standard-Cloud · ${c.unter}", neuBlatt,
            { neuBlatt = false }, Zwischenspeicher.ordner["${b.id}:/"]?.map { it.name } ?: emptyList(), oeffnen) { scope.launch { Clouds.laden(c.id) } }
    }
    neueBib?.let { c ->
        AnlegenFenster("Neue Bibliothek", Symbole.BibliothekNeu, "Ein eigener Bereich in „${c.name}“ – zum Beispiel für Musik, Fotos oder Dokumente.", "Name der Bibliothek",
            Clouds.stand[c.id]?.bibs?.map { it.name } ?: emptyList(), { neueBib = null }, anlegen = { n -> Api.bibliothekNeu(n, c.id) }) { n, id ->
            neueBib = null
            scope.launch { Clouds.laden(c.id) }
            val b = Bibliothek(id, n, false, 0, System.currentTimeMillis() / 1000, false, false)
            Meldungen.zeigen("Bibliothek „$n“ angelegt", "Öffnen") { oeffnen(Seite.Ordner(b, "/")) }
        }
    }
    cloudMenue?.let { c -> CloudMenue(c, { cloudMenue = null }, oeffnen = { cloudOeffnen(c) }) }
    entsperren?.let { b -> EntsperrenDialog(b, { entsperren = null }) { entsperren = null; oeffnen(Seite.Ordner(b, "/")) } }
}

// Reine Oberfläche der Startseite (auch für den Emulator-Test).
// „Getrennt“: je Cloud eine Zeile (Füllstand, Zustand). „Zusammen“: oberste Ebene aller Clouds gemischt, mit Anbieter-Zeichen.
@Composable
fun StartInhalt(clouds: List<Cloud>, staende: Map<String, CloudStand>, verbindung: String?, suchen: (String) -> Unit,
                oeffnenCloud: (Cloud) -> Unit, cloudAktionen: (Cloud) -> Unit, erneut: (Cloud) -> Unit, kontoZeigen: () -> Unit,
                oeffnenEintrag: (MischEintrag) -> Unit = {}, eintragAktionen: (MischEintrag) -> Unit = {}, neu: (() -> Unit)? = null,
                unten: Dp = 0.dp, leiste: @Composable BoxScope.() -> Unit = {}) {
    var wort by rememberSaveable { mutableStateOf("") }
    val belegt by produceState(-1L, Offline.favoriten.size) { value = withContext(Dispatchers.IO) { Offline.belegt() } }
    val zusammen = !Konten.getrennt.value && clouds.size > 1
    val standard = if (clouds.size > 1) Konten.standard.value else null
    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = unten + if (neu != null) 112.dp else 32.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            item(key = "kopf") {
                Column {
                    Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 16.dp, top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Logo(36.dp)
                        Text("Sortaurus", style = Schrift.titel.copy(fontSize = 22.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.4).sp),
                            color = Farbe.text, modifier = Modifier.padding(start = 10.dp).weight(1f))
                        ThemaKnopf()
                        Box(Modifier.size(42.dp).antippen(form = CircleShape, onClick = kontoZeigen).background(Farbe.akzentFlaeche), contentAlignment = Alignment.Center) {
                            Text((Konto.benutzer.ifBlank { Konten.liste.firstOrNull()?.benutzer ?: "" }).firstOrNull()?.uppercase() ?: "?",
                                style = Schrift.zeile.copy(fontWeight = FontWeight.Bold), color = Farbe.aufAkzentFlaeche)
                        }
                    }
                    Text("Deine Dateien", style = Schrift.anzeige.copy(fontSize = 32.sp), color = Farbe.text, modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 22.dp))
                    Box(Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp)
                        .then(if (Thema.dunkel) Modifier else Modifier.shadow(10.dp, CircleShape, ambientColor = Color(0x22141420), spotColor = Color(0x22141420)))) {
                        Feld(wort, { wort = it }, if (clouds.size > 1) "In allen Clouds suchen" else "In allen Bibliotheken suchen", symbol = Symbole.Suchen,
                            hintergrund = Farbe.flaeche, form = CircleShape, aktion = ImeAction.Search, onAktion = { if (wort.isNotBlank()) suchen(wort.trim()) })
                    }
                    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        val ok = clouds.count { staende[it.id]?.let { s -> s.fehler == null && s.bibs != null } == true }
                        val kaputt = clouds.count { staende[it.id]?.fehler != null }
                        val (text, punkt) = when {
                            verbindung == null || (ok == 0 && kaputt == 0 && clouds.isNotEmpty()) -> "Verbinde …" to Farbe.orange
                            clouds.isNotEmpty() && kaputt == clouds.size -> "Keine Verbindung" to Farbe.rot
                            kaputt > 0 -> "$ok von ${clouds.size} Clouds erreichbar" to Farbe.orange
                            Konto.angemeldet && Konto.imHeimnetz -> "Zuhause verbunden" to Farbe.gruen
                            Konto.angemeldet -> "Unterwegs verbunden" to Farbe.gruen
                            else -> "Verbunden" to Farbe.gruen
                        }
                        Chip(text, punkt = punkt, hintergrund = Farbe.flaeche)
                        if (belegt > 0) Chip("${groesseText(belegt)} offline", symbol = Symbole.Herunterladen, hintergrund = Farbe.flaeche, farbe = Farbe.leise)
                    }
                    AbschnittTitel(if (zusammen) "Alle Clouds" else if (clouds.size == 1) "Cloud" else "Clouds", Modifier.padding(top = 6.dp)) {
                        Text("${clouds.size}", style = Schrift.klein, color = Farbe.leise)
                    }
                }
            }
            when {
                clouds.isEmpty() -> item(key = "leer") {
                    Leer(Symbole.Wolke, "Keine Cloud verbunden", "Unter „Konto“ verbindest du Seafile, Dropbox, Google Drive, OneDrive, Nextcloud und mehr.")
                }
                !zusammen -> clouds.forEachIndexed { i, c ->
                    val auf = c.id in Clouds.aufgeklappt
                    val st = staende[c.id]
                    // oberste Ebene: Seafile-Bibliotheken bzw. Ordner im Hauptverzeichnis (Dateien bleiben in der Cloud-Seite)
                    val unten = if (!auf || st == null) emptyList() else {
                        val eine = st.einzeln(c.anbieter)
                        if (eine != null) (st.wurzel ?: emptyList()).filter { it.ordner && !it.name.startsWith(".") }.map { MischEintrag(c, eine, it) }
                        else (st.bibs ?: emptyList()).map { MischEintrag(c, it, null) }
                    }.sortedBy { it.name.lowercase() }
                    item(key = "c:" + c.id) {
                        // Antippen klappt nur auf/zu (geladene Cloud); erst ein Ordner darunter öffnet sich. Die Cloud-Seite selbst: ⋮ → „Öffnen“
                        CloudZeile(c, st, c.id == standard, if (auf && unten.isNotEmpty()) gruppenForm(0, 2) else gruppenForm(i, clouds.size),
                            onClick = { if (st?.bibs != null && st.fehler == null) Clouds.aufklappen(c.id, !auf) else oeffnenCloud(c) }, onLang = { cloudAktionen(c) }, erneut = { erneut(c) },
                            auf = if (st?.bibs != null) auf else null, klappen = { Clouds.aufklappen(c.id, !auf) })
                    }
                    if (auf) itemsIndexed(unten, key = { _, m -> "u:${c.id}:${m.bib.id}:${m.pfad}" }) { j, m ->
                        Box(Modifier.padding(start = 20.dp)) {
                            Zeile(m.name, if (m.e == null) groesseText(m.bib.groesse) else datumText(m.e.geaendert), gruppenForm(j + 1, unten.size + 1),
                                onClick = { oeffnenEintrag(m) }, onLang = { eintragAktionen(m) }, markiert = Offline.ist(m.bib.id, m.pfad)) {
                                if (m.e == null) BibKachel(m.bib, 40.dp) else TypKachel(Art.ORDNER, 40.dp, 20.dp)
                            }
                        }
                    }
                    if (auf && st?.bibs != null && unten.isEmpty()) item(key = "l:" + c.id) {
                        Box(Modifier.padding(start = 20.dp)) { Hinweis("Keine Ordner in „${c.name}“.") }
                    }
                }
                else -> {
                    // Clouds, die gerade nicht da sind (Fehler oder noch nie geladen), stehen als eigene Zeile oben – nichts fehlt still
                    // … ebenso leere Clouds (sonst fiele eine leere Dropbox in der gemischten Liste einfach weg)
                    val offen = clouds.filter { c -> staende[c.id].let { it == null || it.fehler != null || it.bibs == null ||
                        it.bibs.isEmpty() || (it.einzeln(c.anbieter) != null && it.wurzel.orEmpty().none { e -> !e.name.startsWith(".") }) } }
                    if (offen.isNotEmpty()) itemsIndexed(offen, key = { _, c -> "x:" + c.id }) { i, c ->
                        CloudZeile(c, staende[c.id], false, gruppenForm(i, offen.size), onClick = { oeffnenCloud(c) }, onLang = { cloudAktionen(c) }, erneut = { erneut(c) })
                    }
                    val misch = mischListe(clouds.filter { it !in offen || staende[it.id]?.bibs != null }, staende)
                    if (misch.isEmpty() && offen.isEmpty()) item(key = "mleer") { Leer(Symbole.OrdnerOffen, "Noch nichts da", "Tippe auf „Neu“, um etwas anzulegen.") }
                    itemsIndexed(misch, key = { _, m -> "m:${m.bib.id}:${m.pfad}" }) { i, m ->
                        val unter = buildList {
                            add(m.cloud.name)
                            if (m.e == null) { if (m.bib.nurLesen) add("nur lesen"); add(groesseText(m.bib.groesse)) }
                            else if (!m.ordner) add(groesseText(m.e.groesse))
                            datumText(m.e?.geaendert ?: m.bib.geaendert).takeIf { it.isNotEmpty() }?.let { add(it) }
                        }.joinToString(" · ")
                        Box(Modifier.padding(top = if (i == 0 && offen.isNotEmpty()) 12.dp else 0.dp)) {
                            Zeile(m.name, unter, gruppenForm(i, misch.size), onClick = { oeffnenEintrag(m) }, onLang = { eintragAktionen(m) },
                                markiert = Offline.ist(m.bib.id, m.pfad)) {
                                MitAnbieter(m.cloud.anbieter) { if (m.e == null) BibKachel(m.bib) else TypKachel(m.e.art) }
                            }
                        }
                    }
                }
            }
        }
        leiste()
        if (neu != null) SchwebeKnopf("Neu", Symbole.Plus, Modifier.align(Alignment.BottomEnd).padding(bottom = unten), onClick = neu)
    }
}

@Composable
fun EntsperrenDialog(b: Bibliothek, schliessen: () -> Unit, offen: () -> Unit) {
    val scope = rememberCoroutineScope()
    var kennwort by remember { mutableStateOf("") }
    var meldung by remember { mutableStateOf<String?>(null) }
    fun oeffnen() { if (kennwort.isNotEmpty()) scope.launch { runCatching { Api.entsperren(b.id, kennwort) }.onSuccess { offen() }.onFailure { meldung = it.message } } }
    Fenster(schliessen, "Bibliothek entsperren", Symbole.Schloss, "„${b.name}“ ist verschlüsselt. Gib das Kennwort der Bibliothek ein.") {
        Feld(kennwort, { kennwort = it }, "Kennwort der Bibliothek", autofokus = true, geheim = true, tastatur = KeyboardType.Password, symbol = Symbole.Schloss,
            aktion = ImeAction.Go, onAktion = { oeffnen() })
        meldung?.let { Text(it, style = Schrift.klein, color = Farbe.rot) }
        FensterKnoepfe {
            Knopf("Abbrechen", art = KnopfArt.TEXT, onClick = schliessen)
            Knopf("Öffnen", art = KnopfArt.HAUPT, aktiv = kennwort.isNotEmpty()) { oeffnen() }
        }
    }
}

// Schwebender Hauptknopf unten rechts; rückt hoch, solange eine Meldung unten steht
@Composable
fun SchwebeKnopf(text: String, symbol: ImageVector, modifier: Modifier = Modifier, aktiv: Boolean = true, laeuft: Boolean = false, onClick: () -> Unit) {
    val hoch by animateDpAsState(if (Meldungen.aktuell.value != null) 76.dp else 0.dp, tween(250), label = "fab")
    Row(modifier.padding(end = 16.dp, bottom = 16.dp + hoch)
        .then(if (Thema.dunkel) Modifier.shadow(10.dp, RoundedCornerShape(20.dp)) else Modifier.shadow(8.dp, RoundedCornerShape(20.dp), spotColor = Color(0x553A2DC4)))
        .heightIn(min = 58.dp).antippen(aktiv, RoundedCornerShape(20.dp), onClick = onClick).background(Farbe.akzent)
        .padding(start = 18.dp, end = 22.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        if (laeuft) Kreisel(22.dp, Farbe.aufAkzent) else Icon(symbol, null, tint = Farbe.aufAkzent, modifier = Modifier.size(24.dp))
        Text(text, style = Schrift.knopf.copy(fontWeight = FontWeight.Bold), color = Farbe.aufAkzent)
    }
}

private fun anzahlText(n: Int) = when (n) { 0 -> "Leer"; 1 -> "1 Element"; else -> "$n Elemente" }

// ── Ordner auf dem Server ──
@Composable
fun OrdnerSeite(s: Seite.Ordner, oeffnen: (Seite) -> Unit, zurueck: () -> Unit, menue: (Ziel) -> Unit,
                fehler: (Throwable) -> Unit, melden: (String) -> Unit) {
    val c = LocalContext.current
    val scope = rememberCoroutineScope()
    val cacheSchluessel = "${s.bib.id}:${s.pfad}"
    var eintraege by remember(s) { mutableStateOf(Zwischenspeicher.ordner[cacheSchluessel]) }
    var neuLaden by remember { mutableIntStateOf(0) }
    var ansicht by remember(s) { mutableStateOf(Ansichten.fuer(cacheSchluessel)) }
    fun ansichtAendern(a: Ansicht) { ansicht = a; Ansichten.setzen(cacheSchluessel, a) }
    var umbenennen by remember(s) { mutableStateOf(false) }
    var umbenennenNur by remember(s) { mutableStateOf<Set<String>?>(null) }     // aus der Mehrfachauswahl: nur diese Dateien
    var packen by remember(s) { mutableStateOf<List<Objekt>?>(null) }
    var umbenennenStand by remember(s) { mutableStateOf<String?>(null) }
    var rueckgaengig by remember(s) { mutableStateOf<List<Pair<String, String>>>(emptyList()) }   // gilt, solange man im Ordner bleibt
    var neuBlatt by remember(s) { mutableStateOf(false) }
    var ladeFehler by remember(s) { mutableStateOf<String?>(null) }      // ein Fehler ist kein leerer Ordner
    // Mehrfachauswahl: Namen der gewählten Einträge; lange drücken beginnt, Antippen wählt weitere
    var auswahl by remember(s) { mutableStateOf(setOf<String>()) }
    androidx.activity.compose.BackHandler(auswahl.isNotEmpty()) { auswahl = emptySet() }

    fun umbenennenStarten(paare: List<Pair<String, String>>, zurueckDrehen: Boolean) {
        scope.launch {
            umbenennenStand = if (zurueckDrehen) "Mache rückgängig …" else "Benenne um …"
            val (erledigt, fehlerGrund) = umbenennenAusfuehren(s.bib.id, s.pfad, paare) { n, g ->
                umbenennenStand = (if (zurueckDrehen) "Mache rückgängig … " else "Benenne um … ") + "$n von $g"
            }
            umbenennenStand = null
            if (zurueckDrehen) {
                rueckgaengig = rueckgaengig.filter { (a, n) -> erledigt.none { it.first == a && it.second == n } }
                melden(if (fehlerGrund == null) "Rückgängig gemacht" else "Nur ${erledigt.size} von ${paare.size} zurück: ${fehlerGrund.message}")
            } else {
                rueckgaengig = erledigt.map { (a, n) -> n to a }
                umbenennen = false
                if (fehlerGrund != null) melden("Nur ${erledigt.size} von ${paare.size} umbenannt: ${fehlerGrund.message}")
            }
            neuLaden++
        }
    }

    // neu laden: beim Öffnen, nach eigenen Änderungen und wenn ein Vorgang (Kopieren, Hochladen …) fertig ist
    LaunchedEffect(s, neuLaden, Vorgaenge.fertig.intValue) {
        runCatching { Api.ordner(s.bib.id, s.pfad) }
            .onSuccess { eintraege = it; Zwischenspeicher.ordner[cacheSchluessel] = it; ladeFehler = null }
            .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it; ladeFehler = Clouds.grund(it) }
    }

    // Vollbild-Werkzeug: untere Leiste so lange ausblenden
    DisposableEffect(umbenennen) { Oberflaeche.ohneLeiste = umbenennen; onDispose { Oberflaeche.ohneLeiste = false } }
    if (umbenennen) {
        UmbenennenWerkzeug(if (s.pfad == "/") s.bib.name else s.pfad.trimEnd('/').substringAfterLast('/'),
            (eintraege ?: emptyList()).filter { e -> umbenennenNur?.let { e.name in it } ?: true }, ansicht.sortierung, umbenennenStand,
            { umbenennen = false; umbenennenNur = null }, ausfuehren = { umbenennenStarten(it, false) },
            repo = s.bib.id, ordnerPfad = s.pfad)
        return
    }

    val titel = if (s.pfad == "/") s.bib.name else s.pfad.trimEnd('/').substringAfterLast('/')
    val cloud = Clouds.nach(Clouds.von(s.bib.id))
    val ueber = if (s.pfad != "/") ortText(s.bib.name, s.pfad.trimEnd('/').substringBeforeLast('/'))
        else if (cloud == null || cloud.anbieter == Anbieter.SEAFILE) "Bibliothek" + (cloud?.takeIf { Clouds.liste().size > 1 }?.let { " · ${it.name}" } ?: "")
        else cloud.unter
    val liste = eintraege
    fun objekte() = (liste ?: emptyList()).filter { it.name in auswahl }.map { Objekt(s.bib.id, s.bib.name, s.pfad.trimEnd('/') + "/" + it.name, it.ordner) }
    // Beim Scrollen bleibt oben eine schmale Leiste stehen; ist etwas gewählt, ist sie die Bearbeitungsleiste
    val auswahlLeiste = @Composable {
            DateiAuswahlLeiste(auswahl.size, liste?.size ?: 0, s.bib.nurLesen,
                alle = { auswahl = if (auswahl.size == liste?.size) emptySet() else liste?.map { it.name }?.toSet() ?: emptySet() },
                beenden = { auswahl = emptySet() }) { aktion ->
                val l = objekte(); auswahl = emptySet()
                when (aktion) {
                    "kopieren" -> DateiAktionen.zielWahl.value = DateiAktionen.ZielAuftrag(l, false)
                    "verschieben" -> DateiAktionen.zielWahl.value = DateiAktionen.ZielAuftrag(l, true)
                    "herunterladen" -> DateiAktionen.herunterladen(c, l)
                    "teilen" -> DateiAktionen.teilen(c, l)
                    "packen" -> packen = l
                    "offline" -> DateiAktionen.offline(c, l)
                    "loeschen" -> DateiAktionen.loeschenFrage.value = l
                    "umbenennen" -> {
                        val dateien = l.filter { !it.ordner }
                        if (dateien.size == 1 && l.size == 1) DateiAktionen.umbenennen.value = dateien[0]       // eine Datei: einfacher Dialog
                        else if (dateien.isEmpty()) DateiAktionen.umbenennen.value = l.firstOrNull()            // ein Ordner
                        else { umbenennenNur = dateien.map { it.pfad.substringAfterLast('/') }.toSet(); umbenennen = true }
                    }
                }
            }
    }
    val ordnerMenue = {
        val hatDateien = liste?.any { !it.ordner } == true
        menue(Ziel(s.bib, s.bib.id, s.bib.name, s.pfad, true, null, umbenennen = if (!s.bib.nurLesen && hatDateien) ({ umbenennen = true }) else null))
    }
    val schmal = @Composable {
        if (auswahl.isNotEmpty()) auswahlLeiste()
        else SchmaleLeiste(titel, ueber, zurueck) { RundKnopf(Symbole.Mehr, "Ordnermenü", onClick = ordnerMenue) }
    }
    val kopf = @Composable {
        Column {
            if (auswahl.isNotEmpty()) auswahlLeiste()
            else GrossKopf(titel, ueber, liste?.let { anzahlText(it.size) + if (s.bib.nurLesen) " · nur lesen" else "" }, zurueck) {
                RundKnopf(Symbole.Mehr, "Ordnermenü") {
                    val hatDateien = liste?.any { !it.ordner } == true
                    menue(Ziel(s.bib, s.bib.id, s.bib.name, s.pfad, true, null,
                        umbenennen = if (!s.bib.nurLesen && hatDateien) ({ umbenennen = true }) else null))
                }
            }
            when {
                umbenennenStand != null -> Band(umbenennenStand!!, Symbole.Abgleichen, Farbe.orange, Farbe.orangeFlaeche)
                rueckgaengig.isNotEmpty() -> Band(if (rueckgaengig.size == 1) "1 Datei umbenannt" else "${rueckgaengig.size} Dateien umbenannt",
                    Symbole.OfflineFertig, Farbe.gruen, Farbe.gruenFlaeche) {
                    Knopf("Rückgängig", art = KnopfArt.TEXT, symbol = Symbole.Rueckgaengig) { umbenennenStarten(rueckgaengig, true) }
                }
            }
            Vorgaenge.liste.firstOrNull()?.let { v -> Band("${v.titel} · ${v.stand.value}", Symbole.Abgleichen, Farbe.akzent, Farbe.akzentFlaeche, fortschritt = v.anteil.value) }
            // Liste vom letzten Mal, aber gerade nicht erreichbar: sagen, nicht so tun, als wäre alles aktuell
            if (ladeFehler != null && liste != null) Band("Nicht aktuell: $ladeFehler", Symbole.Offline, Farbe.orange, Farbe.orangeFlaeche) {
                NeuAnmeldenKnopf(Clouds.nach(Clouds.von(s.bib.id)), ladeFehler) { ladeFehler = null; neuLaden++ }
            }
            if (s.pfad == "/" && cloud != null) Clouds.stand[cloud.id]?.vorladen?.let { Band("Lese den Ordnerbaum … ${it.substringAfter("… ")}", Symbole.Abgleichen, Farbe.akzent, Farbe.akzentFlaeche) }
            AnsichtLeiste(ansicht, ::ansichtAendern)
        }
    }
    Aktualisieren({ val neu = Api.ordner(s.bib.id, s.pfad); eintraege = neu; Zwischenspeicher.ordner[cacheSchluessel] = neu }) {
        when {
            liste == null && ladeFehler != null -> Column(Modifier.fillMaxSize()) {
                kopf()
                Leer(Symbole.Fehler, "Ordner nicht geladen", ladeFehler, Farbe.rot, Farbe.rotFlaeche) {
                    Knopf("Erneut versuchen", art = KnopfArt.HAUPT, symbol = Symbole.Abgleichen) { ladeFehler = null; neuLaden++ }
                    NeuAnmeldenKnopf(Clouds.nach(Clouds.von(s.bib.id)).takeIf { it?.anbieter in OAUTH_ANBIETER }, ladeFehler) { ladeFehler = null; neuLaden++ }
                }
            }
            liste == null -> Column {
                kopf()
                if (s.pfad == "/") Band("Lade „${s.bib.name}“ …", Symbole.Abgleichen, Farbe.akzent, Farbe.akzentFlaeche)
                LadeZeilen()
            }
            liste.isEmpty() -> Column(Modifier.fillMaxSize()) {
                kopf()
                Leer(Symbole.OrdnerOffen, "Dieser Ordner ist leer", if (s.bib.nurLesen) null else "Tippe auf „Neu“, um einen Ordner anzulegen oder Dateien hochzuladen.")
            }
            else -> OrdnerInhalt(liste.map { e ->
                val pfad = s.pfad.trimEnd('/') + "/" + e.name
                val q = if (e.ordner) null else Quelle.Fern(s.bib, pfad, e)
                Element(e.name, e.ordner, e.groesse, e.geaendert, Vorschau.fuer(s.bib, pfad, e),
                    markiert = Offline.ist(s.bib.id, pfad) || (!e.ordner && Offline.lokal(s.bib.id, pfad) != null),
                    onClick = {
                        when {
                            auswahl.isNotEmpty() -> auswahl = if (e.name in auswahl) auswahl - e.name else auswahl + e.name
                            e.ordner -> oeffnen(Seite.Ordner(s.bib, pfad))
                            e.art == Art.AUDIO -> Spieler.ordnerAbspielen(s.bib.id, s.pfad, liste, e.name)
                            else -> oeffnen(Seite.Ansicht(q!!, ortText(s.bib.name, s.pfad)))
                        }
                    },
                    onLang = { auswahl = if (e.name in auswahl) auswahl - e.name else auswahl + e.name },
                    onMenue = { menue(Ziel(s.bib, s.bib.id, s.bib.name, pfad, e.ordner, q)) },
                    gewaehlt = if (auswahl.isEmpty()) null else e.name in auswahl)
            }, ansicht, kopf, hervor = s.hervor, oben = schmal) { ansichtAendern(ansicht.copy(sortierung = it)) }
        }
        if (!s.bib.nurLesen && auswahl.isEmpty() && liste != null) SchwebeKnopf("Neu", Symbole.Plus, Modifier.align(Alignment.BottomEnd)) { neuBlatt = true }
    }
    NeuAktionen(s.bib, s.pfad, titel, ueber, neuBlatt, { neuBlatt = false }, liste?.map { it.name } ?: emptyList(), oeffnen) { neuLaden++ }
    packen?.let { l -> PackenFenster(l, Ablage(s.bib.id, s.bib.name, s.pfad).takeIf { !s.bib.nurLesen }) { packen = null; neuLaden++ } }
}

// ── Suche über alle (nicht verschlüsselten) Bibliotheken ──
@Composable
fun SucheSeite(wort: String, oeffnen: (Seite) -> Unit, zurueck: () -> Unit, fehler: (Throwable) -> Unit) {
    var eingabe by rememberSaveable(wort) { mutableStateOf(wort) }
    var gesucht by rememberSaveable(wort) { mutableStateOf(wort) }
    var treffer by remember(gesucht) { mutableStateOf<List<Treffer>?>(null) }
    var stand by remember(gesucht) { mutableStateOf("Suche …") }
    LaunchedEffect(gesucht) {
        runCatching {
            val alle = mutableListOf<Treffer>()
            val bibs = Api.bibliotheken().filter { !it.verschluesselt }
            for ((i, b) in bibs.withIndex()) {
                stand = "Suche in ${b.name} (${i + 1} von ${bibs.size}) …"
                runCatching { alle += Api.suchen(b, gesucht) }
            }
            alle
        }.onSuccess { treffer = it }.onFailure { fehler(it); treffer = emptyList() }
    }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(start = 8.dp, end = 16.dp, top = 8.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            RundKnopf(Symbole.Zurueck, "Zurück", onClick = zurueck)
            Feld(eingabe, { eingabe = it }, "Suchen", Modifier.padding(start = 4.dp), symbol = Symbole.Suchen, hintergrund = Farbe.flaeche, form = CircleShape,
                aktion = ImeAction.Search, onAktion = { if (eingabe.isNotBlank()) gesucht = eingabe.trim() })
        }
        val t = treffer
        when {
            t == null -> Column { Hinweis(stand); LadeZeilen(4) }
            t.isEmpty() -> Leer(Symbole.NichtsGefunden, "Nichts gefunden", "Gesucht wird in den Datei- und Ordnernamen aller Bibliotheken.")
            else -> LazyColumn(contentPadding = innen, verticalArrangement = Arrangement.spacedBy(3.dp)) {
                item { Hinweis(if (t.size == 1) "1 Treffer für „$gesucht“" else "${t.size} Treffer für „$gesucht“") }
                itemsIndexed(t) { i, x ->
                    val name = x.pfad.trimEnd('/').substringAfterLast('/')
                    val art = if (x.ordner) Art.ORDNER else Art.von(name)
                    val ort = ortText(x.bibliothek.name, x.pfad.trimEnd('/').substringBeforeLast('/'))
                    Zeile(name, if (x.ordner) ort else "$ort · ${groesseText(x.groesse)}", gruppenForm(i, t.size), onClick = {
                        if (x.ordner) oeffnen(Seite.Ordner(x.bibliothek, x.pfad))
                        else oeffnen(Seite.Ansicht(Quelle.Fern(x.bibliothek, x.pfad, Eintrag(name, false, x.groesse, 0, "")), ort))
                    }, onLang = if (x.ordner) null else ({ Auftraege.imOrdnerZeigen(x.bibliothek.id, x.pfad) })) { TypKachel(art) }
                }
            }
        }
    }
}

// ── Offline: was auf dem Handy liegt ──
@Composable
fun OfflineSeite(oeffnen: (Seite) -> Unit, menue: (Ziel) -> Unit) {
    val scope = rememberCoroutineScope()
    val laeuft = Offline.laeuft.value
    val belegt by produceState(-1L, Offline.favoriten.size, laeuft) { value = withContext(Dispatchers.IO) { Offline.belegt() } }
    val dreh = rememberInfiniteTransition(label = "abgleich")
    val winkel by dreh.animateFloat(0f, -360f, infiniteRepeatable(tween(1100, easing = LinearEasing), RepeatMode.Restart), label = "winkel")
    val favs = Offline.favoriten.toList()
    Aktualisieren({ if (favs.isNotEmpty() && !Offline.laeuft.value) Offline.abgleichen() }) {
    LazyColumn(Modifier.fillMaxSize(), contentPadding = innen, verticalArrangement = Arrangement.spacedBy(3.dp)) {
        item(key = "kopf") {
            Column(Modifier.padding(bottom = 12.dp)) {
                GrossKopf("Offline", unter = Offline.meldung.value ?: if (belegt > 0 && favs.isNotEmpty()) "${groesseText(belegt)} auf dem Handy" else null) {
                    RundKnopf(Symbole.Abgleichen, "Jetzt abgleichen", Modifier.graphicsLayer { rotationZ = if (laeuft) winkel else 0f },
                        aktiv = !laeuft && favs.isNotEmpty(), hintergrund = Farbe.flaeche) { scope.launch { Offline.abgleichen() } }
                    KontoKnopf(oeffnen)
                }
            }
        }
        if (favs.isEmpty()) item(key = "leer") {
            Box(Modifier.padding(top = 32.dp)) {
                Leer(Symbole.Herunterladen, "Noch nichts offline",
                    "Tippe bei einer Datei oder einem Ordner auf ⋮ und wähle „Offline verfügbar machen“. Dann ist sie auch ohne Netz da.")
            }
        }
        else itemsIndexed(favs, key = { _, f -> f.schluessel }) { i, f ->
            val lokal = Offline.datei(f.repo, f.pfad)
            val ort = ortText(f.repoName, f.pfad.trimEnd('/').substringBeforeLast('/'))
            Zeile(f.name, ort + if (!lokal.exists()) " · noch nicht geladen" else "", gruppenForm(i, favs.size),
                onClick = {
                    if (!lokal.exists()) return@Zeile
                    if (f.ordner) oeffnen(Seite.LokalOrdner(f, lokal)) else oeffnen(Seite.Ansicht(Quelle.Lokal(lokal), "Offline · $ort"))
                },
                onLang = { menue(Ziel(null, f.repo, f.repoName, f.pfad, f.ordner, if (f.ordner || !lokal.exists()) null else Quelle.Lokal(lokal), f)) },
                markiert = lokal.exists()) { TypKachel(if (f.ordner) Art.ORDNER else Art.von(f.name)) }
        }
    }
    }
}

@Composable
fun LokalOrdnerSeite(s: Seite.LokalOrdner, oeffnen: (Seite) -> Unit, zurueck: () -> Unit) {
    val inhalt = remember(s) {
        (s.ordner.listFiles()?.toList() ?: emptyList()).filter { !it.name.endsWith(".teil") }
    }
    val ansichtSchluessel = "lokal:${s.ordner.path}"
    var ansicht by remember(s) { mutableStateOf(Ansichten.fuer(ansichtSchluessel)) }
    fun ansichtAendern(a: Ansicht) { ansicht = a; Ansichten.setzen(ansichtSchluessel, a) }
    val kopf = @Composable {
        Column {
            GrossKopf(s.ordner.name, "Offline · ${s.fav.repoName}", anzahlText(inhalt.size), zurueck)
            AnsichtLeiste(ansicht, ::ansichtAendern)
        }
    }
    if (inhalt.isEmpty()) Column(Modifier.fillMaxSize()) { kopf(); Leer(Symbole.OrdnerOffen, "Dieser Ordner ist leer") }
    else OrdnerInhalt(inhalt.map { d ->
        Element(d.name, d.isDirectory, if (d.isDirectory) 0 else d.length(), d.lastModified() / 1000, Vorschau.fuer(d), markiert = false,
            onClick = {
                when {
                    d.isDirectory -> oeffnen(Seite.LokalOrdner(s.fav, d))
                    Art.von(d.name) == Art.AUDIO -> Spieler.lokalAbspielen(inhalt, d)
                    else -> oeffnen(Seite.Ansicht(Quelle.Lokal(d), "Offline · ${s.fav.repoName}"))
                }
            },
            onLang = null)
    }, ansicht, kopf) { ansichtAendern(ansicht.copy(sortierung = it)) }
}

// ── Konto: wer, wie verbunden, Erscheinungsbild, Abmelden ──
@Composable
fun KontoSeite(verbindung: String?, abmelden: () -> Unit, zurueck: (() -> Unit)? = null, ueber: () -> Unit = {}) {
    val c = LocalContext.current
    var fragen by remember { mutableStateOf(false) }
    val belegt by produceState(-1L, Offline.favoriten.size) { value = withContext(Dispatchers.IO) { Offline.belegt() } }
    val version = remember { runCatching { c.packageManager.getPackageInfo(c.packageName, 0).versionName }.getOrNull() ?: "" }
    var absturz by remember { mutableStateOf(Absturz.bericht(c) != null) }
    var seafileAnmelden by remember { mutableStateOf(false) }
    var ordnerWahl by remember { mutableStateOf<Pair<String, (Ablage) -> Unit>?>(null) }
    var neuigkeitenZeigen by remember { mutableStateOf(false) }
    if (neuigkeitenZeigen) NeuigkeitenBlatt(remember { Neuigkeiten.laden(c) }, version, false) { neuigkeitenZeigen = false }
    ordnerWahl?.let { (t, w) ->
        androidx.compose.ui.window.Dialog({ ordnerWahl = null }, androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
            Box(Modifier.fillMaxSize().background(Farbe.grund).statusBarsPadding().navigationBarsPadding()) {
                OrdnerWaehler(t, null, { ordnerWahl = null }, verb = "festlegen") { a -> ordnerWahl = null; w(a); Meldungen.zeigen("Gespeichert: ${a.name}") }
            }
        }
    }
    if (seafileAnmelden) SeafileVerbindenFenster({ seafileAnmelden = false }) { id -> Clouds.oeffnen.value = id; Clouds.vorladen(id) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { GrossKopf("Konto", zurueck = zurueck, obenLeiste = zurueck != null) }
        // Verbindung: jede Cloud gleich – Name, Zustand, bei Seafile mit Heimnetz-Adresse auch, welche gerade benutzt wird
        item {
            Karte {
                Text("Verbindung", style = Schrift.abschnitt, color = Farbe.text)
                if (verbindung == "offline") InfoZeile(Symbole.Offline, "Keine Verbindung", "Offline-Dateien gehen weiter", Farbe.rot)
                Clouds.liste().forEach { cl ->
                    val st = Clouds.stand[cl.id]
                    val (sym, farbe) = when {
                        st == null || st.laedt -> Symbole.Abgleichen to Farbe.orange
                        st.fehler != null -> Symbole.Offline to Farbe.rot
                        else -> Symbole.OfflineFertig to Farbe.gruen
                    }
                    val wie = when {
                        st?.fehler != null -> st.fehler
                        cl.haupt && Konto.heim.isNotBlank() -> if (Konto.imHeimnetz) "Heimnetz · ${Konto.heim.substringAfter("://")}" else "Server-Adresse · ${Konto.basis.substringAfter("://")}"
                        else -> cl.unter.ifBlank { cl.anbieter.titel }
                    }
                    InfoZeile(sym, cl.name, wie ?: "", farbe)
                }
                InfoZeile(Symbole.Speicher, "Offline auf dem Handy", if (belegt >= 0) groesseText(belegt) else "–", Farbe.akzent)
            }
        }
        item {
            Karte {
                Text("Erscheinungsbild", style = Schrift.abschnitt, color = Farbe.text)
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Erscheinung.entries.forEach { e ->
                        val an = Thema.wahl.value == e
                        Row(Modifier.fillMaxWidth().antippen(form = RoundedCornerShape(16.dp), federn = false) { Thema.setzen(e) }
                            .background(if (an) Farbe.akzentFlaeche else Color.Transparent).padding(horizontal = 12.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                            Icon(when (e) { Erscheinung.AUTO -> Symbole.Automatisch; Erscheinung.HELL -> Symbole.Hell; Erscheinung.DUNKEL -> Symbole.Dunkel }, null,
                                tint = if (an) Farbe.aufAkzentFlaeche else Farbe.leise, modifier = Modifier.size(22.dp))
                            Column(Modifier.weight(1f)) {
                                Text(e.titel, style = Schrift.zeile.copy(fontWeight = FontWeight.Medium), color = if (an) Farbe.aufAkzentFlaeche else Farbe.text)
                                if (e == Erscheinung.AUTO) Text("Wie beim Handy eingestellt", style = Schrift.klein, color = if (an) Farbe.aufAkzentFlaeche else Farbe.leise)
                            }
                            if (an) Icon(Symbole.Haken, null, tint = Farbe.aufAkzentFlaeche, modifier = Modifier.size(22.dp))
                        }
                    }
                }
            }
        }
        item { SperreKarte() }
        item { SpeicherKarte() }
        item { KontenKarte() }
        item { DateienEinstellungen() }
        item { StandardordnerKarte { t, w -> ordnerWahl = t to w } }
        item {
            Karte(Modifier.antippen(form = RoundedCornerShape(24.dp), federn = false) { neuigkeitenZeigen = true }) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Neuigkeiten", style = Schrift.abschnitt, color = Farbe.text)
                        Text("Version $version – was die letzten Updates gebracht haben", style = Schrift.klein, color = Farbe.leise)
                    }
                    Icon(Symbole.Rechts, null, tint = Farbe.leise, modifier = Modifier.size(22.dp))
                }
            }
        }
        item {
            Karte(Modifier.antippen(form = RoundedCornerShape(24.dp), federn = false) { Einfuehrung.alleZuruecksetzen() }) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Einführungen erneut ansehen", style = Schrift.abschnitt, color = Farbe.text)
                        Text("Tour und Tipps in den Bereichen noch einmal zeigen", style = Schrift.klein, color = Farbe.leise)
                    }
                    Icon(Symbole.Info, null, tint = Farbe.leise, modifier = Modifier.size(22.dp))
                }
            }
        }
        item { BereicheKarte() }
        item {
            Karte(Modifier.antippen(form = RoundedCornerShape(24.dp), federn = false) { ueber() }) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Über Sortaurus", style = Schrift.abschnitt, color = Farbe.text)
                        Text("Version, Quellcode, Datenschutz, Lizenzen", style = Schrift.klein, color = Farbe.leise)
                    }
                    Icon(Symbole.Rechts, null, tint = Farbe.leise, modifier = Modifier.size(22.dp))
                }
            }
        }
        item {
            Text("Sortaurus $version\nSchrift Plus Jakarta Sans (SIL Open Font License) · Symbole Material Symbols (Apache 2.0)\n" +
                "Wiedergabe AndroidX Media3 (Apache 2.0) · Tondecoder FFmpeg (LGPL 2.1, github.com/FFmpeg/FFmpeg)\n" +
                "Filminfos von TMDB. This product uses the TMDB API but is not endorsed or certified by TMDB.\n" +
                "Ortsnamen: GeoNames (CC BY 4.0) · Photon von komoot, © OpenStreetMap-Mitwirkende (ODbL)\n" +
                "Karte: MapLibre (BSD) · Kartendaten OpenFreeMap, © OpenMapTiles, © OpenStreetMap-Mitwirkende (ODbL)\n" +
                "Musik der Impressions: gemeinfreie Aufnahmen (CC0/Public Domain) von Musopen u. a. über Wikimedia Commons",
                style = Schrift.mini.copy(fontWeight = FontWeight.Medium), color = Farbe.leise, textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 12.dp))
        }
        // Nach einem Absturz: Bericht bleibt hier abrufbar, bis man ihn löscht
        if (absturz) item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                Knopf("Absturzbericht teilen", art = KnopfArt.TEXT, symbol = Symbole.Teilen) { Absturz.teilen(c) }
                Knopf("Löschen", art = KnopfArt.TEXT) { Absturz.verwerfen(c); absturz = false }
            }
        }
    }
    if (fragen) Fenster({ fragen = false }, "Abmelden?", Symbole.Abmelden,
        "Offline gespeicherte Dateien bleiben auf dem Handy. Zum erneuten Anmelden brauchst du dein Kennwort.") {
        FensterKnoepfe {
            Knopf("Abbrechen", art = KnopfArt.TEXT) { fragen = false }
            Knopf("Abmelden", art = KnopfArt.GEFAHR) { fragen = false; abmelden() }
        }
    }
}

@Composable
private fun InfoZeile(symbol: ImageVector, titel: String, unter: String, farbe: Color) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Box(Modifier.size(40.dp).clip(CircleShape).background(farbe.copy(alpha = 0.15f)), contentAlignment = Alignment.Center) {
            Icon(symbol, null, tint = farbe, modifier = Modifier.size(22.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(titel, style = Schrift.zeile.copy(fontWeight = FontWeight.Medium), color = Farbe.text)
            Text(unter, style = Schrift.klein, color = Farbe.leise, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
