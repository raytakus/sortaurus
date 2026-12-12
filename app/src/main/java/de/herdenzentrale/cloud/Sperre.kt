package de.herdenzentrale.cloud

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.util.Base64
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

// ── PIN-Sperre und Kindermodus ──
// Modus AUS · APP (App und Kindermodus geschützt) · KINDER (nur das Beenden des Kindermodus braucht die PIN).
// Gefragt wird beim Start und nach mehr als 5 Minuten im Hintergrund. Im Modus KINDER schaltet sich ein eingerichteter
// Kindermodus dann von selbst wieder ein. PIN nur als PBKDF2-Prüfwert mit Salz gespeichert; Fehlversuche bremsen.
// Fingerabdruck/Gesicht öffnet wahlweise die App – den Kindermodus beendet aber nur die PIN (ein Kind könnte einen eigenen
// Finger eingerichtet haben).
object Sperre {
    enum class Modus { AUS, APP, KINDER }
    private const val WEG_MS = 5 * 60_000L
    private var p: SharedPreferences? = null
    val modus = mutableStateOf(Modus.AUS)
    val biometrie = mutableStateOf(false)
    val gesperrt = mutableStateOf(false)
    private var wegSeit = 0L

    fun laden(c: Context) {
        if (p != null) return
        val q = c.applicationContext.getSharedPreferences("sperre", Context.MODE_PRIVATE).also { p = it }
        modus.value = runCatching { Modus.valueOf(q.getString("modus", "AUS")!!) }.getOrDefault(Modus.AUS)
        biometrie.value = q.getBoolean("bio", false)
    }

    val pinGesetzt get() = p?.getString("hash", null) != null

    private fun ableiten(pin: String, salz: ByteArray): String =
        Base64.encodeToString(SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(PBEKeySpec(pin.toCharArray(), salz, 60_000, 256)).encoded, Base64.NO_WRAP)

    fun setzen(pin: String) {
        val salz = ByteArray(16).also { SecureRandom().nextBytes(it) }
        p?.edit()?.putString("hash", ableiten(pin, salz))?.putString("salz", Base64.encodeToString(salz, Base64.NO_WRAP))
            ?.putInt("fehl", 0)?.putLong("bis", 0)?.apply()
    }

    // Wartezeit nach Fehlversuchen (ms), 0 = darf
    fun warten(): Long = ((p?.getLong("bis", 0) ?: 0) - System.currentTimeMillis()).coerceAtLeast(0)

    suspend fun pruefen(pin: String): Boolean = withContext(Dispatchers.Default) {
        val q = p ?: return@withContext false
        if (warten() > 0) return@withContext false
        val salz = Base64.decode(q.getString("salz", "") ?: "", Base64.NO_WRAP)
        val ok = MessageDigest.isEqual(ableiten(pin, salz).toByteArray(), (q.getString("hash", "") ?: "").toByteArray())
        if (ok) q.edit().putInt("fehl", 0).putLong("bis", 0).apply()
        else {
            val n = q.getInt("fehl", 0) + 1
            // ab dem 5. Fehlversuch: 30 s, dann jeweils doppelt so lange (höchstens 15 Minuten)
            val pause = if (n < 5) 0L else minOf(15 * 60_000L, 30_000L shl (n - 5).coerceAtMost(5))
            q.edit().putInt("fehl", n).putLong("bis", System.currentTimeMillis() + pause).apply()
        }
        ok
    }

    fun modusSetzen(m: Modus) { modus.value = m; p?.edit()?.putString("modus", m.name)?.apply(); if (m == Modus.AUS) biometrie(false) }
    fun biometrie(an: Boolean) { biometrie.value = an; p?.edit()?.putBoolean("bio", an)?.apply() }
    fun loeschen() { p?.edit()?.remove("hash")?.remove("salz")?.putInt("fehl", 0)?.apply(); modusSetzen(Modus.AUS); Kinder.einrichten(false) }

