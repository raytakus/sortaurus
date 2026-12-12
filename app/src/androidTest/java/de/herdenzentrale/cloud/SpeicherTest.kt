package de.herdenzentrale.cloud

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream

// Etappe 1 (Multi-Cloud): eine Tür (Api) für alle Speicher. Seafile bleibt der Hauptspeicher mit unveränderten Kennungen;
// weitere Konten heißen „<Konto>~<Ablage>“. Geprüft mit zwei Speichern im Arbeitsspeicher (kein Server nötig).
class SpeicherTest {
    private fun log(t: String) = android.util.Log.i("CloudTest", t)
    private fun pruefen(ok: Boolean, text: String) = log((if (ok) "OK " else "FALSCH ") + text)

    // Speicher im Arbeitsspeicher: Pfad → Inhalt; Ordner ergeben sich aus den Pfaden
    class ProbeSpeicher(private val konto: String, private val c: android.content.Context) : Speicher {
        val dateien = java.util.concurrent.ConcurrentHashMap<String, ByteArray>()
        val ordnerSet = java.util.concurrent.ConcurrentHashMap.newKeySet<String>().apply { add("/") }
        override val anbieter = Anbieter.WEBDAV
        override val kann = Faehigkeiten()
        private fun norm(p: String) = "/" + p.trim('/')
        override suspend fun bibliotheken() = listOf(Bibliothek("$konto~root", "Probe $konto", false, 0, 0, false, false))
        override suspend fun ordner(repo: String, pfad: String): List<Eintrag> {
            val o = norm(pfad).trimEnd('/') + "/"
            val d = dateien.filterKeys { it.startsWith(o) && !it.removePrefix(o).contains('/') }.map { (p, b) -> Eintrag(p.removePrefix(o), false, b.size.toLong(), 1, p.hashCode().toString()) }
            val u = ordnerSet.filter { it != "/" && it.startsWith(o) && !it.removePrefix(o).contains('/') }.map { Eintrag(it.removePrefix(o), true, 0, 1, "") }
            return (u + d).sortedBy { it.name }
        }
        override suspend fun loeschen(repo: String, pfad: String) {
            if (dateien.remove(norm(pfad)) != null) return
            val vorn = norm(pfad).trimEnd('/') + "/"
            if (ordnerSet.none { it == norm(pfad) }) throw java.io.FileNotFoundException(pfad)
            dateien.keys.removeAll { it.startsWith(vorn) }; ordnerSet.removeAll { it == norm(pfad) || it.startsWith(vorn) }
        }
        override suspend fun ordnerAnlegen(repo: String, pfad: String) {
            var p = ""; norm(pfad).trim('/').split('/').filter { it.isNotEmpty() }.forEach { p += "/$it"; ordnerSet += p }
        }
        override suspend fun ordnerNeu(repo: String, pfad: String) = ordnerAnlegen(repo, pfad)
        override suspend fun bytesLaden(repo: String, pfad: String) = dateien[norm(pfad)] ?: throw java.io.FileNotFoundException(pfad)
        override suspend fun umbenennen(repo: String, pfad: String, neuerName: String) {
            val b = dateien.remove(norm(pfad)) ?: throw java.io.FileNotFoundException(pfad)
            dateien[norm(pfad).substringBeforeLast('/') + "/" + neuerName] = b
        }
        override suspend fun verschieben(repo: String, pfad: String, zielRepo: String, zielOrdner: String) {
            val b = dateien.remove(norm(pfad)) ?: throw java.io.FileNotFoundException(pfad)
            dateien[norm(zielOrdner).trimEnd('/') + "/" + pfad.substringAfterLast('/')] = b
        }
        override suspend fun downloadLink(repo: String, pfad: String): String {
            val f = File(c.cacheDir, "probe/$konto" + norm(pfad)).apply { parentFile?.mkdirs(); writeBytes(bytesLaden(repo, pfad)) }
            return android.net.Uri.fromFile(f).toString()
        }
        override suspend fun herunterladen(repo: String, pfad: String, ziel: File, fortschritt: (Long, Long) -> Unit) {
            ziel.parentFile?.mkdirs(); ziel.writeBytes(bytesLaden(repo, pfad))
        }
        override suspend fun hochladen(repo: String, ordner: String, name: String, groesse: Long, daten: () -> InputStream,
                                       ersetzen: Boolean, ueberschreiben: Boolean, fortschritt: (Long, Long) -> Unit): String {
            ordnerAnlegen(repo, ordner)
            dateien[norm(ordner).trimEnd('/') + "/" + name] = daten().use { it.readBytes() }
            return name
        }
    }

