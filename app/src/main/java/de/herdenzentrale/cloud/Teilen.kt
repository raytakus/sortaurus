package de.herdenzentrale.cloud

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentLinkedQueue

// ── Teilen in Sortaurus: Dateien und Texte aus anderen Apps in die Cloud legen oder gleich in Sortaurus öffnen ──

// Ein Ablageort in der Cloud
data class Ablage(val repo: String, val repoName: String, val pfad: String) {
    val schluessel get() = "$repo:${pfad.trimEnd('/').ifEmpty { "/" }}"
    val name get() = pfad.trimEnd('/').substringAfterLast('/').ifEmpty { repoName }
    val ort get() = if (pfad.trimEnd('/').isNotEmpty()) ortText(repoName, pfad.trimEnd('/').substringBeforeLast('/', ""))
        else Clouds.nach(Clouds.von(repo))?.let { c -> if (c.anbieter == Anbieter.SEAFILE) "Bibliothek · ${c.name}" else c.unter } ?: "Bibliothek"
    val kennung get() = "ablage-" + kurzHash(schluessel)
    fun json(): JSONObject = JSONObject().put("r", repo).put("n", repoName).put("p", pfad)
    companion object { fun aus(o: JSONObject) = Ablage(o.getString("r"), o.getString("n"), o.getString("p")) }
}

// Zuletzt benutzte Ablageorte – erscheinen oben im Teilen-Blatt und als Direktziele im Teilen-Menü von Android
object Ablagen {
    const val KATEGORIE = "de.herdenzentrale.cloud.ABLAGE"
    val zuletzt = mutableStateListOf<Ablage>()
    private var prefs: SharedPreferences? = null

    fun laden(c: Context) {
        if (prefs != null) return
        val p = c.applicationContext.getSharedPreferences("teilen", Context.MODE_PRIVATE).also { prefs = it }
        zuletzt.clear()
        runCatching { val a = JSONArray(p.getString("zuletzt", "[]")); for (i in 0 until a.length()) zuletzt += Ablage.aus(a.getJSONObject(i)) }
    }

    fun merken(c: Context, a: Ablage) {
        zuletzt.removeAll { it.schluessel == a.schluessel }
        zuletzt.add(0, a)
        while (zuletzt.size > 6) zuletzt.removeAt(zuletzt.lastIndex)
        speichern(); direktziele(c)
    }

    fun vergessen(c: Context, a: Ablage) { zuletzt.removeAll { it.schluessel == a.schluessel }; speichern(); direktziele(c) }

    private fun speichern() = prefs?.edit()?.putString("zuletzt", JSONArray().apply { zuletzt.forEach { put(it.json()) } }.toString())?.apply()

    // Direktes Teilen (Android 10+): die vier letzten Ablagen als Ziele im Teilen-Menü
    fun direktziele(c: Context) {
        val app = c.applicationContext
        runCatching {
            val symbol = IconCompat.createWithResource(app, R.drawable.kurzwahl_ordner)
            val liste = zuletzt.take(4).mapIndexed { i, a ->
                ShortcutInfoCompat.Builder(app, a.kennung)
                    .setShortLabel(a.name).setLongLabel("${a.name} · ${a.repoName}")
                    .setIcon(symbol).setRank(i).setLongLived(true).setCategories(setOf(KATEGORIE))
                    .setIntent(Intent(Intent.ACTION_DEFAULT).setClass(app, TeilenActivity::class.java))
                    .build()
            }
            ShortcutManagerCompat.setDynamicShortcuts(app, liste)
        }.onFailure { android.util.Log.w("CloudTeilen", "Direktziele", it) }
    }

    fun ausDirektziel(kennung: String?): Ablage? = kennung?.let { k -> zuletzt.firstOrNull { it.kennung == k } }
}

// Was geteilt wurde
data class GeteilteDatei(val uri: Uri, val name: String, val groesse: Long, val mime: String?) {
    val art get() = Art.von(name)
}

class Geteilt(val dateien: List<GeteilteDatei>, val text: String?, val betreff: String?, val ziel: Ablage?, val ansehen: Boolean) {
    val leer get() = dateien.isEmpty() && text.isNullOrBlank()
    val groesse get() = dateien.sumOf { it.groesse.coerceAtLeast(0) }