    // Lebenszyklus der App: weg = in den Hintergrund; zurueck = wieder da (kalt = frisch gestartet)
    fun weg() { wegSeit = System.currentTimeMillis() }
    fun zurueck(kalt: Boolean) {
        val lange = kalt || (wegSeit > 0 && System.currentTimeMillis() - wegSeit > WEG_MS)
        wegSeit = 0
        if (!lange || !pinGesetzt) return
        if (modus.value == Modus.APP) gesperrt.value = true
        if (modus.value != Modus.AUS && Kinder.eingerichtet) Kinder.an(true)
    }
}

// Kindermodus: nur Musik (freigegebene Ordner) und Videos (bis zur gewählten Altersfreigabe), keine Einstellungen, kein Konto
object Kinder {
    private var p: SharedPreferences? = null
    fun laden(c: Context) { if (p == null) p = c.applicationContext.getSharedPreferences("sperre", Context.MODE_PRIVATE) }
    val aktiv get() = Videos.kinder.value
    // eingerichtet: Kindermodus wurde mit PIN genutzt → kommt nach Neustart/5 Minuten wieder
    val eingerichtet get() = p?.getBoolean("kinder-eingerichtet", false) == true
    fun einrichten(an: Boolean) { p?.edit()?.putBoolean("kinder-eingerichtet", an)?.apply() }
    fun an(an: Boolean) = Videos.kinderSetzen(an)
    // Oberfläche: PIN anlegen (Einschalten ohne PIN) bzw. PIN abfragen (Beenden) – Hauptteil zeigt das Fenster
    val pinNeuFuerKinder = mutableStateOf(false)
    val beendenFrage = mutableStateOf(false)
    fun einschaltenAnfragen() {
        if (!Sperre.pinGesetzt) { pinNeuFuerKinder.value = true; return }
        if (Sperre.modus.value == Sperre.Modus.AUS) Sperre.modusSetzen(Sperre.Modus.KINDER)
        einrichten(true); an(true)
    }
    fun beendenAnfragen() { if (Sperre.pinGesetzt) beendenFrage.value = true else an(false) }
    // Musik für Kinder: oberste Unterordner des Musikordners, die freigegeben sind
    fun musikOrdner(): Set<String> = Merker.menge("kinder-musik")
    fun musikOrdnerUmschalten(o: String) = Merker.umschalten("kinder-musik", o)
}

