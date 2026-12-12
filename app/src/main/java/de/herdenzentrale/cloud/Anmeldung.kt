package de.herdenzentrale.cloud

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.FormBody
import okhttp3.Request
import org.json.JSONObject
import java.net.InetAddress
import java.net.ServerSocket
import java.security.MessageDigest
import java.security.SecureRandom
import kotlin.coroutines.resume

// ── Anmeldung bei Dropbox und Microsoft (OAuth 2 mit PKCE) ──
// Der Browser zeigt die Anmeldeseite des Anbieters; danach leitet er auf http://127.0.0.1:53682/ zurück – dort hört Sortaurus
// kurz zu und nimmt den Code entgegen (wie rclone; den festen Port tragen wir beim Anbieter als Rückleitung ein).
// Kein Client-Geheimnis in der App: PKCE reicht für Apps auf dem Handy. Gespeichert wird nur das Refresh-Token (verschlüsselt).

// Fehler mit dem Schritt, in dem es hakte: Browser, Rückkehr, Code-Tausch, Prüfung
class SchrittFehler(val schritt: String, grund: String, ursache: Throwable? = null) : Exception("$schritt: $grund", ursache)

class OAuthAnbieter(
    val name: String, val autorisieren: String, val token: String, val clientId: String, val scopes: String,
    val extra: Map<String, String> = emptyMap(),
)

object OAuth {
    const val PORT = 53682
    const val RUECKLEITUNG = "http://127.0.0.1:$PORT/"

    private fun zufall(n: Int) = Base64.encodeToString(ByteArray(n).also { SecureRandom().nextBytes(it) }, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)