    companion object {
        // Geteilte Datei lesen – bei Fotos und Videos aus dem Medienspeicher im Original (mit Ortsangaben), wenn Sortaurus darf.
        // Ohne die Berechtigung „Medien-Standort“ setzt Android die GPS-Werte beim Weitergeben auf null.
        // Google Fotos verpackt die Medien-Adresse in seine eigene („…/content%3A%2F%2Fmedia%2F…/ORIGINAL/…“) – die wird ausgepackt.
        fun original(c: Context, uri: Uri): Uri? {
            if (Build.VERSION.SDK_INT < 29) return null
            if (ContextCompat.checkSelfPermission(c, android.Manifest.permission.ACCESS_MEDIA_LOCATION) != PackageManager.PERMISSION_GRANTED) return null
            val medien = when {
                uri.authority == android.provider.MediaStore.AUTHORITY -> uri
                else -> Regex("content%3A%2F%2Fmedia%2F[^/]+").find(uri.toString())?.value?.let { Uri.parse(Uri.decode(it)) }
            } ?: return null
            return runCatching { android.provider.MediaStore.setRequireOriginal(medien) }.getOrNull()
        }

        fun oeffnen(c: Context, uri: Uri): java.io.InputStream {
            original(c, uri)?.let { o -> runCatching { c.contentResolver.openInputStream(o) }.getOrNull()?.let { return it } }
            return c.contentResolver.openInputStream(uri) ?: throw java.io.FileNotFoundException(uri.toString())
        }

        // Hat Android die Ortsangaben genullt? (GPS-Block da, Werte 0) – nur Fotos, liest den Dateianfang
        fun ortEntfernt(c: Context, d: GeteilteDatei): Boolean = runCatching {
            if (d.art != Art.BILD) return false
            val kopf = oeffnen(c, d.uri).use { s -> val b = ByteArray(131_072); var n = 0; while (n < b.size) { val r = s.read(b, n, b.size - n); if (r < 0) break; n += r }; b.copyOf(n) }
            FotoExif.lesen(Puffer(kopf, d.groesse, null))?.ortEntfernt == true
        }.getOrDefault(false)

        fun aus(c: Context, i: Intent?): Geteilt {
            if (i == null) return Geteilt(emptyList(), null, null, null, false)
            val uris: List<Uri> = when (i.action) {
                Intent.ACTION_SEND -> listOfNotNull(IntentCompat.getParcelableExtra(i, Intent.EXTRA_STREAM, Uri::class.java))
                Intent.ACTION_SEND_MULTIPLE -> IntentCompat.getParcelableArrayListExtra(i, Intent.EXTRA_STREAM, Uri::class.java) ?: emptyList()
                Intent.ACTION_VIEW, Intent.ACTION_EDIT -> listOfNotNull(i.data)
                else -> emptyList()
            }
            val dateien = uris.distinct().map { info(c, it) }
            // Text nur, wenn keine Datei dabei ist (Bilder-Apps schicken oft eine Bildunterschrift mit)
            val text = if (dateien.isEmpty()) i.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString() else null
            val ziel = Ablagen.ausDirektziel(i.getStringExtra(ShortcutManagerCompat.EXTRA_SHORTCUT_ID))
            return Geteilt(dateien, text, i.getStringExtra(Intent.EXTRA_SUBJECT), ziel, i.action == Intent.ACTION_VIEW || i.action == Intent.ACTION_EDIT)
        }

        private fun info(c: Context, uri: Uri): GeteilteDatei {
            var name: String? = null
            var groesse = -1L
            runCatching {
                c.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cur ->
                    if (cur.moveToFirst()) {
                        cur.getColumnIndex(OpenableColumns.DISPLAY_NAME).takeIf { it >= 0 && !cur.isNull(it) }?.let { name = cur.getString(it) }
                        cur.getColumnIndex(OpenableColumns.SIZE).takeIf { it >= 0 && !cur.isNull(it) }?.let { groesse = cur.getLong(it) }
                    }
                }
            }
            val mime = runCatching { c.contentResolver.getType(uri) }.getOrNull()
            val n = sauber(name ?: uri.lastPathSegment?.substringAfterLast('/') ?: "Datei").let { n ->
                // ohne Endung: aus dem Dateityp ergänzen (z. B. Bilder aus Messengern)
                if ('.' in n || mime == null) n else n + "." + (android.webkit.MimeTypeMap.getSingleton().getExtensionFromMimeType(mime) ?: "bin")
            }
            return GeteilteDatei(uri, n, groesse, mime)
        }

        // Dateinamen, die Seafile annimmt
        fun sauber(name: String): String = name.replace(Regex("[\\\\/:*?\"<>|\\u0000-\\u001f]"), "_").trim().trim('.').take(200).ifBlank { "Datei" }
    }
}

// Name einer Notiz aus dem geteilten Text: Betreff, sonst erste Zeile, sonst Datum
fun notizName(text: String, betreff: String?): String {
    val roh = betreff?.takeIf { it.isNotBlank() } ?: text.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }?.let { z ->
        // nur ein Link: Name aus der Adresse
        if (z.startsWith("http://") || z.startsWith("https://")) Uri.parse(z).host?.removePrefix("www.") ?: z else z
    }
    val n = Geteilt.sauber((roh ?: "").replace(": ", " – ").take(60)).trimEnd('.', ' ')
    return if (n.isBlank() || n == "Datei") "Notiz " + SimpleDateFormat("yyyy-MM-dd HH.mm", Locale.GERMANY).format(Date()) else n
}

class TeilenActivity : ComponentActivity() {
    private val auftrag = mutableStateOf<Geteilt?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Konto.laden(this); Thema.laden(this); Ablagen.laden(this); Offline.laden(this); Ansichten.laden(this); Sammlungen.laden(this)
        MedienAnsichten.laden(this); Fotos.laden(this); Videos.laden(this); Musik.laden(this)       // für „Wohin gehört es?“ (Standardordner der Bereiche)
        enableEdgeToEdge()
        auftrag.value = Geteilt.aus(this, intent)
        setContent {
            CloudThema {
                Box(Modifier.fillMaxSize().background(Farbe.grund).systemBarsPadding().imePadding()) {
                    auftrag.value?.let { TeilenSeite(it) { finish() } }
                    MeldungsLeiste(Modifier.align(Alignment.BottomCenter))
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        auftrag.value = Geteilt.aus(this, intent)
    }
}

@Composable
fun TeilenSeite(g: Geteilt, fertig: () -> Unit) {
    val c = LocalContext.current
    val scope = rememberCoroutineScope()
    // Ziel: gewählt, sonst das zuletzt benutzte, sonst die Standard-Cloud (deren Wurzel)
    var ablage by remember(g) { mutableStateOf(g.ziel ?: Ablagen.zuletzt.firstOrNull()
        ?: Clouds.standardAblage()) }
    var waehlen by remember(g) { mutableStateOf(false) }
    var name by remember(g) { mutableStateOf(if (g.dateien.size == 1) g.dateien[0].name else if (g.text != null) notizName(g.text, g.betreff) else "") }
    var laeuft by remember(g) { mutableStateOf<String?>(null) }
    var neueRezepte by remember(g) { mutableStateOf(false) }
    var bereichGewaehlt by remember(g) { mutableStateOf<String?>(null) }
    var standardFuer by remember(g) { mutableStateOf<String?>(null) }
    val bereichZiele = remember(g) { BereichZiele.fuer(c, g) }
    fun rezeptIn(v: SammlungsVerweis, link: String) {
        if (laeuft != null) return
        scope.launch {
            laeuft = "Holt das Rezept …"
            runCatching { Konto.serverWaehlen(); SammlungNetz.rezeptAblegen(v, SammlungNetz.rezept(link)) }
                .onSuccess { Meldungen.zeigen("„${it.anzeigeTitel}“ ist jetzt in „${v.name}“"); fertig() }
                .onFailure { laeuft = null; Meldungen.zeigen("Kein Rezept übernommen: ${it.message}") }
        }
    }
    if (neueRezepte) g.text?.let { Regex("""https?://\S+""").find(it)?.value }?.let { link ->
        SammlungSchnellNeu("rezepte", { neueRezepte = false }) { v -> neueRezepte = false; rezeptIn(v, link) }
    }
    var ansicht by remember(g) { mutableStateOf<java.io.File?>(null) }
    val erlaubnis = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    LaunchedEffect(Unit) { if (Konto.angemeldet) runCatching { Konto.serverWaehlen() } }
    // Fotos ohne Ortsangaben, weil Android sie beim Weitergeben genullt hat? Dann um „Medien-Standort“ bitten
    var ortWeg by remember(g) { mutableStateOf(false) }
    var ortPruefen by remember(g) { mutableIntStateOf(0) }
    LaunchedEffect(g, ortPruefen) {
        ortWeg = Build.VERSION.SDK_INT >= 29 && g.dateien.take(5).any { d -> withContext(Dispatchers.IO) { Geteilt.ortEntfernt(c, d) } }
    }
    val ortErlauben = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { ortPruefen++ }

    if (!Konto.verbunden) {
        Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center) {
            Leer(Symbole.Hochladen, "Erst anmelden", "Öffne Sortaurus einmal und melde dich an – danach kannst du hierher teilen.")
            Box(Modifier.fillMaxWidth().padding(top = 16.dp), contentAlignment = Alignment.Center) {
                Knopf("Sortaurus öffnen", art = KnopfArt.HAUPT) { c.startActivity(Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); fertig() }
            }
        }
        return
    }
    if (g.leer) {
        Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center) {
            Leer(Symbole.Fehler, "Nichts zum Ablegen", "Die andere App hat keine Datei und keinen Text mitgeschickt.")
            Box(Modifier.fillMaxWidth().padding(top = 16.dp), contentAlignment = Alignment.Center) { Knopf("Schließen") { fertig() } }
        }
        return
    }