// ── Eingabe von 4 Ziffern: Punkte oben, Ziffernblock, optional Fingerabdruck und „PIN vergessen“ ──
@Composable
fun PinFeld(titel: String, unter: String?, fertig: suspend (String) -> Boolean, biometrie: (() -> Unit)? = null, vergessen: (() -> Unit)? = null,
            abbrechen: (() -> Unit)? = null) {
    val scope = rememberCoroutineScope()
    var pin by remember { mutableStateOf("") }
    var fehler by remember { mutableStateOf<String?>(null) }
    val wackeln = remember { Animatable(0f) }
    fun tippen(z: String) {
        if (pin.length >= 4) return
        pin += z; fehler = null
        if (pin.length == 4) scope.launch {
            val w = Sperre.warten()
            if (w > 0) { fehler = "Zu viele Versuche – bitte ${w / 1000 + 1} s warten"; pin = ""; return@launch }
            if (!fertig(pin)) {
                fehler = Sperre.warten().takeIf { it > 0 }?.let { "Falsch – bitte ${it / 1000 + 1} s warten" } ?: "Falsche PIN"
                for (x in listOf(18f, -14f, 10f, -6f, 0f)) wackeln.animateTo(x, tween(55))
                pin = ""
            }
        }
    }
    Column(Modifier.fillMaxSize().background(Farbe.grund).statusBarsPadding().navigationBarsPadding().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.fillMaxWidth()) {
            if (abbrechen != null) Knopf("Abbrechen", art = KnopfArt.TEXT) { abbrechen() }
        }
        Spacer(Modifier.weight(1f))
        Logo(56.dp)
        Text(titel, style = Schrift.titel, color = Farbe.text, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 20.dp))
        unter?.let { Text(it, style = Schrift.klein, color = Farbe.leise, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 6.dp)) }
        Row(Modifier.padding(top = 28.dp).graphicsLayer { translationX = wackeln.value }, horizontalArrangement = Arrangement.spacedBy(18.dp)) {
            repeat(4) { i -> Box(Modifier.size(16.dp).clip(CircleShape).background(if (i < pin.length) Farbe.akzent else Farbe.flaeche2)) }
        }
        Text(fehler ?: " ", style = Schrift.klein, color = Farbe.rot, modifier = Modifier.padding(top = 14.dp))
        Spacer(Modifier.weight(1f))
        val reihen = listOf(listOf("1", "2", "3"), listOf("4", "5", "6"), listOf("7", "8", "9"), listOf("bio", "0", "weg"))
        reihen.forEach { r ->
            Row(horizontalArrangement = Arrangement.spacedBy(22.dp), modifier = Modifier.padding(vertical = 8.dp)) {
                r.forEach { z ->
                    Box(Modifier.size(72.dp).clip(CircleShape).background(if (z.length == 1) Farbe.flaeche else androidx.compose.ui.graphics.Color.Transparent)
                        .antippen(form = CircleShape) {
                            when (z) { "weg" -> { pin = pin.dropLast(1) }; "bio" -> biometrie?.invoke(); else -> tippen(z) }
                        }, contentAlignment = Alignment.Center) {
                        when (z) {
                            "weg" -> Icon(Symbole.Zurueck, "Löschen", tint = Farbe.leise, modifier = Modifier.size(24.dp))
                            "bio" -> if (biometrie != null) Icon(Symbole.Entsperrt, "Fingerabdruck", tint = Farbe.akzent, modifier = Modifier.size(26.dp))
                            else -> Text(z, style = Schrift.anzeige.copy(fontSize = 28.sp, fontWeight = FontWeight.SemiBold), color = Farbe.text)
                        }
                    }
                }
            }
        }
        if (vergessen != null) Knopf("PIN vergessen?", art = KnopfArt.TEXT) { vergessen() } else Spacer(Modifier.height(48.dp))
    }
}

// Neue PIN: zweimal eingeben
@Composable
fun PinNeu(titel: String = "Neue PIN", abbrechen: () -> Unit, fertig: () -> Unit) {
    var erste by remember { mutableStateOf<String?>(null) }
    var runde by remember { mutableIntStateOf(0) }
    androidx.compose.runtime.key(runde) {
        PinFeld(if (erste == null) titel else "PIN wiederholen", if (erste == null) "4 Ziffern" else "Zur Sicherheit noch einmal", fertig = { p ->
            val e = erste
            if (e == null) { erste = p; runde++; true }
            else if (e == p) { Sperre.setzen(p); fertig(); true }
            else { erste = null; runde++; Meldungen.zeigen("Die PINs waren verschieden – bitte neu"); true }
        }, abbrechen = abbrechen)
    }
}

// Sperrbildschirm über der ganzen App
@Composable
fun SperrBildschirm() {
    val c = LocalContext.current
    var vergessen by remember { mutableStateOf(false) }
    var neu by remember { mutableStateOf(false) }
    fun bio() = biometrieFragen(c, "Sortaurus entsperren") { Sperre.gesperrt.value = false }
    LaunchedEffect(Unit) { if (Sperre.biometrie.value) bio() }
    androidx.activity.compose.BackHandler { (c as? android.app.Activity)?.moveTaskToBack(true) }
    when {
        neu -> PinNeu(abbrechen = { neu = false }) { neu = false; Sperre.gesperrt.value = false; Meldungen.zeigen("Neue PIN gespeichert") }
        vergessen -> PinVergessen({ vergessen = false }) { vergessen = false; neu = true }
        else -> PinFeld("Sortaurus ist gesperrt", "PIN eingeben", fertig = { p -> Sperre.pruefen(p).also { if (it) Sperre.gesperrt.value = false } },
            biometrie = if (Sperre.biometrie.value && Build.VERSION.SDK_INT >= 28) ({ bio() }) else null, vergessen = { vergessen = true })
    }
}

