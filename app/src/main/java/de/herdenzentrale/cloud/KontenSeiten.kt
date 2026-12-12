package de.herdenzentrale.cloud

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.Request
import org.json.JSONObject

// ── Weitere Speicher im Konto: Liste, hinzufügen, entfernen ──

fun anbieterSymbol(a: Anbieter) = when (a) {
    Anbieter.SEAFILE -> Symbole.Wolke; Anbieter.NEXTCLOUD, Anbieter.OWNCLOUD -> Symbole.Wolke; Anbieter.WEBDAV -> Symbole.Server
    Anbieter.S3 -> Symbole.Server; Anbieter.GOOGLE, Anbieter.ONEDRIVE, Anbieter.DROPBOX -> Symbole.Wolke
    Anbieter.HANDY -> Symbole.Handy
    Anbieter.SMB -> Symbole.Server
}

@Composable
fun KontenKarte() {
    var menue by remember { mutableStateOf<Cloud?>(null) }
    val clouds = Clouds.liste()
    Karte {
        Text("Clouds", style = Schrift.abschnitt, color = Farbe.text)
        if (clouds.size <= 1) Text("Seafile, Nextcloud, ownCloud, WebDAV, S3, Google Drive, OneDrive oder Dropbox – ihre Ordner erscheinen unter „Dateien“ und stehen Fotos, Musik, Videos und Sammlungen offen.",
            style = Schrift.klein, color = Farbe.leise)
        clouds.forEach { c ->
            val st = Clouds.stand[c.id]
            Row(Modifier.fillMaxWidth().antippen(form = RoundedCornerShape(16.dp), federn = false) { menue = c }.padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                CloudKachel(c.anbieter, 40.dp, fehler = st?.fehler != null)
                Column(Modifier.weight(1f)) {
                    Text(c.name, style = Schrift.zeile, color = Farbe.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(c.unter, style = Schrift.klein, color = Farbe.leise, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Icon(Symbole.Mehr, "Aktionen", tint = Farbe.leise, modifier = Modifier.size(22.dp))
            }
        }
        SpeicherVerbinden("Cloud verbinden")
    }
    menue?.let { c -> CloudMenue(c, { menue = null }) }
}

// Knopf + Auswahl der Anbieter + Anmeldung; verbunden() nach Erfolg (z. B. Anmeldebildschirm schließen)
@Composable
fun SpeicherVerbinden(text: String, verbunden: () -> Unit = {}, eingebettet: Boolean = false) {
    var waehlen by remember { mutableStateOf(false) }
    var neu by remember { mutableStateOf<Anbieter?>(null) }
    var oauth by remember { mutableStateOf<Anbieter?>(null) }
    var seafile by remember { mutableStateOf(false) }
    var vorlageWahl by remember { mutableStateOf<DavVorlage?>(null) }
    var vorlagenAuf by remember { mutableStateOf(false) }
    val c = androidx.compose.ui.platform.LocalContext.current
    // Dieses Handy: Ordner über die Android-Auswahl freigeben; die erste Freigabe legt die Cloud an
    val handyWahl = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree()) { u ->
        if (u != null) { val id = handyOrdnerFreigeben(c, u); Clouds.oeffnen.value = id; verbunden() }
    }
    // Liste aller Anbieter – gleichrangig (im Blatt oder direkt auf der Willkommensseite)
    val liste: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit = {
        BlattPunkt(Symbole.Wolke, "Seafile", unter = if (Konto.angemeldet) "Weiteres Konto – zweiter Server oder anderer Benutzer" else "Eigener Seafile-Server") {
            waehlen = false; seafile = true
        }
        // Google Drive, OneDrive, Dropbox: Anmeldung beim Anbieter (geht, sobald Sortaurus dort als App eingetragen ist)
        listOf(Anbieter.GOOGLE to GoogleKonto.verfuegbar, Anbieter.ONEDRIVE to OneDriveKonto.verfuegbar, Anbieter.DROPBOX to DropboxKonto.verfuegbar).forEach { (a, da) ->
            BlattPunkt(Symbole.Wolke, a.titel, if (da) Farbe.text else Farbe.leise, aktiv = da,
                unter = if (da) (if (a == Anbieter.GOOGLE) "Google-Konto auf dem Handy wählen" else "Anmelden im Browser") else "Kommt, sobald Sortaurus dort als App eingetragen ist") {
                waehlen = false; oauth = a
            }
        }
        BlattPunkt(Symbole.Wolke, "Nextcloud", unter = "Anmelden im Browser – mit eigenem App-Passwort") { waehlen = false; neu = Anbieter.NEXTCLOUD }
        BlattPunkt(Symbole.Wolke, "ownCloud", unter = "Adresse, Benutzer und App-Passwort") { waehlen = false; neu = Anbieter.OWNCLOUD }
        BlattPunkt(Symbole.Server, "Anderer WebDAV-Speicher", unter = "NAS oder Anbieter, der unten fehlt") { waehlen = false; neu = Anbieter.WEBDAV }
        BlattPunkt(Symbole.Server, "S3-Speicher", unter = "Backblaze B2, Hetzner Object Storage, Wasabi, AWS, MinIO …") { waehlen = false; neu = Anbieter.S3 }
        BlattPunkt(Symbole.Server, "Netzlaufwerk (SMB)", unter = "NAS (Synology, QNAP), FritzBox-Speicher, Windows-Freigabe") { waehlen = false; neu = Anbieter.SMB }
        // Bekannte WebDAV-Anbieter (Adresse schon eingetragen) – aufklappbar, damit die Liste kurz bleibt
        BlattPunkt(if (vorlagenAuf) Symbole.Zuklappen else Symbole.Aufklappen, "Online-Speicher",
            unter = DavVorlage.alle.joinToString(", ") { it.name.substringBefore(' ') }) { vorlagenAuf = !vorlagenAuf }
        if (vorlagenAuf) DavVorlage.alle.forEach { v ->
            Box(Modifier.padding(start = 20.dp)) { BlattPunkt(Symbole.Wolke, v.name, unter = v.kurz) { waehlen = false; vorlageWahl = v } }
        }
        BlattPunkt(Symbole.Handy, "Dieses Handy", unter = "Ordner auf dem Handy freigeben – z. B. Download, DCIM, Dokumente") { waehlen = false; handyWahl.launch(null) }
    }
    if (eingebettet) androidx.compose.foundation.layout.Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(Farbe.flaeche).padding(vertical = 8.dp)) { liste() }
    else {
        Knopf(text, symbol = Symbole.Plus) { waehlen = true }
        if (waehlen) Blatt({ waehlen = false }) {
            BlattKopf("Cloud verbinden", "Dateien bleiben beim Anbieter – Sortaurus zeigt sie nur an") { NeuKachel(Symbole.Wolke) }
            liste()
        }
    }
    neu?.let { a -> KontoNeuFenster(a, verbunden) { neu = null } }
    vorlageWahl?.let { v -> KontoNeuFenster(Anbieter.WEBDAV, verbunden, vorlage = v) { vorlageWahl = null } }
    oauth?.let { a -> OAuthVerbinden(a, verbunden) { oauth = null } }
    if (seafile) SeafileVerbindenFenster({ seafile = false }) { id -> Clouds.oeffnen.value = id; Clouds.vorladen(id); verbunden() }
}

// Einen Handy-Ordner freigeben: in die vorhandene Cloud „Dieses Handy“ (oder sie anlegen). Gibt die Cloud-Kennung zurück.
fun handyOrdnerFreigeben(c: android.content.Context, baum: android.net.Uri): String {
    val k = Konten.liste.firstOrNull { it.anbieter == Anbieter.HANDY }
        ?: FremdKonto(FremdKonto.neueId(Anbieter.HANDY), Anbieter.HANDY, "Dieses Handy").also { Konten.hinzufuegen(it, null) }
    HandyOrdnerListe.hinzufuegen(c, k.id, baum)
    Zwischenspeicher.bibliotheken = null
    kotlinx.coroutines.MainScope().launch { Clouds.laden(k.id) }
    return k.id
}

// Formular je Anbieter. Verbinden = Konto anlegen, einmal die Bibliotheken holen; klappt das nicht, wird nichts gespeichert.
@Composable
fun KontoNeuFenster(a: Anbieter, erfolg: () -> Unit = {}, vorlage: DavVorlage? = null, schliessen: () -> Unit) {
    val c = LocalContext.current
    val scope = rememberCoroutineScope()
    var adresse by remember { mutableStateOf(vorlage?.adresse ?: if (a == Anbieter.S3 || a == Anbieter.SMB) "" else "https://") }
    var benutzer by remember { mutableStateOf("") }
    var passwort by remember { mutableStateOf("") }
    var name by remember { mutableStateOf(vorlage?.name ?: "") }
    var region by remember { mutableStateOf("") }
    var heim by remember { mutableStateOf("") }
    var bucket by remember { mutableStateOf("") }
    var laeuft by remember { mutableStateOf<String?>(null) }
    var fehler by remember { mutableStateOf<String?>(null) }
    var browserFlow by remember { mutableStateOf<Pair<String, String>?>(null) }     // Nextcloud: (Abfrage-Adresse, Kennung)

    fun verbinden(adr: String, user: String, pw: String) {
        laeuft = "Verbinde …"; fehler = null
        scope.launch {
            val k = FremdKonto(FremdKonto.neueId(a), a, name.trim().ifEmpty { adr.substringAfter("://").substringBefore('/').ifEmpty { a.titel } },
                adr.trim().trimEnd('/').removePrefix("smb://").replace('\\', '/'), user.trim(),
                if (a == Anbieter.SMB) mapOf("domaene" to region.trim())
                else if (a == Anbieter.S3) mapOf("region" to region.trim(), "bucket" to bucket.trim())
                    else if (heim.length > 8) mapOf("heim" to heim.trim().trimEnd('/')) else emptyMap())
            val probe = Konten.fabriken[a]?.invoke(k) ?: run { laeuft = null; fehler = "Noch nicht verfügbar"; return@launch }
            // Erst prüfen, dann speichern – das Passwort liegt dafür kurz im Speicher
            Konten.geheimSetzen(k.id, pw)
            runCatching { withContext(Dispatchers.IO) { val b = probe.bibliotheken(); b.firstOrNull()?.let { probe.ordner(it.id, "/") }; b } }
                .onSuccess { b ->
                    Konten.hinzufuegen(k, null)
                    Meldungen.zeigen("„${k.name}“ verbunden")
                    Clouds.oeffnen.value = k.id; Clouds.vorladen(k.id)
                    schliessen(); erfolg()
                }
                .onFailure { e ->
                    Konten.entfernen(k.id); laeuft = null
                    fehler = when {
                        e is SeafileFehler && e.code == 401 -> "Benutzer oder Passwort stimmt nicht."
                        e is java.net.UnknownHostException -> "Diese Adresse ist nicht erreichbar."
                        e is java.io.IOException -> "Keine Verbindung: ${e.message}"
                        else -> e.message ?: "Hat nicht geklappt."
                    }
                }
        }
    }

    // Nextcloud Login Flow v2: Anmeldung im Browser, Sortaurus fragt nach, bis das App-Passwort bereitsteht
    fun imBrowser() {
        laeuft = "Öffne den Browser …"; fehler = null
        scope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    val server = adresse.trim().trimEnd('/')
                    Netz.client.newCall(Request.Builder().url("$server/index.php/login/v2").header("User-Agent", "Sortaurus").post(FormBody.Builder().build()).build())
                        .execute().use { r -> Netz.pruefen(r, "Nextcloud"); JSONObject(r.body!!.string()) }
                }
            }.onSuccess { o ->
                val poll = o.getJSONObject("poll")
                browserFlow = poll.getString("endpoint") to poll.getString("token")
                laeuft = "Im Browser anmelden und „Zugriff gewähren“ – Sortaurus wartet …"
                runCatching { c.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(o.getString("login"))).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            }.onFailure { laeuft = null; fehler = "Ist das eine Nextcloud? (${it.message})" }
        }
    }
    LaunchedEffect(browserFlow) {
        val (ende, token) = browserFlow ?: return@LaunchedEffect
        repeat(300) {                      // höchstens 10 Minuten
            delay(2000)
            val antwort = runCatching {
                withContext(Dispatchers.IO) {
                    Netz.client.newCall(Request.Builder().url(ende).post(FormBody.Builder().add("token", token).build()).build()).execute()
                        .use { r -> if (r.code == 200) JSONObject(r.body!!.string()) else null }
                }
            }.getOrNull()
            if (antwort != null) {
                browserFlow = null
                verbinden(antwort.getString("server"), antwort.getString("loginName"), antwort.getString("appPassword"))
                return@LaunchedEffect
            }
        }
        browserFlow = null; laeuft = null; fehler = "Keine Anmeldung im Browser – bitte noch einmal."
    }

    Fenster({ if (laeuft == null || browserFlow != null) { browserFlow = null; schliessen() } }, vorlage?.name ?: a.titel, anbieterSymbol(a), when (a) {
        Anbieter.NEXTCLOUD -> "Adresse deiner Nextcloud, z. B. https://cloud.example.org – angemeldet wird im Browser."
        Anbieter.OWNCLOUD -> "Am besten mit einem App-Passwort (ownCloud → Einstellungen → Sicherheit)."
        Anbieter.WEBDAV -> vorlage?.hinweis ?: "Die WebDAV-Adresse steht meist in der Hilfe des Anbieters."
        Anbieter.S3 -> "Endpunkt und Schlüssel stehen in der Verwaltung des Anbieters."
        Anbieter.SMB -> "NAS, FritzBox-Speicher oder Windows-Freigabe im Heimnetz (unterwegs nur mit VPN, z. B. Tailscale). Server und Freigabe, z. B. 192.168.178.1/FRITZ.NAS."
        else -> null
    }) {
        Feld(adresse, { adresse = it }, when (a) { Anbieter.S3 -> "Endpunkt, z. B. s3.eu-central-003.backblazeb2.com"; Anbieter.SMB -> "Server/Freigabe, z. B. 192.168.1.10/Daten"; else -> "Adresse" },
            tastatur = KeyboardType.Uri, symbol = Symbole.Server, autofokus = adresse.length <= 8)
        // eigener Server (Nextcloud, ownCloud, WebDAV): wahlweise schneller direkt im Heimnetz
        if (a == Anbieter.WEBDAV && vorlage == null || a == Anbieter.NEXTCLOUD || a == Anbieter.OWNCLOUD)
            Feld(heim, { heim = it }, "Adresse im Heimnetz (optional), z. B. http://192.168.1.10", tastatur = KeyboardType.Uri, symbol = Symbole.Heim)
        if (a == Anbieter.NEXTCLOUD && browserFlow == null) {
            Knopf("Im Browser anmelden", Modifier.fillMaxWidth(), KnopfArt.HAUPT, aktiv = laeuft == null && adresse.length > 10, symbol = Symbole.AndereApp) { imBrowser() }
            Text("Oder von Hand mit App-Passwort:", style = Schrift.klein, color = Farbe.leise)
        }
        Feld(benutzer, { benutzer = it }, if (a == Anbieter.S3) "Zugriffsschlüssel (Access Key)" else "Benutzer", symbol = Symbole.Konto)
        Feld(passwort, { passwort = it }, when (a) { Anbieter.S3 -> "Geheimer Schlüssel"; Anbieter.WEBDAV, Anbieter.SMB -> "Passwort"; else -> "App-Passwort" }, geheim = true,
            tastatur = KeyboardType.Password, symbol = Symbole.Schloss)
        if (a == Anbieter.SMB) Feld(region, { region = it }, "Domäne (meist leer)")
        if (a == Anbieter.S3) {
            Feld(region, { region = it }, "Region (leer = us-east-1)")
            Feld(bucket, { bucket = it }, "Bucket (leer = alle)")
        }
        Feld(name, { name = it }, "Name in der App (optional)")
        laeuft?.let { Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) { Kreisel(20.dp); Text(it, style = Schrift.klein, color = Farbe.akzent) } }
        fehler?.let { Text(it, style = Schrift.klein.copy(fontWeight = FontWeight.SemiBold), color = Farbe.rot) }
        FensterKnoepfe {
            Knopf("Abbrechen", art = KnopfArt.TEXT) { browserFlow = null; schliessen() }
            Knopf("Verbinden", art = KnopfArt.HAUPT, aktiv = laeuft == null && adresse.length > 6 && benutzer.isNotBlank() && passwort.isNotBlank()) {
                verbinden(adresse, benutzer, passwort)
            }
        }
    }
}