    // „Öffnen mit …“: Datei hier ansehen (aus einer Kopie), mit Weg in die Cloud
    ansicht?.let { f ->
        BetrachterSeite(Quelle.Lokal(f), "Aus einer anderen App", { ansicht = null }, { Meldungen.zeigen(it) }) { ansicht = null }
        return
    }

    if (waehlen) {
        OrdnerWaehler(standardFuer?.let { "Ordner für ${bereichTitel(it)}" } ?: "Wohin damit?", ablage, { waehlen = false; standardFuer = null }) { a ->
            // aus „Zu den Fotos“ & Co. ohne Standardordner: diesen Ordner gleich merken
            standardFuer?.let { Standardordner.setzen(it, a); bereichGewaehlt = it }
            ablage = a; waehlen = false; standardFuer = null
        }
        return
    }

    val einzeln = g.dateien.size == 1
    val oeffnenMoeglich = einzeln && g.dateien[0].art in setOf(Art.TEXT, Art.PDF, Art.HTML, Art.BILD)

    fun benachrichtigungErlauben() {
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(c, android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            erlaubnis.launch(android.Manifest.permission.POST_NOTIFICATIONS)
    }

    // Im Hintergrund hochladen (Benachrichtigung zeigt den Stand); das Blatt schließt sofort
    fun hochladen() {
        val a = ablage ?: return
        Ablagen.merken(c, a)
        val dateien = if (einzeln) listOf(g.dateien[0].copy(name = Geteilt.sauber(name))) else g.dateien
        if (g.text != null) {
            val datei = Geteilt.sauber(name).let { if ('.' in it.takeLast(6)) it else "$it.txt" }
            HochladenDienst.text(c, a, datei, g.text)
        } else {
            benachrichtigungErlauben()
            HochladenDienst.dateien(c, a, dateien)
        }
        Meldungen.zeigen("Wird nach „${a.name}“ hochgeladen")
        fertig()
    }

    // Hochladen und gleich in Sortaurus öffnen (zum Bearbeiten): läuft hier, danach öffnet die App die Datei aus der Cloud
    fun hochladenUndOeffnen() {
        val a = ablage ?: return
        val d = g.dateien[0]
        val datei = Geteilt.sauber(name)
        Ablagen.merken(c, a)
        scope.launch {
            laeuft = "Lädt hoch …"
            try {
                Konto.serverWaehlen()
                Api.hochladen(a.repo, a.pfad.ifEmpty { "/" }, datei, d.groesse, { Geteilt.oeffnen(c, d.uri) }) { s, ges ->
                    laeuft = "Lädt hoch · " + (if (ges > 0) "${(s * 100 / ges)} %" else groesseText(s))
                }
                // Seafile benennt bei gleichem Namen um („Datei (1).pdf“) – den tatsächlichen Namen suchen
                val ordner = a.pfad.trimEnd('/').ifEmpty { "/" }
                val eintraege = Api.ordner(a.repo, ordner)
                val stamm = datei.substringBeforeLast('.'); val endung = datei.substringAfterLast('.', "")
                val echt = eintraege.filter { !it.ordner && (it.name == datei || (it.name.startsWith("$stamm (") && it.name.endsWith(".$endung"))) }
                    .maxByOrNull { it.geaendert }?.name ?: datei
                c.startActivity(Intent(c, MainActivity::class.java)
                    .putExtra("oeffnen_repo", a.repo).putExtra("oeffnen_pfad", ordner.trimEnd('/') + "/" + echt)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
                fertig()
            } catch (e: Exception) {
                laeuft = null
                Meldungen.zeigen("Nicht hochgeladen: " + (if (e is java.io.IOException) "keine Verbindung zur Cloud" else e.message))
            }
        }
    }

    // Nur ansehen: Kopie im Zwischenspeicher, dann der Betrachter der App
    fun ansehen() {
        val d = g.dateien[0]
        scope.launch {
            laeuft = "Öffnet …"
            ansicht = runCatching {
                withContext(Dispatchers.IO) {
                    val f = java.io.File(java.io.File(c.cacheDir, "ansicht/geteilt"), d.name).apply { parentFile?.mkdirs() }
                    Geteilt.oeffnen(c, d.uri).use { e -> f.outputStream().use { e.copyTo(it) } }
                    f
                }
            }.onFailure { Meldungen.zeigen("Lässt sich nicht öffnen: ${it.message}") }.getOrNull()
            laeuft = null
        }
    }

    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 120.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                GrossKopf(if (g.ansehen) "Mit Sortaurus öffnen" else "In die Cloud", null, when {
                    g.text != null -> "Text aus einer anderen App"
                    einzeln -> g.dateien[0].groesse.takeIf { it >= 0 }?.let { groesseText(it) } ?: "1 Datei"
                    else -> "${g.dateien.size} Dateien" + (if (g.groesse > 0) " · ${groesseText(g.groesse)}" else "")
                }) { RundKnopf(Symbole.Schliessen, "Schließen", hintergrund = Farbe.flaeche) { fertig() } }
            }
            // Was geteilt wurde
            item {
                Karte {
                    when {
                        g.text != null -> {
                            Text(g.text.trim().take(600), style = Schrift.zeile, color = Farbe.text, maxLines = 8, overflow = TextOverflow.Ellipsis)
                            Feld(name, { name = it }, "Name der Notiz", symbol = Symbole.Bearbeiten)
                            Text("Wird als Textdatei abgelegt.", style = Schrift.klein, color = Farbe.leise)
                        }
                        einzeln -> {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                TypKachel(g.dateien[0].art)
                                Text(g.dateien[0].name, style = Schrift.zeile.copy(fontWeight = FontWeight.Medium), color = Farbe.text,
                                    maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                            }
                            if (!g.ansehen) Feld(name, { name = it }, "Dateiname", symbol = Symbole.Bearbeiten)
                        }
                        else -> {
                            g.dateien.take(5).forEach { d ->
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                    TypKachel(d.art, 36.dp, 20.dp)
                                    Text(d.name, style = Schrift.zeile, color = Farbe.text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                                    if (d.groesse >= 0) Text(groesseText(d.groesse), style = Schrift.klein, color = Farbe.leise)
                                }
                            }
                            if (g.dateien.size > 5) Text("und ${g.dateien.size - 5} weitere", style = Schrift.klein, color = Farbe.leise)
                        }
                    }
                }
            }
            // Android hat die Ortsangaben der Fotos genullt – mit „Medien-Standort“ bleiben sie erhalten
            if (ortWeg) item {
                Karte {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Icon(Symbole.Ort, null, tint = Farbe.orange, modifier = Modifier.size(24.dp))
                        Text("Ortsangaben fehlen", style = Schrift.zeile, color = Farbe.text, modifier = Modifier.weight(1f))
                    }
                    Text("Android entfernt beim Weitergeben den Aufnahmeort aus Fotos, solange Sortaurus nicht auf deine Fotos zugreifen darf. " +
                        "Mit dem Zugriff lädt Sortaurus das Original mit Ort hoch.", style = Schrift.klein, color = Farbe.leise)
                    Knopf("Ortsangaben behalten", symbol = Symbole.Ort) {
                        ortErlauben.launch(if (Build.VERSION.SDK_INT >= 33) arrayOf(android.Manifest.permission.READ_MEDIA_IMAGES, android.Manifest.permission.READ_MEDIA_VIDEO,
                            android.Manifest.permission.ACCESS_MEDIA_LOCATION) else arrayOf(android.Manifest.permission.READ_EXTERNAL_STORAGE, android.Manifest.permission.ACCESS_MEDIA_LOCATION))
                    }
                }
            }
            // Ein Link aus dem Browser: direkt als Rezept in eine Rezeptsammlung
            val link = g.text?.let { Regex("""https?://\S+""").find(it)?.value }
            val rezepte = Sammlungen.verweise.filter { v -> !v.nurLesen && Sammlungen.inhalt[v.schluessel]?.def?.vorlage == "rezepte" }
            if (link != null) {
                item { AbschnittTitel("Als Rezept speichern") }
                // auch ohne vorhandene Rezeptsammlung: gleich eine anlegen
                item(key = "rezept-neu") {
                    Zeile("Neue Rezeptsammlung", "Anlegen und das Rezept gleich hineinlegen", gruppenForm(0, 1), onClick = { neueRezepte = true }) { NeuKachel(Symbole.Plus) }
                }
                itemsIndexed(rezepte, key = { _, v -> "rezept:" + v.schluessel }) { i, v ->
                    Zeile("In „${v.name}“", "Zutaten, Zubereitung, Zeit und Bild von der Webseite", gruppenForm(i, rezepte.size), onClick = { rezeptIn(v, link) }) { NeuKachel(Symbole.Rezept) }
                }
            }
            if (g.ansehen && oeffnenMoeglich) item {
                Zeile("Hier ansehen", "Ohne Hochladen – nur auf dem Handy", gruppenForm(0, 1), onClick = { ansehen() }) { TypKachel(g.dateien[0].art) }
            }
            // Ziele nach Bereich: man muss den Ordner nicht kennen („Ins Kino“, „In Rezepte“ …)
            if (bereichZiele.isNotEmpty()) {
                item { AbschnittTitel("Wohin gehört es?") }
                itemsIndexed(bereichZiele, key = { _, z -> "bz:" + z.schluessel }) { i, z ->
                    val an = bereichGewaehlt == z.schluessel
                    Zeile(z.titel, if (z.ablage == null) "Einmal den Ordner wählen – wird gemerkt" else z.ablage.let { pfadText(it) }, gruppenForm(i, bereichZiele.size),
                        markiert = an, onClick = {
                            BereichZiele.benutzt(z.schluessel)
                            if (z.ablage == null) { standardFuer = z.standard; waehlen = true }
                            else { ablage = z.ablage; bereichGewaehlt = z.schluessel }
                        }) { NeuKachel(if (an) Symbole.Haken else z.symbol) }
                }
            }
            item { AbschnittTitel(if (g.ansehen) "Oder in die Cloud legen" else "Ziel") }
            // Ziel deutlich: der ganze Weg, dazu „Ändern“ (Ordnerauswahl startet genau dort)
            item(key = "ziel") {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp).clip(RoundedCornerShape(22.dp)).background(Farbe.flaeche)
                    .antippen(form = RoundedCornerShape(22.dp), federn = false) { waehlen = true }.padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    Box(Modifier.size(48.dp).clip(RoundedCornerShape(16.dp)).background(if (ablage != null) Farbe.akzent else Farbe.akzentFlaeche), contentAlignment = Alignment.Center) {
                        Icon(if (ablage != null) Symbole.Haken else Symbole.OrdnerOffen, null, tint = if (ablage != null) Farbe.aufAkzent else Farbe.aufAkzentFlaeche, modifier = Modifier.size(24.dp))
                    }
                    Column(Modifier.weight(1f)) {
                        Text(ablage?.name ?: "Ordner wählen", style = Schrift.zeile.copy(fontWeight = FontWeight.SemiBold), color = Farbe.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(ablage?.let { pfadText(it) } ?: "Wohin soll es?", style = Schrift.klein, color = Farbe.leise, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    Text("Ändern", style = Schrift.klein.copy(fontWeight = FontWeight.SemiBold), color = Farbe.akzent)
                }
            }
            // Zuletzt benutzt: ein Tipp wählt
            val zuletzt = Ablagen.zuletzt.filter { it.schluessel != ablage?.schluessel }.take(4)
            if (zuletzt.isNotEmpty()) item(key = "zuletzt") {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Zuletzt benutzt", style = Schrift.klein, color = Farbe.leise, modifier = Modifier.padding(horizontal = 20.dp))
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        zuletzt.forEach { a -> Chip(a.name, symbol = Symbole.Ordner, hintergrund = Farbe.flaeche) { ablage = a } }
                    }
                }
            }
        }
        // Unten: Hauptaktion (und „öffnen“ für einzelne Dokumente)
        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Farbe.grund).navigationBarsPadding().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            laeuft?.let { Band(it, Symbole.Hochladen, Farbe.akzent, Farbe.akzentFlaeche) }
            // Ein Name braucht es nur, wo es ein Namensfeld gibt (eine Datei oder ein Text)
            val nameOk = !(einzeln || g.text != null) || name.isNotBlank()
            Knopf("Hochladen", Modifier.fillMaxWidth(), KnopfArt.HAUPT, aktiv = ablage != null && laeuft == null && nameOk, symbol = Symbole.Hochladen) { hochladen() }
            if (oeffnenMoeglich) Knopf("Hochladen und bearbeiten", Modifier.fillMaxWidth(), KnopfArt.TEXT,
                aktiv = ablage != null && laeuft == null && nameOk, symbol = Symbole.Bearbeiten) { hochladenUndOeffnen() }
        }
    }
}