// PIN vergessen: mit dem Passwort eines verbundenen Kontos neu setzen
@Composable
fun PinVergessen(abbrechen: () -> Unit, weiter: () -> Unit) {
    val scope = rememberCoroutineScope()
    val pwKonten = Konten.liste.filter { it.anbieter in setOf(Anbieter.WEBDAV, Anbieter.NEXTCLOUD, Anbieter.OWNCLOUD, Anbieter.S3, Anbieter.SEAFILE) }
    var pw by remember { mutableStateOf("") }
    var stand by remember { mutableStateOf<String?>(null) }
    Fenster(abbrechen, "PIN vergessen", Symbole.Schloss,
        if (Konto.angemeldet) "Gib das Kennwort deines Seafile-Kontos (${Konto.benutzer}) ein – dann kannst du eine neue PIN wählen."
        else if (pwKonten.isNotEmpty()) "Gib das Passwort eines verbundenen Kontos ein (${pwKonten.joinToString { it.name }}) – dann kannst du eine neue PIN wählen."
        else "Kein Konto mit Passwort verbunden. Dann hilft nur: Android-Einstellungen → Apps → Sortaurus → Speicher → Daten löschen, danach neu anmelden.") {
        if (Konto.angemeldet || pwKonten.isNotEmpty()) Feld(pw, { pw = it }, "Kennwort", geheim = true, autofokus = true)
        stand?.let { Text(it, style = Schrift.klein, color = Farbe.rot) }
        FensterKnoepfe {
            Knopf("Abbrechen", art = KnopfArt.TEXT) { abbrechen() }
            if (Konto.angemeldet || pwKonten.isNotEmpty()) Knopf("Prüfen", art = KnopfArt.HAUPT, aktiv = pw.isNotBlank()) {
                scope.launch {
                    stand = "Prüfe …"
                    val ok = (pwKonten.any { Konten.geheim(it.id) == pw }) ||
                        (Konto.angemeldet && runCatching { Konto.serverWaehlen(); Api.anmelden(Konto.basis, Konto.benutzer, pw, null); true }
                            .getOrElse { it is ZweiterFaktorNoetig })
                    if (ok) weiter() else stand = "Kennwort stimmt nicht"
                }
            }
        }
    }
}

// Fingerabdruck/Gesicht (Android-Biometrie, ab Android 9)
fun biometrieFragen(c: Context, titel: String, ok: () -> Unit) {
    if (Build.VERSION.SDK_INT < 28) return
    val prompt = android.hardware.biometrics.BiometricPrompt.Builder(c).setTitle(titel)
        .setNegativeButton("PIN", c.mainExecutor) { _, _ -> }.build()
    runCatching {
        prompt.authenticate(android.os.CancellationSignal(), c.mainExecutor, object : android.hardware.biometrics.BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: android.hardware.biometrics.BiometricPrompt.AuthenticationResult?) { ok() }
        })
    }
}

// Im Kindermodus statt Konto-Knopf: Schloss → PIN → Kindermodus aus
@Composable
fun KinderSchloss() {
    RundKnopf(Symbole.Schloss, "Kindermodus beenden", hintergrund = Farbe.gruenFlaeche, farbe = Farbe.gruen) { Kinder.beendenAnfragen() }
}

// Konto im Kindermodus: gesperrt
@Composable
fun KinderGesperrt(zurueck: () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        Kopfzeile("Kindermodus", null, zurueck)
        Leer(Symbole.Kind, "Kindermodus ist an", "Einstellungen und Konto gibt es erst nach dem Beenden – mit der PIN.") {
            Knopf("Kindermodus beenden", art = KnopfArt.HAUPT, symbol = Symbole.Schloss) { Kinder.beendenAnfragen() }
        }
    }
}