// Anmeldung im Browser (Dropbox, OneDrive) bzw. über die Google-Kontoauswahl (Google Drive)
@Composable
// bestehend: dieses Konto neu anmelden (Zugang abgelaufen oder neue Zustimmung nötig) – gleiche Kennung, alles Gemerkte bleibt
fun OAuthVerbinden(a: Anbieter, erfolg: () -> Unit = {}, bestehend: FremdKonto? = null, fertig: () -> Unit) {
    val c = LocalContext.current
    var stand by remember { mutableStateOf("Öffne die Anmeldung …") }
    var fehler by remember { mutableStateOf<String?>(null) }
    // Google: Kontoauswahl/Zustimmung der Play-Dienste braucht einen Activity-Starter
    val googleStarter = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.StartIntentSenderForResult()) { r ->
        val erg = if (r.resultCode == android.app.Activity.RESULT_OK)
            runCatching { com.google.android.gms.auth.api.identity.Identity.getAuthorizationClient(c).getAuthorizationResultFromIntent(r.data) }.getOrNull() else null
        GoogleKonto.auswahl?.invoke(erg)
    }
    val offen = KontoAuswahl.offen.value
    LaunchedEffect(offen) {
        val r = offen ?: return@LaunchedEffect
        KontoAuswahl.offen.value = null
        r.pendingIntent?.intentSender?.let { googleStarter.launch(androidx.activity.result.IntentSenderRequest.Builder(it).build()) } ?: GoogleKonto.auswahl?.invoke(null)
    }
    LaunchedEffect(a) {
        var schritt = "Anmeldung"
        runCatching {
            var k = bestehend ?: FremdKonto(FremdKonto.neueId(a), a, a.titel + (Konten.liste.count { it.anbieter == a }.takeIf { it > 0 }?.let { " ${it + 1}" } ?: ""))
            if (a == Anbieter.GOOGLE) {
                stand = if (bestehend != null) "Google fragt nach deiner Zustimmung …" else "Google-Konto wählen …"; schritt = "Kontoauswahl"
                val email = GoogleKonto.anmelden(c, bestehend?.benutzer)          // Erlaubnis für Drive; das Token holt sich der Speicher danach selbst
                k = k.copy(benutzer = email)
                Konten.geheimSetzen(k.id, "google")
            } else {
                val oa = if (a == Anbieter.DROPBOX) DropboxKonto.anbieter() else OneDriveKonto.anbieter()
                stand = "Im Browser anmelden – danach geht es von selbst hierher zurück"
                val t = OAuth.anmelden(c, oa)
                val refresh = t.optString("refresh_token").ifBlank { throw SchrittFehler("Code-Tausch", "${a.titel} hat keinen dauerhaften Zugang erteilt") }
                Konten.geheimSetzen(k.id, refresh)
            }
            stand = "Prüfe den Zugang …"; schritt = "Prüfung"
            val probe = Konten.fabriken[a]!!.invoke(k)
            withContext(Dispatchers.IO) {
                probe.bibliotheken().also { probe.ordner(it.first().id, "/") }
                runCatching { probe.kontoName() }.getOrNull()?.takeIf { it.isNotBlank() }?.let { k = k.copy(benutzer = it) }
            }
            if (bestehend != null) { Speicherorte.abmelden(k.id); Konten.aendern(k) } else Konten.hinzufuegen(k, null)
            k
        }.onSuccess { k ->
            Meldungen.zeigen(if (bestehend != null) "${k.name}: wieder angemeldet" else "${a.titel} verbunden")
            if (bestehend != null) kotlinx.coroutines.MainScope().launch { Clouds.laden(k.id) }
            else { Clouds.oeffnen.value = k.id; Clouds.vorladen(k.id) }
            fertig(); erfolg()
        }.onFailure { e ->
            if (e is kotlinx.coroutines.CancellationException && e !is kotlinx.coroutines.TimeoutCancellationException) return@onFailure
            val sf = e as? SchrittFehler
            fehler = "Beim Schritt „${sf?.schritt ?: schritt}“ hat es nicht geklappt: " +
                (sf?.message?.substringAfter(": ") ?: Clouds.grund(e)) + "\nBitte noch einmal versuchen."
        }
    }
    val sichtbarerSchritt = OAuth.schrittJetzt.value
    Fenster(fertig, a.titel, anbieterSymbol(a)) {
        if (fehler == null) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Kreisel(20.dp)
            Text(if (a != Anbieter.GOOGLE && sichtbarerSchritt == "Code-Tausch" && stand.startsWith("Im Browser")) "Zurück in Sortaurus – tausche den Code …" else stand,
                style = Schrift.klein, color = Farbe.akzent)
        }
        else Text(fehler!!, style = Schrift.klein.copy(fontWeight = FontWeight.SemiBold), color = Farbe.rot)
        FensterKnoepfe { Knopf(if (fehler == null) "Abbrechen" else "Schließen", art = KnopfArt.TEXT, onClick = fertig) }
    }
}

