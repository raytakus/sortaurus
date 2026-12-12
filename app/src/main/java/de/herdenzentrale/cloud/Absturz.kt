package de.herdenzentrale.cloud

import android.app.Application
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// Die App als Ganzes: richtet nur den Absturzbericht ein (gilt auch für den Musikdienst, der ohne Fenster läuft)
class CloudApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Absturz.einrichten(this)
        // Prüffassung (Emulator-Tests): Hänger-Gefahren (Platte/Netz im Oberflächen-Thread, nicht geschlossene Dateien) ins Protokoll
        if (BuildConfig.DEBUG) {
            android.os.StrictMode.setThreadPolicy(android.os.StrictMode.ThreadPolicy.Builder().detectNetwork().detectCustomSlowCalls().penaltyLog().build())
            android.os.StrictMode.setVmPolicy(android.os.StrictMode.VmPolicy.Builder().detectLeakedClosableObjects().detectLeakedSqlLiteObjects().penaltyLog().build())
        }
    }
}

// ── Absturzbericht: bleibt nur auf dem Handy; geteilt wird er nur, wenn man selbst auf „Bericht teilen“ tippt ──
object Absturz {
    private fun datei(c: Context) = File(c.applicationContext.filesDir, "absturz.txt")
    private fun neuMarke(c: Context) = File(c.applicationContext.filesDir, "absturz.neu")

    fun einrichten(c: Context) {
        val app = c.applicationContext
        val vorher = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching {
                val version = runCatching { app.packageManager.getPackageInfo(app.packageName, 0).versionName }.getOrNull() ?: "?"
                val text = buildString {
                    appendLine("Sortaurus $version · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) · ${Build.MANUFACTURER} ${Build.MODEL}")
                    appendLine(SimpleDateFormat("dd.MM.yyyy HH:mm:ss", Locale.GERMANY).format(Date()) + " · Thread „${t.name}“")
                    appendLine()
                    append(android.util.Log.getStackTraceString(e))
                }
                datei(app).writeText(text.take(60_000))
                neuMarke(app).writeText("1")
            }
            vorher?.uncaughtException(t, e)
        }
    }

    fun bericht(c: Context): String? = datei(c).takeIf { it.isFile }?.readText()

    // Neuer Absturz seit dem letzten Start? (meldet jeden Absturz nur einmal)
    fun neuSeitLetztemStart(c: Context): Boolean = neuMarke(c).let { f -> f.isFile.also { if (it) f.delete() } }

    fun teilen(c: Context) {
        val text = bericht(c) ?: return
        val senden = Intent(Intent.ACTION_SEND).setType("text/plain")
            .putExtra(Intent.EXTRA_SUBJECT, "Absturzbericht Sortaurus").putExtra(Intent.EXTRA_TEXT, text)
        c.startActivity(Intent.createChooser(senden, "Absturzbericht teilen").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    fun verwerfen(c: Context) { datei(c).delete(); neuMarke(c).delete() }
}

// Nach einem Absturz einmal beim nächsten Start fragen
@Composable
fun AbsturzHinweis() {
    val c = LocalContext.current
    var zeigen by remember { mutableStateOf(Absturz.neuSeitLetztemStart(c) && Absturz.bericht(c) != null) }
    if (!zeigen) return
    Fenster({ zeigen = false }, "Die App ist abgestürzt", Symbole.Fehler,
        "Beim letzten Mal wurde die App unerwartet beendet. Der Bericht hilft, den Fehler zu finden. Er enthält " +
            "technische Angaben wie Fehlerstelle, Android-Version und Gerät, manchmal auch einen Datei- oder Ordnernamen.") {
        FensterKnoepfe {
            Knopf("Schließen", art = KnopfArt.TEXT) { zeigen = false }
            Knopf("Teilen", art = KnopfArt.HAUPT, symbol = Symbole.Teilen) { zeigen = false; Absturz.teilen(c) }
        }
    }
}
