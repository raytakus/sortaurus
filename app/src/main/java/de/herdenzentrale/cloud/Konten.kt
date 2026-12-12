package de.herdenzentrale.cloud

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.compose.runtime.mutableStateListOf
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

// ── Weitere Konten neben dem Seafile-Hauptkonto (Google Drive, OneDrive, Dropbox, WebDAV, Nextcloud, ownCloud, S3) ──
// Das Seafile-Konto bleibt, wie es ist (Konto.kt). Hier stehen nur die zusätzlichen; jedes bekommt eine kurze Kennung,
// die vorne in seinen Bibliothekskennungen steht („g3f9a1~root“). Zugangsdaten (Token, Passwörter) liegen verschlüsselt
// mit einem Schlüssel aus dem Android-Schlüsselspeicher – nie im Klartext, auch nicht in Sicherungen.

data class FremdKonto(
    val id: String,                       // „g3f9a1“: Kürzel des Anbieters + Zufall, ohne „~“, „:“ und „/“
    val anbieter: Anbieter,
    val name: String,                     // was in der App steht („Google – ray@…“ zeigen wir nicht; der Nutzer benennt es)
    val adresse: String = "",             // WebDAV/Nextcloud/ownCloud/S3: Server-Adresse
    val benutzer: String = "",
    val extra: Map<String, String> = emptyMap(),   // anbieterabhängig (S3: Region, Bucket …)
) {
    fun json(): JSONObject = JSONObject().put("id", id).put("a", anbieter.name).put("n", name).put("ad", adresse).put("b", benutzer)
        .put("x", JSONObject(extra as Map<*, *>))
    companion object {
        fun aus(o: JSONObject): FremdKonto? {
            val a = Anbieter.von(o.optString("a")) ?: return null
            return FremdKonto(o.getString("id"), a, o.optString("n"), o.optString("ad"), o.optString("b"),
                o.optJSONObject("x")?.let { x -> x.keys().asSequence().associateWith { x.optString(it) } } ?: emptyMap())
        }
        fun neueId(a: Anbieter) = a.kurz + UUID.randomUUID().toString().replace("-", "").take(6)
    }
}

object Konten {
    private var prefs: SharedPreferences? = null
    val liste = mutableStateListOf<FremdKonto>()
    // Wie aus einem Konto ein Speicher wird (je Anbieter)
    val fabriken = HashMap<Anbieter, (FremdKonto) -> Speicher>().apply {
        val dav = { k: FremdKonto -> WebDavSpeicher(k) { geheim(k.id) } }
        put(Anbieter.WEBDAV, dav); put(Anbieter.NEXTCLOUD, dav); put(Anbieter.OWNCLOUD, dav)
        put(Anbieter.S3) { k -> S3Speicher(k) { geheim(k.id) } }
        put(Anbieter.DROPBOX) { k -> DropboxSpeicher(k) }
        put(Anbieter.ONEDRIVE) { k -> OneDriveSpeicher(k) }
        put(Anbieter.GOOGLE) { k -> GoogleSpeicher(k, GoogleKonto.appKontext!!) }
        put(Anbieter.SEAFILE) { k -> SeafileSpeicher(FremdSeafileZugang(k), k.id) }
        put(Anbieter.HANDY) { k -> HandySpeicher(k, GoogleKonto.appKontext!!) }
        put(Anbieter.SMB) { k -> SmbSpeicher(k) { geheim(k.id) } }
    }

    fun laden(c: Context) {
        if (prefs != null) return
        val p = c.applicationContext.getSharedPreferences("konten", Context.MODE_PRIVATE).also { prefs = it }
        GoogleKonto.appKontext = c.applicationContext
        HandyOrdnerListe.laden(c)
        liste.clear()
        runCatching { val a = JSONArray(p.getString("liste", "[]")); for (i in 0 until a.length()) FremdKonto.aus(a.getJSONObject(i))?.let { liste += it } }
        liste.forEach { verbinden(it) }
        // Standard-Cloud: früher eine Bibliothek, jetzt die Cloud (Konto) – alte Werte umrechnen
        standard.value = p.getString("standard", null)?.let { s -> if (s.length > 20 || s.contains(Speicherorte.TRENNER)) Speicherorte.kontoVon(s) ?: Clouds.HAUPT else s }
        getrennt.value = p.getBoolean("getrennt", true)
    }