// ── Standard-Cloud wählen: wo Neues landet, wenn noch kein Ordner feststeht ──
@Composable
fun StandardWahlFenster(clouds: List<Cloud>, schliessen: () -> Unit, gewaehlt: () -> Unit) {
    var wahl by remember { mutableStateOf(Konten.standard.value?.takeIf { s -> clouds.any { it.id == s } } ?: clouds.firstOrNull()?.id) }
    Fenster(schliessen, "Standard-Cloud", Symbole.Wolke, "Hier landen neue Ordner und Dateien von der Startseite, geteilte Dateien ohne gewählten Ordner und – als Vorschlag – der Kamera-Upload. Bei Seafile fragt Sortaurus jedes Mal nach der Bibliothek.") {
        Column(Modifier.heightIn(max = 360.dp).verticalScroll(androidx.compose.foundation.rememberScrollState())) {
            clouds.forEach { c ->
                Row(Modifier.fillMaxWidth().antippen(form = RoundedCornerShape(14.dp), federn = false) { wahl = c.id }.padding(vertical = 8.dp, horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    AuswahlPunkt(wahl == c.id, groesse = 22.dp)
                    CloudKachel(c.anbieter, 36.dp)
                    Column(Modifier.weight(1f)) {
                        Text(c.name, style = Schrift.zeile, color = Farbe.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(c.unter, style = Schrift.klein, color = Farbe.leise, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
        FensterKnoepfe {
            Knopf("Abbrechen", art = KnopfArt.TEXT, onClick = schliessen)
            Knopf("Übernehmen", art = KnopfArt.HAUPT, aktiv = wahl != null) { Konten.standardSetzen(wahl); gewaehlt() }
        }
    }
}

// Einstellungen „Dateien“ im Konto: Standard-Cloud und Darstellung (nur sinnvoll mit mehreren Clouds)
@Composable
fun DateienEinstellungen() {
    val clouds = Clouds.liste()
    if (clouds.size < 2) return
    var wahl by remember { mutableStateOf(false) }
    Karte {
        Text("Dateien", style = Schrift.abschnitt, color = Farbe.text)
        Schalter("Clouds getrennt zeigen", Konten.getrennt.value,
            unter = if (Konten.getrennt.value) "Startseite: ein Eintrag je Cloud" else "Startseite: oberste Ebene aller Clouds gemischt, mit Anbieter-Zeichen") { Konten.getrenntSetzen(it) }
        val std = Clouds.standard()
        Row(Modifier.fillMaxWidth().antippen(form = RoundedCornerShape(16.dp), federn = false) { wahl = true }.padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Standard-Cloud", style = Schrift.zeile, color = Farbe.text)
                Text(std?.let { if (it.name == it.anbieter.titel) it.unter else "${it.name} · ${it.anbieter.titel}" } ?: "Noch nicht festgelegt", style = Schrift.klein,
                    color = if (std == null) Farbe.orange else Farbe.leise, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Icon(Symbole.Rechts, null, tint = Farbe.leise, modifier = Modifier.size(22.dp))
        }
    }
    if (wahl) StandardWahlFenster(clouds, { wahl = false }) { wahl = false; Meldungen.zeigen("Standard-Cloud gespeichert") }
}

// ── Speicher-Übersicht: je Cloud belegt/frei, dazu das Handy ──
class Belegung(val name: String, val anbieter: Anbieter, val platz: Platz?, val ablagen: List<Bibliothek>)

@Composable
fun SpeicherKarte() {
    var daten by remember { mutableStateOf<List<Belegung>?>(null) }
    var offen by remember { mutableStateOf(false) }
    val offline by androidx.compose.runtime.produceState(-1L, Offline.favoriten.size) { value = withContext(Dispatchers.IO) { Offline.belegt() } }
    LaunchedEffect(Konten.liste.size, Clouds.stand.size) {
        daten = withContext(Dispatchers.IO) {
            Clouds.liste().map { c ->
                val st = Clouds.stand[c.id]
                val platz = st?.platz ?: runCatching { Clouds.speicher(c.id).speicherplatz() }.getOrNull()
                Belegung(c.name, c.anbieter, platz, (st?.bibs ?: emptyList()).sortedByDescending { it.groesse })
            }
        }
    }
    val handyFrei = remember { android.os.Environment.getDataDirectory().usableSpace }
    val handyGesamt = remember { android.os.Environment.getDataDirectory().totalSpace }
    Karte(Modifier.antippen(form = RoundedCornerShape(24.dp), federn = false) { offen = true }) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Speicher", style = Schrift.abschnitt, color = Farbe.text, modifier = Modifier.weight(1f))
            Text("Details", style = Schrift.klein.copy(fontWeight = FontWeight.SemiBold), color = Farbe.akzent)
            Icon(Symbole.Rechts, null, tint = Farbe.akzent, modifier = Modifier.size(18.dp))
        }
        val d = daten
        if (d == null) LadeZeilen(2)
        else d.forEach { b -> Balken(b.name, b.platz?.belegt, b.platz?.gesamt, anbieterSymbol(b.anbieter)) }
        Balken("Handy", handyGesamt - handyFrei, handyGesamt, Symbole.Handy, zusatz = if (offline > 0) "davon ${groesseText(offline)} offline aus Sortaurus" else null)
    }
    if (offen) Blatt({ offen = false }) {
        BlattKopf("Speicher im Überblick", "Alle Clouds und das Handy") { NeuKachel(Symbole.Speicherplatz) }
        Column(Modifier.padding(horizontal = 24.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            (daten ?: emptyList()).forEach { b ->
                Balken(b.name, b.platz?.belegt, b.platz?.gesamt, anbieterSymbol(b.anbieter))
                b.ablagen.filter { it.groesse > 0 }.take(8).forEach { a ->
                    Row(Modifier.padding(start = 34.dp)) {
                        Text(a.name, style = Schrift.klein, color = Farbe.text, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(groesseText(a.groesse), style = Schrift.klein, color = Farbe.leise)
                    }
                }
            }
            Balken("Handy", handyGesamt - handyFrei, handyGesamt, Symbole.Handy)
            if (offline >= 0) Row(Modifier.padding(start = 34.dp)) {
                Text("Offline aus Sortaurus", style = Schrift.klein, color = Farbe.text, modifier = Modifier.weight(1f))
                Text(groesseText(offline), style = Schrift.klein, color = Farbe.leise)
            }
            Text("„Unbekannt“: Der Anbieter nennt keine Obergrenze (z. B. S3) – dann steht nur, was belegt ist.", style = Schrift.mini, color = Farbe.leise)
        }
    }
}

// Ein Balken: Name, belegt von gesamt; ab 90 % rot, ab 75 % orange
@Composable
fun Balken(name: String, belegt: Long?, gesamt: Long?, symbol: androidx.compose.ui.graphics.vector.ImageVector, zusatz: String? = null) {
    val anteil = if (belegt != null && gesamt != null && gesamt > 0) (belegt.toFloat() / gesamt).coerceIn(0f, 1f) else null
    val farbe = when { anteil == null -> Farbe.akzent; anteil >= 0.9f -> Farbe.rot; anteil >= 0.75f -> Farbe.orange; else -> Farbe.akzent }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(symbol, null, tint = farbe, modifier = Modifier.size(22.dp))
            Text(name, style = Schrift.zeile, color = Farbe.text, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(when {
                belegt == null -> "unbekannt"
                gesamt == null -> "${groesseText(belegt)} belegt"
                else -> "${groesseText(belegt)} von ${groesseText(gesamt)}"
            }, style = Schrift.klein, color = Farbe.leise)
        }
        Box(Modifier.padding(start = 34.dp).fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp)).background(Farbe.flaeche2)) {
            if (anteil != null) Box(Modifier.fillMaxWidth(anteil).height(8.dp).clip(RoundedCornerShape(4.dp)).background(farbe))
        }
        zusatz?.let { Text(it, style = Schrift.mini, color = Farbe.leise, modifier = Modifier.padding(start = 34.dp)) }
    }
}

// ── Bekannte Online-Speicher mit WebDAV: Adresse vorbelegt (Benutzer/Passwort wie beim Anbieter; ggf. App-Passwort) ──
class DavVorlage(val name: String, val kurz: String, val adresse: String, val hinweis: String) {
    companion object {
        val alle = listOf(
            DavVorlage("GMX Cloud", "E-Mail-Adresse und Passwort von GMX", "https://webdav.mc.gmx.net",
                "Benutzer: deine GMX-E-Mail-Adresse, Passwort wie im GMX-Postfach."),
            DavVorlage("WEB.DE Online-Speicher", "E-Mail-Adresse und Passwort von WEB.DE", "https://webdav.smartdrive.web.de",
                "Benutzer: deine WEB.DE-E-Mail-Adresse, Passwort wie im Postfach."),
            DavVorlage("MagentaCLOUD", "Telekom – mit App-Passwort", "https://magentacloud.de/remote.php/webdav",
                "Benutzer: Telekom-Login. Als Passwort ein App-Passwort aus den MagentaCLOUD-Einstellungen."),
            DavVorlage("STRATO HiDrive", "Benutzername von HiDrive", "https://webdav.hidrive.strato.com",
                "Benutzer und Passwort deines HiDrive-Kontos (WebDAV muss im Paket enthalten sein)."),
            DavVorlage("Koofr", "Mit App-Passwort", "https://app.koofr.net/dav/Koofr",
                "Benutzer: E-Mail-Adresse. Passwort: in Koofr unter Einstellungen → Passwörter ein App-Passwort anlegen."),
            DavVorlage("pCloud", "Rechenzentrum EU", "https://ewebdav.pcloud.com",
                "Für Konten im EU-Rechenzentrum. Liegt dein Konto in den USA: Adresse auf https://webdav.pcloud.com ändern."),
            DavVorlage("Infomaniak kDrive", "Mit kDrive-Kennung", "https://KENNUNG.connect.kdrive.infomaniak.com",
                "KENNUNG durch die Nummer deines kDrive ersetzen (steht in der kDrive-Adresse im Browser)."),
            DavVorlage("Hetzner Storage Box", "WebDAV in der Konsole einschalten", "https://BENUTZER.your-storagebox.de",
                "BENUTZER durch den Box-Benutzer (z. B. u123456) ersetzen; WebDAV in der Hetzner-Konsole aktivieren."),
        )
    }
}