// Fenster für Kindermodus (Hauptteil): PIN anlegen beim ersten Einschalten, PIN beim Beenden
@Composable
fun KinderFenster() {
    if (Kinder.pinNeuFuerKinder.value) Vollbild {
        PinNeu("PIN für den Kindermodus", abbrechen = { Kinder.pinNeuFuerKinder.value = false }) {
            Kinder.pinNeuFuerKinder.value = false
            if (Sperre.modus.value == Sperre.Modus.AUS) Sperre.modusSetzen(Sperre.Modus.KINDER)
            Kinder.einrichten(true); Kinder.an(true)
            Meldungen.zeigen("Kindermodus an – beenden nur mit der PIN")
        }
    }
    if (Kinder.beendenFrage.value) Vollbild { KinderBeenden({ Kinder.beendenFrage.value = false }) { Kinder.beendenFrage.value = false } }
}

// PIN für den Kindermodus abfragen (über allem), dann beenden
@Composable
fun KinderBeenden(abbrechen: () -> Unit, beendet: () -> Unit = {}) {
    PinFeld("Kindermodus beenden", "PIN eingeben", fertig = { p -> Sperre.pruefen(p).also { if (it) { Kinder.an(false); beendet() } } }, abbrechen = abbrechen)
}

// ── Einstellungen im Konto ──
@Composable
fun SperreKarte() {
    val c = LocalContext.current
    var neu by remember { mutableStateOf<Sperre.Modus?>(null) }
    var aendern by remember { mutableStateOf(false) }
    var aus by remember { mutableStateOf(false) }
    Karte {
        Text("PIN-Sperre", style = Schrift.abschnitt, color = Farbe.text)
        Text("4 Ziffern – für die ganze App oder nur zum Beenden des Kindermodus.", style = Schrift.klein, color = Farbe.leise)
        Segmente(listOf(Segment("Aus", null), Segment("App", null), Segment("Nur Kinder", null)), Sperre.modus.value.ordinal, breit = true) { i ->
            val m = Sperre.Modus.entries[i]
            when {
                m == Sperre.modus.value -> {}
                m == Sperre.Modus.AUS -> aus = true
                !Sperre.pinGesetzt -> neu = m
                else -> Sperre.modusSetzen(m)
            }
        }
        if (Sperre.modus.value == Sperre.Modus.APP && Build.VERSION.SDK_INT >= 28)
            Schalter("Fingerabdruck oder Gesicht", Sperre.biometrie.value, unter = "Öffnet die App; den Kindermodus beendet nur die PIN") { Sperre.biometrie(it) }
        Text(when (Sperre.modus.value) {
            Sperre.Modus.AUS -> "Ohne PIN."
            Sperre.Modus.APP -> "Fragt beim Start und nach mehr als 5 Minuten im Hintergrund."
            Sperre.Modus.KINDER -> "Die App öffnet ohne PIN. Ein eingerichteter Kindermodus schaltet sich nach dem Start und nach mehr als 5 Minuten im Hintergrund wieder ein."
        }, style = Schrift.klein, color = Farbe.leise)
        if (Sperre.pinGesetzt) Knopf("PIN ändern", art = KnopfArt.TEXT, symbol = Symbole.Schloss) { aendern = true }
    }
    neu?.let { m -> Vollbild { PinNeu(abbrechen = { neu = null }) { Sperre.modusSetzen(m); neu = null; Meldungen.zeigen("PIN gespeichert") } } }
    if (aendern) Vollbild { PinFeld("Bisherige PIN", null, fertig = { p -> Sperre.pruefen(p).also { if (it) { aendern = false; neu = Sperre.modus.value } } }, abbrechen = { aendern = false }) }
    if (aus) Vollbild { PinFeld("PIN-Sperre ausschalten", "Zur Bestätigung die PIN", fertig = { p -> Sperre.pruefen(p).also { if (it) { aus = false; Sperre.loeschen() } } }, abbrechen = { aus = false }) }
}

// Ganzer Bildschirm als Fenster (über Leisten und allem)
@Composable
fun Vollbild(inhalt: @Composable () -> Unit) {
    androidx.compose.ui.window.Dialog(onDismissRequest = {}, properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Box(Modifier.fillMaxSize().background(Farbe.grund)) { inhalt() }
    }
}