    private fun merken() = prefs?.edit()?.putString("liste", JSONArray().apply { liste.forEach { put(it.json()) } }.toString())?.apply()

    private fun verbinden(k: FremdKonto) { fabriken[k.anbieter]?.invoke(k)?.let { Speicherorte.anmelden(k.id, it) } }

    fun hinzufuegen(k: FremdKonto, geheim: String?) {
        geheim?.let { geheimSetzen(k.id, it) }
        liste.removeAll { it.id == k.id }; liste += k; merken()
        verbinden(k)
    }

    fun aendern(k: FremdKonto) { val i = liste.indexOfFirst { it.id == k.id }; if (i >= 0) { liste[i] = k; merken(); verbinden(k) } }

    fun entfernen(id: String) {
        if (nach(id)?.anbieter == Anbieter.HANDY) GoogleKonto.appKontext?.let { HandyOrdnerListe.alleVergessen(it, id) }
        liste.removeAll { it.id == id }; merken()
        prefs?.edit()?.remove("geheim:$id")?.apply()
        Speicherorte.abmelden(id)
        Clouds.vergessen(id)
        if (standard.value == id) standardSetzen(null)
    }

    fun nach(id: String) = liste.firstOrNull { it.id == id }

    // ── Standard-Cloud (wo Neues landet, wenn noch kein Ordner feststeht) und Darstellung in „Dateien“ ──
    val standard = androidx.compose.runtime.mutableStateOf<String?>(null)        // Cloud-Kennung (Clouds.HAUPT oder Konto)
    val getrennt = androidx.compose.runtime.mutableStateOf(true)                 // Startseite: Clouds als Einträge (sonst oberste Ebene gemischt)
    fun standardSetzen(repo: String?) { standard.value = repo; prefs?.edit()?.putString("standard", repo)?.apply() }
    fun getrenntSetzen(an: Boolean) { getrennt.value = an; prefs?.edit()?.putBoolean("getrennt", an)?.apply() }
    // Name der Cloud zu einer Bibliothek (für Abschnitte und Übersichten)
    fun cloudName(repo: String): String = Clouds.name(Clouds.von(repo))

    // ── Zugangsdaten verschlüsselt ablegen ──
    fun geheimSetzen(id: String, wert: String) { prefs?.edit()?.putString("geheim:$id", Geheim.verschluesseln(wert))?.apply() }
    fun geheim(id: String): String? = prefs?.getString("geheim:$id", null)?.let { runCatching { Geheim.entschluesseln(it) }.getOrNull() }
}

// ── Kleine Geheimnisse (Token, Passwörter, Tresor-Schlüssel) mit AES-GCM; der Schlüssel verlässt den Schlüsselspeicher nie ──
object Geheim {
    private const val NAME = "sortaurus-geheim"

    private fun schluessel(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(NAME, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        g.init(KeyGenParameterSpec.Builder(NAME, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build())
        return g.generateKey()
    }

    fun verschluesseln(klar: String): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, schluessel()) }
        val daten = c.doFinal(klar.toByteArray())
        return Base64.encodeToString(c.iv, Base64.NO_WRAP) + "." + Base64.encodeToString(daten, Base64.NO_WRAP)
    }

    fun entschluesseln(text: String): String {
        val (iv, daten) = text.split('.', limit = 2).map { Base64.decode(it, Base64.NO_WRAP) }
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, schluessel(), GCMParameterSpec(128, iv)) }
        return String(c.doFinal(daten))
    }
}
