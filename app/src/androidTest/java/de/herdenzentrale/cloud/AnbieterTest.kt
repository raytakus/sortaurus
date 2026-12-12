package de.herdenzentrale.cloud

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL

// Etappe 2: echte Server im Workflow (rclone serve webdav/s3, Nextcloud im Docker) – vom Emulator aus unter 10.0.2.2.
// Für jeden Anbieter dieselbe Prüfreihe über die Tür (Api), dazu die Extras (Vorschau, Freigabe, Papierkorb, Ordner-ETag).
class AnbieterTest {
    @get:Rule val regel = createAndroidComposeRule<ComponentActivity>()
    private fun log(t: String) = android.util.Log.i("CloudTest", t)
    private fun pruefen(ok: Boolean, text: String) = log((if (ok) "OK " else "FALSCH ") + text)
    private fun warten(ms: Long) { val ende = System.currentTimeMillis() + ms; regel.waitUntil(ms + 5000) { System.currentTimeMillis() >= ende } }
    private fun shell(befehl: String) { InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(befehl).use { android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes() } }
    private fun foto(name: String) { warten(1500); shell("screencap -p /data/local/tmp/fotos/$name.png"); log("Foto $name") }

    private fun bild(): ByteArray {
        val b = Bitmap.createBitmap(1200, 900, Bitmap.Config.ARGB_8888)
        Canvas(b).drawRect(0f, 0f, 1200f, 900f, Paint().apply { shader = LinearGradient(0f, 0f, 1200f, 900f, 0xFF2E7D4F.toInt(), 0xFFA8D672.toInt(), Shader.TileMode.CLAMP) })
        return ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.JPEG, 85, it) }.toByteArray()
    }

    private fun erreichbar(adresse: String) = runCatching {
        (URL(adresse).openConnection() as HttpURLConnection).apply { connectTimeout = 8000; readTimeout = 8000 }.let { val code = it.responseCode; it.disconnect(); log("Netz $adresse → $code"); true }
    }.getOrElse { log("Netz $adresse → $it"); false }

    // Dieselbe Prüfreihe für jeden Anbieter
    // kurz = nur Grundlagen (rclones S3-Nachbau kann kein Kopieren/Umbenennen – echte S3-Dienste und S3Mock schon)
    private suspend fun reihe(c: android.content.Context, k: FremdKonto, geheim: String, kurz: Boolean = false) {
        val t = k.anbieter.titel
        Konten.hinzufuegen(k, geheim)
        val bibs = runCatching { Api.bibliotheken().filter { Speicherorte.kontoVon(it.id) == k.id } }.getOrElse { log("FALSCH $t Bibliotheken: $it"); return }
        pruefen(bibs.isNotEmpty(), "$t: Ablagen ${bibs.map { it.name }}")
        val repo = bibs.first().id
        val basis = "/Sortaurus-Probe-${System.currentTimeMillis() % 100000}"
        runCatching {
            Api.ordnerAnlegen(repo, "$basis/Unter/Tief")
            Api.bytesSpeichern(repo, "$basis/Unter", "notiz.md", "# Hallo ${k.anbieter}\n- [ ] Punkt\n".toByteArray())
            Api.bytesSpeichern(repo, basis, "bild.jpg", bild())
            val wurzel = Api.ordner(repo, basis)
            pruefen(wurzel.map { it.name to it.ordner }.sortedBy { it.first } == listOf("Unter" to true, "bild.jpg" to false), "$t: Ordner ${wurzel.map { it.name }}")
            pruefen(String(Api.bytesLaden(repo, "$basis/Unter/notiz.md")).startsWith("# Hallo"), "$t: Datei lesen")
            // gleicher Name ohne Überschreiben → „(1)“, mit Überschreiben → ersetzt
            val n2 = Api.hochladen(repo, "$basis/Unter", "notiz.md", 3, { "neu".byteInputStream() }) { _, _ -> }
            pruefen(n2 == "notiz (1).md", "$t: freier Name beim Hochladen: $n2")
            Api.bytesSpeichern(repo, "$basis/Unter", "notiz.md", "ersetzt".toByteArray())
            pruefen(String(Api.bytesLaden(repo, "$basis/Unter/notiz.md")) == "ersetzt", "$t: Überschreiben")
            if (kurz) { log("$t: Rest übersprungen (Testserver kann kein Kopieren)"); return@runCatching }
            Api.umbenennen(repo, "$basis/Unter/notiz (1).md", "zweite.md")
            Api.verschieben(repo, "$basis/Unter/zweite.md", repo, "$basis/Unter/Tief")
            pruefen(Api.ordner(repo, "$basis/Unter/Tief").map { it.name } == listOf("zweite.md"), "$t: Umbenennen + Verschieben")
            // Ordner kopieren (beim Anbieter selbst oder über das Handy) und Speicherplatz
            Api.kopieren(repo, "$basis/Unter/Tief", repo, basis, ordner = true)
            pruefen(Api.ordner(repo, "$basis/Tief").map { it.name } == listOf("zweite.md") && Api.ordner(repo, "$basis/Unter/Tief").size == 1,
                "$t: Ordner kopiert, Quelle bleibt")
            log("$t: Speicherplatz ${Api.speicherplatz(repo)}")
            // Lesen über eine einfache Adresse mit Range (Player, EXIF-Leser)
            val link = Api.downloadLink(repo, "$basis/bild.jpg")
            val v = (URL(link).openConnection() as HttpURLConnection).apply { setRequestProperty("Range", "bytes=0-99") }
            val kopf = v.inputStream.use { it.readBytes() }
            pruefen(v.responseCode == 206 && kopf.size == 100 && kopf[0] == 0xFF.toByte() && kopf[1] == 0xD8.toByte(),
                "$t: Bereich lesen über ${if (link.contains("127.0.0.1")) "Durchreiche" else "direkte Adresse"} (${v.responseCode}, ${kopf.size} Bytes)")
            // Vorschaubild: vom Server oder selbst verkleinert
            val anfrage = FotoBilder.anfrage(c, Foto(repo, "$basis/bild.jpg", "id1", 1000, 0, zeit = 0, breite = 1200, hoehe = 900, zeitQuelle = Foto.Z_DATEI, gelesen = true), 256)
            val erg = Vorschaubilder.lader(c).execute(anfrage)
            val d = (erg as? coil.request.SuccessResult)?.drawable
            pruefen(d != null, "$t: Vorschaubild ${if (Api.vorschauAnfrage(repo, "$basis/bild.jpg", 256) != null) "vom Server" else "selbst erzeugt"} ${d?.intrinsicWidth}×${d?.intrinsicHeight} ${(erg as? coil.request.ErrorResult)?.throwable ?: ""}")
            if (Api.kann(repo).ordnerKennung) {
                val a = Api.ordnerMitKennung(repo, basis, null)
                val gleich = Api.ordnerMitKennung(repo, basis, a.kennung)
                Api.bytesSpeichern(repo, "$basis/Unter/Tief", "neu.txt", "x".toByteArray())
                val danach = Api.ordnerMitKennung(repo, basis, a.kennung)
                pruefen(a.kennung != null && gleich.eintraege == null && danach.eintraege != null, "$t: Ordnerkennung merkt Änderungen in Unterordnern")
            }
            if (Api.kann(repo).freigabe) pruefen(runCatching { Api.freigabeLink(repo, "$basis/bild.jpg") }.getOrElse { "Fehler $it" }.startsWith("http"), "$t: Freigabelink")
            Api.loeschen(repo, "$basis/Unter/Tief/zweite.md")
            if (Api.kann(repo).papierkorb) {
                val weg = Api.papierkorb(repo).filter { it.name == "zweite.md" }
                pruefen(weg.isNotEmpty(), "$t: im Papierkorb (${weg.size})")
                weg.firstOrNull()?.let { g -> Api.wiederherstellen(repo, g.commit, listOf(g.pfad)) }
                pruefen(Api.ordner(repo, "$basis/Unter/Tief").any { it.name == "zweite.md" }, "$t: wiederhergestellt")
            }
            Api.loeschen(repo, basis)
            pruefen(Api.ordner(repo, "/").none { it.name == basis.trimStart('/') }, "$t: Ordner samt Inhalt gelöscht")
        }.onFailure { log("FALSCH $t abgebrochen: $it"); android.util.Log.w("CloudTest", "Anbieter", it) }
    }

    @Test
    fun anbieter() = runBlocking<Unit> {
        val c = InstrumentationRegistry.getInstrumentation().targetContext
        shell("mkdir -p /data/local/tmp/fotos")
        regel.runOnUiThread { Konto.laden(c); Offline.bereit(c); Bereiche.laden(c); Fotos.laden(c) }
        Konten.liste.toList().forEach { Konten.entfernen(it.id) }

        if (erreichbar("http://10.0.2.2:8090/")) reihe(c, FremdKonto(FremdKonto.neueId(Anbieter.WEBDAV), Anbieter.WEBDAV, "Probe-WebDAV", "http://10.0.2.2:8090", "probe"), "probe-Passwort-123")
        else log("FALSCH WebDAV-Testserver nicht erreichbar")
        if (erreichbar("http://10.0.2.2:8092/")) reihe(c, FremdKonto(FremdKonto.neueId(Anbieter.S3), Anbieter.S3, "Probe-S3", "http://10.0.2.2:8092", "probe-schluessel",
            mapOf("region" to "us-east-1")), "probe-geheim-123", kurz = true)
        else log("FALSCH S3-Testserver nicht erreichbar")
        if (erreichbar("http://10.0.2.2:8093/")) reihe(c, FremdKonto(FremdKonto.neueId(Anbieter.S3), Anbieter.S3, "Probe-S3Mock", "http://10.0.2.2:8093", "probe",
            mapOf("region" to "us-east-1", "bucket" to "probe")), "probe")
        else log("FALSCH S3Mock nicht erreichbar")
        if (erreichbar("http://10.0.2.2:8091/status.php")) reihe(c, FremdKonto(FremdKonto.neueId(Anbieter.NEXTCLOUD), Anbieter.NEXTCLOUD, "Probe-Nextcloud", "http://10.0.2.2:8091", "probe"), "probe-Passwort-123")
        else log("FALSCH Nextcloud-Testserver nicht erreichbar")

        // Bildschirm: Konten im Konto, Bibliotheken aller Anbieter auf dem Start
        Clouds.alleLaden()
        val schritt = mutableIntStateOf(0)
        regel.setContent {
            CloudThema {
                Box(Modifier.fillMaxSize().background(Farbe.grund).statusBarsPadding()) {
                    when (schritt.intValue) {
                        0 -> LazyColumn { item { KontenKarte() } }
                        1 -> StartInhalt(Clouds.liste(), Clouds.stand, "Heimnetz", {}, {}, {}, {}, {})
                    }
                }
            }
        }
        foto("240_konten")
        schritt.intValue = 1; foto("241_start_alle_anbieter")
        Konten.liste.toList().forEach { Konten.entfernen(it.id) }
        log("Anbietertest zu Ende")
    }
}