    private fun bild(): ByteArray {
        val b = Bitmap.createBitmap(1600, 1200, Bitmap.Config.ARGB_8888)
        Canvas(b).drawRect(0f, 0f, 1600f, 1200f, Paint().apply { shader = LinearGradient(0f, 0f, 1600f, 1200f, 0xFF3E63DD.toInt(), 0xFFF5C26B.toInt(), Shader.TileMode.CLAMP) })
        return ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.JPEG, 85, it) }.toByteArray()
    }

    @Test
    fun eineTuerFuerAlle() = runBlocking<Unit> {
        val c = InstrumentationRegistry.getInstrumentation().targetContext
        InstrumentationRegistry.getInstrumentation().runOnMainSync { Konto.laden(c) }

        // 1. Seafile-Kennungen bleiben, was sie sind
        val seafileRepo = "1f0a2b3c-4d5e-6f70-8192-a3b4c5d6e7f8"
        pruefen(Speicherorte.fuer(seafileRepo) === Seafile && Api.kann(seafileRepo).ordnerKennung && Api.anbieter(seafileRepo) == Anbieter.SEAFILE,
            "Seafile-Bibliothek ohne Umzug erkannt")
        pruefen(runCatching { Speicherorte.fuer("x9zzzz~root") }.exceptionOrNull() is NichtMoeglich, "Unbekanntes Konto → klare Meldung")
        pruefen(Speicherorte.kontoVon("g3f9a1~root") == "g3f9a1" && Speicherorte.kontoVon(seafileRepo) == null, "Konto aus der Kennung")

        // 2. Zwei Probespeicher hinter der Tür
        val a = ProbeSpeicher("t1aaaa", c); val b = ProbeSpeicher("t2bbbb", c)
        Speicherorte.anmelden("t1aaaa", a); Speicherorte.anmelden("t2bbbb", b)
        Api.bytesSpeichern("t1aaaa~root", "/Projekte/Bad", "Notiz.md", "# Bad\n".toByteArray())
        Api.ordnerAnlegen("t1aaaa~root", "/Leer/Unter")
        val liste = Api.ordner("t1aaaa~root", "/Projekte/Bad")
        pruefen(liste.map { it.name } == listOf("Notiz.md") && String(Api.bytesLaden("t1aaaa~root", "/Projekte/Bad/Notiz.md")) == "# Bad\n",
            "Schreiben und Lesen über Api: ${liste.map { it.name }}")
        pruefen(Api.ordner("t1aaaa~root", "/").map { it.name to it.ordner } == listOf("Leer" to true, "Projekte" to true), "Ordner entstehen mit Eltern")
        val stand = Api.ordnerMitKennung("t1aaaa~root", "/Projekte", "egal")
        pruefen(stand.kennung == null && stand.eintraege != null, "Ohne echte Ordnerkennung immer die volle Liste")
        Api.umbenennen("t1aaaa~root", "/Projekte/Bad/Notiz.md", "Besprechung.md")
        pruefen(Api.ordner("t1aaaa~root", "/Projekte/Bad").single().name == "Besprechung.md", "Umbenennen")

        // 3. Verschieben zwischen zwei Anbietern: über das Handy, erst danach beim alten löschen
        Api.verschieben("t1aaaa~root", "/Projekte/Bad/Besprechung.md", "t2bbbb~root", "/Archiv")
        pruefen(a.dateien.isEmpty() && String(b.dateien["/Archiv/Besprechung.md"] ?: ByteArray(0)) == "# Bad\n", "Verschieben zwischen Anbietern: ${b.dateien.keys}")
        pruefen(Api.vorschauAnfrage("t1aaaa~root", "/x.jpg", 256) == null, "Kein Server-Vorschaubild bei WebDAV → selbst erzeugen")
        pruefen(runCatching { Api.freigabeLink("t1aaaa~root", "/x") }.exceptionOrNull() is NichtMoeglich, "Freigabelink: klare Meldung statt Absturz")

        // 4. Vorschaubild ohne Server: Bild holen und auf dem Handy verkleinern (Coil mit FernBild)
        Api.bytesSpeichern("t1aaaa~root", "/Fotos", "Farbverlauf.jpg", bild())
        val anfrage = coil.request.ImageRequest.Builder(c).data(FernBild("t1aaaa~root", "/Fotos/Farbverlauf.jpg", "k1", 256)).build()
        val erg = Vorschaubilder.lader(c).execute(anfrage)
        val d = (erg as? coil.request.SuccessResult)?.drawable
        pruefen(d != null && d.intrinsicWidth in 256..800, "Vorschau selbst erzeugt: ${d?.intrinsicWidth}×${d?.intrinsicHeight} (${(erg as? coil.request.ErrorResult)?.throwable})")

        // 5. Konten: Liste + verschlüsselte Zugangsdaten
        val echteFabrik = Konten.fabriken[Anbieter.WEBDAV]
        Konten.fabriken[Anbieter.WEBDAV] = { k -> ProbeSpeicher(k.id, c) }
        val k = FremdKonto(FremdKonto.neueId(Anbieter.WEBDAV), Anbieter.WEBDAV, "Probe-Server", "https://dav.example.org", "ray")
        Konten.hinzufuegen(k, "geheimes Passwort")
        val roh = c.getSharedPreferences("konten", android.content.Context.MODE_PRIVATE).getString("geheim:${k.id}", "")!!
        pruefen(Konten.geheim(k.id) == "geheimes Passwort" && !roh.contains("geheim") && roh.contains('.'), "Zugangsdaten verschlüsselt abgelegt")
        pruefen(Speicherorte.fuer("${k.id}~root").anbieter == Anbieter.WEBDAV && Api.bibliotheken().none { it.id.startsWith("t9") }, "Konto wird zum Speicher")
        Konten.entfernen(k.id)
        pruefen(Konten.nach(k.id) == null && Konten.geheim(k.id) == null && runCatching { Speicherorte.fuer("${k.id}~root") }.isFailure, "Konto entfernt, Zugang gelöscht")
        Speicherorte.abmelden("t1aaaa"); Speicherorte.abmelden("t2bbbb")
        echteFabrik?.let { Konten.fabriken[Anbieter.WEBDAV] = it }      // andere Tests im selben Lauf brauchen das echte WebDAV
        log("Speichertest zu Ende")
    }
}