    // Browser öffnen, auf die Rückleitung warten, Code gegen Tokens tauschen → JSON (access_token, refresh_token, expires_in …)
    suspend fun anmelden(c: Context, a: OAuthAnbieter): JSONObject {
        val pruefer = zufall(48)
        val herausforderung = Base64.encodeToString(MessageDigest.getInstance("SHA-256").digest(pruefer.toByteArray()), Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        val zustand = zufall(16)
        val server = withContext(Dispatchers.IO) { ServerSocket(PORT, 5, InetAddress.getByName("127.0.0.1")) }
        try {
            val adresse = Uri.parse(a.autorisieren).buildUpon()
                .appendQueryParameter("client_id", a.clientId).appendQueryParameter("response_type", "code")
                .appendQueryParameter("redirect_uri", RUECKLEITUNG).appendQueryParameter("code_challenge", herausforderung)
                .appendQueryParameter("code_challenge_method", "S256").appendQueryParameter("state", zustand)
                .apply { if (a.scopes.isNotEmpty()) appendQueryParameter("scope", a.scopes); a.extra.forEach { (k, v) -> appendQueryParameter(k, v) } }
                .build()
            schritt("Browser")
            try { c.startActivity(Intent(Intent.ACTION_VIEW, adresse).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            catch (e: android.content.ActivityNotFoundException) { throw SchrittFehler("Browser", "Kein Browser gefunden", e) }
            schritt("Rückkehr")
            val code = try { withTimeout(10 * 60_000L) { rueckleitungAbwarten(server, zustand) } }
                catch (e: kotlinx.coroutines.TimeoutCancellationException) { throw SchrittFehler("Rückkehr", "Keine Rückmeldung vom Browser in 10 Minuten", e) }
                catch (e: SeafileFehler) { throw SchrittFehler("Rückkehr", e.message ?: "Anmeldung abgebrochen", e) }
            // Erst tauschen, wenn Sortaurus wieder vorn ist: im Hintergrund drosselt Android das Netz (Datensparmodus,
            // Energiesparen) – genau dann scheiterte der Tausch bisher („Unable to resolve host“). Kommt niemand zurück: nach 20 s trotzdem.
            schritt("Code-Tausch")
            withTimeoutOrNull(20_000L) { while (!Vorgaenge.appSichtbar) kotlinx.coroutines.delay(150) }
            kotlinx.coroutines.delay(400)          // das Netz der App ist nach dem Wechsel nach vorn gleich frei
            return try {
                tokens(a, FormBody.Builder().add("grant_type", "authorization_code").add("code", code).add("redirect_uri", RUECKLEITUNG)
                    .add("client_id", a.clientId).add("code_verifier", pruefer).build())
            } catch (e: java.io.IOException) { throw SchrittFehler("Code-Tausch", e.message ?: "Keine Verbindung", e)
            } catch (e: SeafileFehler) { throw SchrittFehler("Code-Tausch", e.message ?: "Abgelehnt", e) }
        } finally { runCatching { server.close() } }
    }

    // Welcher Schritt gerade läuft (für die Anzeige im Fenster)
    val schrittJetzt = androidx.compose.runtime.mutableStateOf("")
    private fun schritt(s: String) { schrittJetzt.value = s }

    // Neues Zugangstoken mit dem Refresh-Token
    suspend fun erneuern(a: OAuthAnbieter, refresh: String): JSONObject =
        tokens(a, FormBody.Builder().add("grant_type", "refresh_token").add("refresh_token", refresh).add("client_id", a.clientId)
            .apply { if (a.scopes.isNotEmpty() && a.name == "Microsoft") add("scope", a.scopes) }.build())

    // Bis zu drei Versuche: Wechselt das Handy gerade das Netz (WLAN ↔ mobil, VPN an/aus), scheitern Namensauflösung
    // oder Verbindung kurz – der Code gilt noch, solange der Anbieter ihn nicht angenommen hat
    private suspend fun tokens(a: OAuthAnbieter, form: FormBody): JSONObject {
        var letzter: java.io.IOException? = null
        for (versuch in 0 until 3) {
            if (versuch > 0) kotlinx.coroutines.delay(if (versuch == 1) 2000L else 5000L)
            try { return tokensEinmal(a, form) } catch (e: java.io.IOException) { letzter = e }
        }
        throw java.io.IOException("Keine Verbindung zu ${a.name} – wechselt das Handy gerade das Netz (WLAN, VPN)? Bitte noch einmal versuchen.", letzter)
    }

    private suspend fun tokensEinmal(a: OAuthAnbieter, form: FormBody): JSONObject = withContext(Dispatchers.IO) {
        Netz.client.newCall(Request.Builder().url(a.token).post(form).build()).execute().use { r ->
            val text = r.body?.string().orEmpty()
            if (!r.isSuccessful) throw SeafileFehler(r.code, "${a.name}: Anmeldung abgelehnt (${runCatching { JSONObject(text).optString("error_description").ifBlank { JSONObject(text).optString("error") } }.getOrDefault(r.code.toString())})")
            JSONObject(text)
        }
    }

    private suspend fun rueckleitungAbwarten(server: ServerSocket, zustand: String): String = suspendCancellableCoroutine { fort ->
        fort.invokeOnCancellation { runCatching { server.close() } }
        Thread({
            while (!server.isClosed) {
                val k = runCatching { server.accept() }.getOrNull() ?: break
                runCatching {
                    val zeile = k.getInputStream().bufferedReader().readLine() ?: ""
                    val pfad = zeile.split(' ').getOrNull(1) ?: ""
                    val u = Uri.parse("http://127.0.0.1$pfad")
                    val code = u.getQueryParameter("code"); val st = u.getQueryParameter("state"); val fehler = u.getQueryParameter("error")
                    val ok = code != null && st == zustand
                    // Die Seite holt Sortaurus gleich nach vorn (sortaurus://angemeldet) – der Knopf ist der Notnagel, falls der Browser das nicht von selbst tut
                    val zurueck = "intent://angemeldet#Intent;scheme=sortaurus;package=${BuildConfig.APPLICATION_ID};end"
                    val seite = if (ok) "<h2>Angemeldet.</h2><p>Zurück zu Sortaurus …</p><p><a href='$zurueck' style='display:inline-block;padding:14px 22px;" +
                        "border-radius:14px;background:#6750e8;color:#fff;text-decoration:none;font-weight:600'>Zurück zu Sortaurus</a></p>" +
                        "<script>setTimeout(function(){location.href='$zurueck'},300)</script>"
                        else "<h2>Nicht angemeldet</h2><p>${(fehler ?: "").replace("<", "")}</p>"
                    val html = "<!doctype html><html><head><meta charset=utf-8><meta name=viewport content='width=device-width'></head>" +
                        "<body style='font-family:sans-serif;padding:32px;text-align:center'>$seite</body></html>"
                    val b = html.toByteArray()
                    k.getOutputStream().apply { write("HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${b.size}\r\nConnection: close\r\n\r\n".toByteArray()); write(b); flush() }
                    k.close()
                    if (ok && fort.isActive) { fort.resume(code!!); return@Thread }
                    if (fehler != null && fort.isActive) { fort.cancel(SeafileFehler(400, "Anmeldung abgebrochen ($fehler)")); return@Thread }
                }
            }
        }, "OAuth-Rückleitung").apply { isDaemon = true }.start()
    }
}

// Zugangstoken mit Ablaufzeit; erneuert sich selbst über das Refresh-Token (das verschlüsselt in Konten liegt)
class Zugang(private val k: FremdKonto, private val a: OAuthAnbieter) {
    @Volatile private var token: String? = null
    @Volatile private var bis = 0L
    private val sperre = Any()

    fun jetzt(): String {
        synchronized(sperre) {
            if (token != null && System.currentTimeMillis() < bis - 60_000) return token!!
            val gespeichert = Konten.geheim(k.id) ?: throw SeafileFehler(401, "${a.name}: bitte neu anmelden")
            val o = kotlinx.coroutines.runBlocking { OAuth.erneuern(a, gespeichert) }
            token = o.getString("access_token")
            bis = System.currentTimeMillis() + o.optLong("expires_in", 3600) * 1000
            o.optString("refresh_token").takeIf { it.isNotBlank() && it != gespeichert }?.let { Konten.geheimSetzen(k.id, it) }   // Microsoft dreht es weiter
            return token!!
        }
    }
}