// „Seafile › Fotos › Urlaub › 2026“ – der ganze Weg einer Ablage
fun pfadText(a: Ablage): String {
    val c = Clouds.nach(Clouds.von(a.repo))
    val teile = buildList {
        add(c?.name ?: a.repoName)
        if (c == null || c.anbieter == Anbieter.SEAFILE || Clouds.stand[c.id]?.einzeln(c.anbieter) == null) add(a.repoName)
        addAll(a.pfad.trim('/').split('/').filter { it.isNotEmpty() })
    }
    return teile.filterIndexed { i, t -> i == 0 || t != teile[i - 1] }.joinToString(" › ")
}

// ── Ordner wählen: Clouds → (Seafile: Bibliotheken →) Unterordner. Start im vorgewählten Ordner, Pfadleiste zum Springen,
// „Zuletzt benutzt“ als Abkürzung, der Knopf nennt das Ziel. ──
@Composable
fun OrdnerWaehler(titel: String, start: Ablage?, abbrechen: () -> Unit, verb: String = "ablegen", gesperrt: Ablage? = null, waehlen: (Ablage) -> Unit) {
    val scope = rememberCoroutineScope()
    val kontext = LocalContext.current
    LaunchedEffect(Unit) { Ablagen.laden(kontext) }
    val clouds = Clouds.liste()
    // Stapel bis zu einer Ablage: (Cloud-Ebene bei mehreren Ablagen) · Wurzel · jeder Unterordner
    fun wegZu(a: Ablage): List<Ablage> = buildList {
        val c = Clouds.nach(Clouds.von(a.repo))
        if (c != null && Clouds.stand[c.id]?.einzeln(c.anbieter) == null) add(Ablage("c:" + c.id, c.name, ""))
        add(Ablage(a.repo, a.repoName, "/"))
        var p = ""
        a.pfad.trim('/').split('/').filter { it.isNotEmpty() }.forEach { teil -> p += "/$teil"; add(Ablage(a.repo, a.repoName, p)) }
    }
    val stapel = remember {
        mutableStateListOf<Ablage>().apply {
            val einzige = clouds.singleOrNull()
            when {
                start != null -> addAll(wegZu(start))
                einzige != null -> {
                    val eine = Clouds.stand[einzige.id]?.einzeln(einzige.anbieter)
                    add(if (eine != null) Ablage(eine.id, eine.name, "/") else Ablage("c:" + einzige.id, einzige.name, ""))
                }
            }
        }
    }
    val jetzt = stapel.lastOrNull()
    val cloudEbene = jetzt?.repo?.startsWith("c:") == true
    val cloud = jetzt?.let { if (cloudEbene) Clouds.nach(it.repo.removePrefix("c:")) else Clouds.nach(Clouds.von(it.repo)) }
    var ordner by remember(jetzt) { mutableStateOf<List<Eintrag>?>(null) }
    var problem by remember(jetzt) { mutableStateOf<String?>(null) }
    var neu by remember(jetzt) { mutableStateOf(false) }
    var namen by remember(jetzt) { mutableStateOf(listOf<String>()) }
    fun hoch() { if (stapel.isEmpty()) abbrechen() else stapel.removeAt(stapel.lastIndex) }
    fun springen(a: Ablage) { stapel.clear(); stapel.addAll(wegZu(a)) }
    BackHandler { hoch() }
    LaunchedEffect(jetzt) {
        when {
            jetzt == null -> clouds.filter { Clouds.stand[it.id]?.bibs == null }.forEach { c -> scope.launch { Clouds.laden(c.id) } }
            cloudEbene -> {
                val id = jetzt.repo.removePrefix("c:")
                if (Clouds.stand[id]?.bibs == null) Clouds.laden(id)
                Clouds.stand[id]?.let { st -> if (st.bibs == null) problem = st.fehler; namen = st.bibs?.map { it.name } ?: emptyList() }
            }
            else -> runCatching { Api.ordner(jetzt.repo, jetzt.pfad) }
                .onSuccess { l -> ordner = l.filter { it.ordner && !it.name.startsWith(".") }; namen = l.map { it.name } }
                .onFailure { problem = Clouds.grund(it) }
        }
    }
    fun cloudOeffnen(c: Cloud) {
        val eine = Clouds.stand[c.id]?.einzeln(c.anbieter)
        stapel += if (eine != null) Ablage(eine.id, eine.name, "/") else Ablage("c:" + c.id, c.name, "")
    }
    if (neu && jetzt != null) {
        if (cloudEbene) AnlegenFenster("Neue Bibliothek", Symbole.BibliothekNeu, "Ein eigener Bereich in „${jetzt.repoName}“.", "Name der Bibliothek", namen,
            { neu = false }, anlegen = { n -> Api.bibliothekNeu(n, jetzt.repo.removePrefix("c:")) }) { n, id ->
            neu = false; scope.launch { Clouds.laden(jetzt.repo.removePrefix("c:")) }; stapel += Ablage(id, n, "/")
        }
        else AnlegenFenster("Neuer Ordner", Symbole.OrdnerNeu, null, "Name des Ordners", namen, { neu = false },
            anlegen = { n -> Api.ordnerNeu(jetzt.repo, jetzt.pfad.trimEnd('/') + "/" + n) }) { n, _ ->
            neu = false; stapel += Ablage(jetzt.repo, jetzt.repoName, jetzt.pfad.trimEnd('/') + "/" + n)
        }
    }
    val bib = if (jetzt != null && !cloudEbene) cloud?.let { Clouds.stand[it.id]?.bibs?.firstOrNull { b -> b.id == jetzt.repo } } else null
    val schreibbar = jetzt != null && !cloudEbene && bib?.nurLesen != true
    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = innen, verticalArrangement = Arrangement.spacedBy(3.dp)) {
            item {
                Column {
                    GrossKopf(titel, null, when {
                        jetzt == null -> "Cloud wählen"
                        cloudEbene -> "Bibliothek wählen"
                        schreibbar -> "Hier ablegen oder Unterordner wählen"
                        else -> "Nur lesen – bitte anderen Ordner wählen"
                    }, { hoch() })
                    // Pfadleiste: wo bin ich? Jedes Stück antippen springt dorthin
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Chip("Clouds", symbol = Symbole.Wolke, gewaehlt = jetzt == null) { stapel.clear() }
                        stapel.forEachIndexed { i, a ->
                            Icon(Symbole.Rechts, null, tint = Farbe.leise, modifier = Modifier.size(16.dp))
                            val name = if (a.repo.startsWith("c:")) a.repoName else if (a.pfad.trim('/').isEmpty()) a.repoName else a.pfad.trimEnd('/').substringAfterLast('/')
                            Chip(name, gewaehlt = i == stapel.lastIndex) { while (stapel.size > i + 1) stapel.removeAt(stapel.lastIndex) }
                        }
                    }
                }
            }
            if (problem == null && jetzt != null && (cloudEbene && cloud?.anbieter == Anbieter.SEAFILE || schreibbar)) item(key = "neu") {
                Box(Modifier.padding(bottom = 12.dp)) {
                    Zeile(if (cloudEbene) "Neue Bibliothek anlegen" else "Neuen Ordner anlegen", if (cloudEbene) "Eigener Bereich in der Cloud" else "Als Unterordner hier",
                        gruppenForm(0, 1), onClick = { neu = true }) { NeuKachel(if (cloudEbene) Symbole.BibliothekNeu else Symbole.OrdnerNeu) }
                }
            }
            when {
                problem != null -> item { FehlerAnzeige(problem!!, "Nicht erreichbar") }
                jetzt == null -> {
                    // Zuletzt benutzt: ein Tipp springt mitten hinein
                    val zuletzt = Ablagen.zuletzt.take(4)
                    if (zuletzt.isNotEmpty()) {
                        item { AbschnittTitel("Zuletzt benutzt") }
                        itemsIndexed(zuletzt, key = { _, a -> "z:" + a.schluessel }) { i, a ->
                            Zeile(a.name, a.ort, gruppenForm(i, zuletzt.size), onClick = { springen(a) }) { TypKachel(Art.ORDNER) }
                        }
                        item { AbschnittTitel("Clouds") }
                    }
                    itemsIndexed(clouds, key = { _, c -> c.id }) { i, c ->
                        val st = Clouds.stand[c.id]
                        Zeile(c.name, st?.fehler ?: c.unter, gruppenForm(i, clouds.size), onClick = { cloudOeffnen(c) }) { CloudKachel(c.anbieter, fehler = st?.fehler != null) }
                    }
                }
                cloudEbene -> {
                    val b = cloud?.let { Clouds.stand[it.id]?.bibs }?.filter { !it.verschluesselt }
                    if (b == null) item { LadeZeilen(4) }
                    else itemsIndexed(b, key = { _, x -> x.id }) { i, x ->
                        Zeile(x.name, if (x.nurLesen) "nur lesen" else groesseText(x.groesse), gruppenForm(i, b.size), onClick = { stapel += Ablage(x.id, x.name, "/") }) { BibKachel(x) }
                    }
                }
                else -> {
                    val o = ordner
                    if (o == null) item { LadeZeilen(4) }
                    else if (o.isEmpty()) item { Box(Modifier.padding(horizontal = 16.dp)) { Hinweis("Keine Unterordner.") } }
                    else itemsIndexed(o, key = { _, x -> x.name }) { i, x ->
                        Zeile(x.name, datumText(x.geaendert), gruppenForm(i, o.size), onClick = {
                            stapel += Ablage(jetzt.repo, jetzt.repoName, jetzt.pfad.trimEnd('/') + "/" + x.name)
                        }) { TypKachel(Art.ORDNER) }
                    }
                }
            }
        }
        if (jetzt != null && !cloudEbene) {
            val ziel = if (jetzt.pfad.trim('/').isEmpty()) jetzt.repoName else jetzt.pfad.trimEnd('/').substringAfterLast('/')
            // gesperrt: Verschieben in den Ordner, in dem es schon liegt, hätte keine Wirkung
            val gleich = gesperrt != null && gesperrt.repo == jetzt.repo && gesperrt.pfad.trimEnd('/').ifEmpty { "/" } == jetzt.pfad.trimEnd('/').ifEmpty { "/" }
            SchwebeKnopf(if (gleich) "Liegt schon hier" else "In „${ziel.take(22)}${if (ziel.length > 22) "…" else ""}“ $verb", Symbole.Haken,
                Modifier.align(Alignment.BottomEnd), aktiv = schreibbar && !gleich) { Ablagen.merken(kontext, jetzt); waehlen(jetzt) }
        }
    }
}

