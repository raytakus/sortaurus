package de.herdenzentrale.cloud

import android.content.Intent
import androidx.core.content.FileProvider
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Test
import java.io.File

// Teilen aus anderen Apps: Blatt für eine Datei, mehrere Dateien und Text; Direktziele; Hochladen ohne Server meldet sich verständlich.
// Die Dateien sind erzeugt (kein echtes Foto), Bildschirmfotos nach /data/local/tmp/fotos.
class TeilenTest {
    private fun log(t: String) = android.util.Log.i("CloudTest", t)
    private fun pruefen(ok: Boolean, text: String) = log((if (ok) "OK " else "FALSCH ") + text)
    private fun shell(befehl: String) {
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(befehl).use { pfd ->
            android.os.ParcelFileDescriptor.AutoCloseInputStream(pfd).readBytes()
        }
    }
    private fun foto(name: String) { Thread.sleep(2000); shell("screencap -p /data/local/tmp/fotos/$name.png"); log("Foto $name") }
    private fun warten(ms: Long, bis: () -> Boolean): Boolean {
        val ende = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < ende) { if (bis()) return true; Thread.sleep(200) }
        return bis()
    }

    @Test
    fun teilen() {
        val ins = InstrumentationRegistry.getInstrumentation()
        val c = ins.targetContext
        shell("mkdir -p /data/local/tmp/fotos")
        ins.runOnMainSync { Konto.laden(c); Ablagen.laden(c); Thema.laden(c) }
        val warAngemeldet = Konto.angemeldet
        if (!warAngemeldet) Konto.angemeldet("test", "test-token")

        // Namen
        pruefen(notizName("https://www.chefkoch.de/rezepte/123/Kuerbissuppe.html", null) == "chefkoch.de", "Notizname aus Link: „${notizName("https://www.chefkoch.de/rezepte/1", null)}“")
        pruefen(notizName("Einkaufsliste\nMilch\nBrot", null) == "Einkaufsliste", "Notizname aus erster Zeile")
        pruefen(notizName("egal", "Rezept: Kürbissuppe") == "Rezept – Kürbissuppe", "Notizname aus Betreff: „${notizName("egal", "Rezept: Kürbissuppe")}“")
        pruefen(Geteilt.sauber("a/b:c*?.pdf") == "a_b_c__.pdf", "Dateiname bereinigt: „${Geteilt.sauber("a/b:c*?.pdf")}“")

        // Zuletzt benutzte Ablagen → Direktziele im Teilen-Menü
        ins.runOnMainSync {
            Ablagen.merken(c, Ablage("0000-familie", "Familie", "/Urlaub/Ostsee 2025"))
            Ablagen.merken(c, Ablage("0000-meine", "Meine Bibliothek", "/Dokumente/Rechnungen"))
        }
        val ziele = ShortcutManagerCompat.getDynamicShortcuts(c)
        pruefen(ziele.size == 2 && ziele.all { Ablagen.KATEGORIE in (it.categories ?: emptySet()) }, "Direktziele: ${ziele.map { it.shortLabel }}")

        // Dateien über den eigenen FileProvider teilen (wie es eine andere App täte)
        fun datei(name: String, inhalt: ByteArray) = File(File(c.cacheDir, "ansicht/test-teilen"), name).apply { parentFile?.mkdirs(); writeBytes(inhalt) }
        fun uri(f: File) = FileProvider.getUriForFile(c, c.packageName + ".dateien", f)
        val pdf = datei("Rechnung Stadtwerke 2026-11.pdf", "%PDF-1.4\n% Testdatei\n".toByteArray() + ByteArray(48_000))
        val einzeln = Intent(c, TeilenActivity::class.java).setAction(Intent.ACTION_SEND).setType("application/pdf")
            .putExtra(Intent.EXTRA_STREAM, uri(pdf)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val g = Geteilt.aus(c, einzeln)
        pruefen(g.dateien.size == 1 && g.dateien[0].name == pdf.name && g.dateien[0].groesse == pdf.length(), "Geteilte Datei erkannt: ${g.dateien.map { "${it.name} (${it.groesse} B)" }}")
        ActivityScenario.launch<TeilenActivity>(einzeln).use { foto("80_teilen_datei") }

        val bilder = (1..3).map { datei("IMG_2025071${it}_1430.jpg", ByteArray(200_000 + it * 1000)) }
        val mehrere = Intent(c, TeilenActivity::class.java).setAction(Intent.ACTION_SEND_MULTIPLE).setType("image/jpeg")
            .putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(bilder.map { uri(it) })).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        ActivityScenario.launch<TeilenActivity>(mehrere).use { foto("81_teilen_mehrere") }

        val text = Intent(c, TeilenActivity::class.java).setAction(Intent.ACTION_SEND).setType("text/plain")
            .putExtra(Intent.EXTRA_TEXT, "Kürbissuppe mit Ingwer\nhttps://www.chefkoch.de/rezepte/123/Kuerbissuppe.html")
        // Hochladen ohne erreichbaren Server: der Dienst startet (solange das Blatt sichtbar ist), meldet den Fehler und beendet sich
        ActivityScenario.launch<TeilenActivity>(text).use {
            foto("82_teilen_text")
            Meldungen.aktuell.value = null
            ins.runOnMainSync { HochladenDienst.text(c, Ablage("0000-meine", "Meine Bibliothek", "/Notizen"), "Testnotiz.txt", "Hallo") }
            val gemeldet = warten(40_000) { Meldungen.aktuell.value != null }
            pruefen(gemeldet && Meldungen.aktuell.value?.text?.startsWith("Nicht hochgeladen") == true, "Hochladen ohne Server: „${Meldungen.aktuell.value?.text}“")
            foto("84_hochladen_fehler")
        }

        val ansehen = Intent(c, TeilenActivity::class.java).setAction(Intent.ACTION_VIEW).setDataAndType(uri(pdf), "application/pdf")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        ActivityScenario.launch<TeilenActivity>(ansehen).use { foto("83_oeffnen_mit") }

        // aufräumen
        ins.runOnMainSync { Ablagen.zuletzt.toList().forEach { Ablagen.vergessen(c, it) } }
        if (!warAngemeldet) Konto.abmelden()
        log("Teilentest zu Ende")
    }
}