// ── Hochladen im Hintergrund: läuft weiter, auch wenn das Teilen-Blatt zu ist ──
class HochladenDienst : Service() {
    class Auftrag(val ablage: Ablage, val dateien: List<GeteilteDatei>, val text: Pair<String, String>? = null)

    companion object {
        private const val KANAL = "hochladen"
        private const val NR = 4713
        private const val NR_FERTIG = 4714
        val warteschlange = ConcurrentLinkedQueue<Auftrag>()

        fun dateien(c: Context, a: Ablage, dateien: List<GeteilteDatei>) {
            warteschlange += Auftrag(a, dateien)
            // Leserecht an den Dienst weitergeben: gilt, solange er läuft – auch wenn das Teilen-Blatt schon zu ist
            val i = Intent(c, HochladenDienst::class.java).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (dateien.isNotEmpty()) i.clipData = ClipData.newRawUri("", dateien[0].uri).apply { dateien.drop(1).forEach { addItem(ClipData.Item(it.uri)) } }
            ContextCompat.startForegroundService(c, i)
        }

        fun text(c: Context, a: Ablage, name: String, text: String) {
            warteschlange += Auftrag(a, emptyList(), name to text)
            ContextCompat.startForegroundService(c, Intent(c, HochladenDienst::class.java))
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var job: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(KANAL, "Hochladen", NotificationManager.IMPORTANCE_LOW))
        val typ = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0
        ServiceCompat.startForeground(this, NR, meldung("In die Cloud", "Bereite vor …", -1f), typ)
        if (job?.isActive != true) job = scope.launch { abarbeiten() }
        return START_NOT_STICKY
    }

    private fun oeffnen(): PendingIntent = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun meldung(titel: String, text: String, anteil: Float, laeuft: Boolean = true): Notification =
        NotificationCompat.Builder(this, KANAL).setSmallIcon(if (laeuft) android.R.drawable.stat_sys_upload else android.R.drawable.stat_sys_upload_done)
            .setContentTitle(titel).setContentText(text).setContentIntent(oeffnen()).setOnlyAlertOnce(true).setOngoing(laeuft)
            .apply { if (laeuft) setProgress(100, (anteil.coerceAtLeast(0f) * 100).toInt(), anteil < 0f) else setAutoCancel(true) }
            .build()

    private suspend fun abarbeiten() {
        Konto.laden(this)
        runCatching { Konto.serverWaehlen() }
        val nm = getSystemService(NotificationManager::class.java)
        var letzteMeldung = 0L
        while (true) {
            val a = warteschlange.poll() ?: break
            val ziel = a.ablage.pfad.trimEnd('/').ifEmpty { "/" }
            var ok = 0
            var fehler: String? = null
            val anzahl = a.dateien.size + (if (a.text != null) 1 else 0)
            try {
                // Ziel aus „Ins Kino“ & Co. kann ein neuer Unterordner sein („Filme/Inception (2010)“)
                if (ziel != "/") runCatching { Api.ordnerAnlegen(a.ablage.repo, ziel) }
                a.text?.let { (name, text) ->
                    nm.notify(NR, meldung("Nach „${a.ablage.name}“", name, -1f))
                    val bytes = text.toByteArray()
                    Api.hochladen(a.ablage.repo, ziel, name, bytes.size.toLong(), { bytes.inputStream() }) { _, _ -> }
                    ok++
                }
                for ((i, d) in a.dateien.withIndex()) {
                    val vorne = if (a.dateien.size > 1) "${i + 1} von ${a.dateien.size} · " else ""
                    try {
                        Api.hochladen(a.ablage.repo, ziel, d.name, d.groesse, { Geteilt.oeffnen(this, d.uri) }) { s, g ->
                            val jetzt = System.currentTimeMillis()
                            if (jetzt - letzteMeldung > 700) {
                                letzteMeldung = jetzt
                                nm.notify(NR, meldung("Nach „${a.ablage.name}“", vorne + d.name, if (g > 0) s.toFloat() / g else -1f))
                            }
                        }
                        ok++
                    } catch (e: Exception) {
                        android.util.Log.w("CloudTeilen", "Hochladen ${d.name}", e)
                        fehler = if (e is java.io.IOException && e !is java.io.FileNotFoundException) "keine Verbindung zur Cloud" else (e.message ?: "Fehler")
                    }
                }
            } catch (e: Exception) {
                android.util.Log.w("CloudTeilen", "Hochladen", e)
                fehler = if (e is java.io.IOException) "keine Verbindung zur Cloud" else (e.message ?: "Fehler")
            }
            val text = when {
                fehler == null && ok == 1 -> "„${a.text?.first ?: a.dateien.firstOrNull()?.name}“ liegt jetzt in „${a.ablage.name}“"
                fehler == null -> "$ok Dateien liegen jetzt in „${a.ablage.name}“"
                ok == 0 -> "Nicht hochgeladen: $fehler"
                else -> "$ok von $anzahl hochgeladen – $fehler"
            }
            nm.notify(NR_FERTIG + kurzHash(a.ablage.schluessel).hashCode().and(0xFFF), meldung(if (fehler == null) "Hochgeladen" else "Hochladen unvollständig", text, 1f, laeuft = false))
            Meldungen.zeigen(text)
            // landet es in einem Foto-, Musik- oder Videoordner: gleich dort einlesen
            if (ok > 0) runCatching { Pruefen.nachHochladen(this, a.ablage.repo, ziel) }
        }
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() { scope.coroutineContext[Job]?.cancel(); super.onDestroy() }
}

// ── Teilen: Ziele nach Bereich (Fotos, Kino, Erinnerungen, Musik, Sammlungen) – passend zur Dateiart, zuletzt benutzte zuerst ──
class BereichZiel(val schluessel: String, val titel: String, val symbol: androidx.compose.ui.graphics.vector.ImageVector, val ablage: Ablage?, val standard: String?)

fun bereichTitel(b: String) = when (b) { "fotos" -> "Fotos"; "kino" -> "das Kino"; "erinnerungen" -> "Erinnerungen"; "musik" -> "Musik"; else -> b }

object BereichZiele {
    fun benutzt(k: String) {
        val alt = Merker.text("teilen-bereiche", "").split(',').filter { it.isNotBlank() && it != k }
        Merker.setzen("teilen-bereiche", (listOf(k) + alt).take(12).joinToString(","))
    }

    fun fuer(c: Context, g: Geteilt): List<BereichZiel> {
        if (g.dateien.isEmpty()) return emptyList()
        val arten = g.dateien.map { it.art }.toSet()
        val bilderVideos = arten.all { it == Art.BILD || it == Art.VIDEO }
        val nurVideos = arten == setOf(Art.VIDEO)
        val nurMusik = arten == setOf(Art.AUDIO)
        fun ab(o: FotoOrdner) = Ablage(o.repo, o.repoName, o.pfad)
        val l = ArrayList<BereichZiel>()
        if (bilderVideos) l += BereichZiel("fotos", "Zu den Fotos", Symbole.Foto,
            Standardordner.von("fotos") ?: Fotos.ordner.firstOrNull { !istHandyAblage(it.repo) }?.let(::ab), "fotos")
        if (nurVideos) {
            // Kino: Unterordner „Titel (Jahr)“ bzw. „Serie/Staffel N“ aus dem Dateinamen
            val kino = Videos.ordner.firstOrNull { it.bereich == Bereich.KINO }
            val e = if (g.dateien.size == 1) runCatching { Namen.erkennen("/" + g.dateien[0].name) }.getOrNull() else null
            val unter = e?.takeIf { it.titel.isNotBlank() }?.let { if (it.serie) "${it.titel}/Staffel ${it.staffel.coerceAtLeast(1)}" else it.titel + (if (it.jahr > 0) " (${it.jahr})" else "") }
            l += BereichZiel("kino", if (unter != null) "Ins Kino · ${unter.substringBefore('/')}" else "Ins Kino", Symbole.Kino,
                kino?.let { k -> Ablage(k.repo, k.repoName, if (unter != null) k.pfad.trimEnd('/') + "/" + Geteilt.sauber(unter.substringBefore('/')) +
                    (unter.substringAfter('/', "").takeIf { it.isNotEmpty() }?.let { "/$it" } ?: "") else k.pfad) }, null)
            val erin = Videos.ordner.firstOrNull { it.bereich == Bereich.ERINNERUNGEN }
            l += BereichZiel("erinnerungen", "Zu den Erinnerungen", Symbole.Erinnerungen, erin?.let { Ablage(it.repo, it.repoName, it.pfad) }, null)
        }
        if (nurMusik) {
            val m = Musik.ordner.value
            // ein Stück: Künstler/Album aus den Tags
            val tags = if (g.dateien.size == 1) runCatching {
                val r = android.media.MediaMetadataRetriever()
                try { r.setDataSource(c, g.dateien[0].uri)
                    (r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST) ?: r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_ARTIST)) to
                        r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_ALBUM)
                } finally { runCatching { r.release() } }
            }.getOrNull() else null
            val unter = tags?.let { (k, a) -> listOfNotNull(k?.takeIf { it.isNotBlank() }, a?.takeIf { it.isNotBlank() }).map { Geteilt.sauber(it) }.joinToString("/") }?.ifBlank { null }
            l += BereichZiel("musik", "Zur Musik" + (unter?.let { " · ${it.replace("/", " – ")}" } ?: ""), Symbole.Musik,
                m?.let { Ablage(it.repo, it.repoName, it.pfad.trimEnd('/') + (unter?.let { u -> "/$u" } ?: "")) }, "musik")
        }
        // Sammlungen: passende Vorlagen zuerst (Bilder → Screenshots/Rezepte/Bücher …, PDF → Verträge/Anleitungen)
        Sammlungen.verweise.filter { !it.nurLesen }.sortedBy { v ->
            val vl = Sammlungen.inhalt[v.schluessel]?.def?.vorlage
            when {
                arten.contains(Art.PDF) && vl in setOf("vertraege", "anleitungen") -> 0
                arten.contains(Art.BILD) && vl in setOf("screenshots", "rezepte") -> 0
                else -> 1
            }
        }.forEach { v -> l += BereichZiel("s:" + v.id, "In „${v.name}“", Symbole.Sammlung, Ablage(v.repo, v.repoName, v.pfad), null) }
        val reihe = Merker.text("teilen-bereiche", "").split(',')
        return l.sortedBy { z -> reihe.indexOf(z.schluessel).let { if (it < 0) Int.MAX_VALUE else it } }
    }
}
