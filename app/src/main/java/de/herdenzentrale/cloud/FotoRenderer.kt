package de.herdenzentrale.cloud

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES30
import android.opengl.GLUtils
import android.os.Handler
import android.os.HandlerThread
import kotlinx.coroutines.android.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max
import kotlin.math.roundToInt

// ── Bildbearbeitung auf dem Grafikprozessor (OpenGL ES 3, läuft ab Android 8) ──
// Eigener Faden mit EGL-Kontext ohne Bildschirm. Ablauf je Bild:
//  1. Geometrie: Ausschnitt, Vierteldrehung, Spiegeln, Begradigen, Perspektive → Textur A
//  2. A verkleinert und weichgezeichnet (für Pop und Lichter/Schatten mit örtlicher Maske) → G
//  3. A leicht weichgezeichnet (Schärfen, Entrauschen) → K
//  4. Farbe und Tonwerte, Filter, Vignette → Ausgabe, zurück in ein Bitmap
// Vorschau und Speichern laufen durch denselben Weg, nur in anderer Größe – darum sieht das Ergebnis aus wie die Vorschau.
class FotoRenderer : AutoCloseable {
    private val faden = HandlerThread("FotoGL").apply { start() }
    private val handler = Handler(faden.looper)
    private val ausfuehrer = handler.asCoroutineDispatcher()
    private var dpy: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var ctx: EGLContext = EGL14.EGL_NO_CONTEXT
    private var surf: EGLSurface = EGL14.EGL_NO_SURFACE
    private var progGeo = 0; private var progBlur = 0; private var progKopie = 0; private var progFarbe = 0
    private var vbo = 0
    private var quelle = 0; private var quelleB = 0; private var quelleH = 0
    private var kurve = 0; private var kurveFilter: String? = "-"
    var maxTextur = 4096; private set
    private val ziele = HashMap<String, IntArray>()       // „w×h:name“ → (Textur, Framebuffer)

    suspend fun <T> auf(block: () -> T): T = withContext(ausfuehrer) { if (ctx == EGL14.EGL_NO_CONTEXT) start(); block() }

    private fun start() {
        dpy = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val v = IntArray(2); check(EGL14.eglInitialize(dpy, v, 0, v, 1)) { "EGL nicht verfügbar" }
        val cfgs = arrayOfNulls<EGLConfig>(1); val n = IntArray(1)
        EGL14.eglChooseConfig(dpy, intArrayOf(EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, 0x40 /* EGL_OPENGL_ES3_BIT */, EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT, EGL14.EGL_NONE), 0, cfgs, 0, 1, n, 0)
        check(n[0] > 0) { "Keine passende Grafikeinstellung (OpenGL ES 3)" }
        ctx = EGL14.eglCreateContext(dpy, cfgs[0], EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0)
        check(ctx != EGL14.EGL_NO_CONTEXT) { "OpenGL ES 3 nicht verfügbar" }
        surf = EGL14.eglCreatePbufferSurface(dpy, cfgs[0], intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0)
        EGL14.eglMakeCurrent(dpy, surf, surf, ctx)
        val m = IntArray(1); GLES30.glGetIntegerv(GLES30.GL_MAX_TEXTURE_SIZE, m, 0); maxTextur = m[0]
        progGeo = programm(GEO); progBlur = programm(BLUR); progKopie = programm(KOPIE); progFarbe = programm(FARBE)
        val b = IntArray(1); GLES30.glGenBuffers(1, b, 0); vbo = b[0]
        val daten = floatArrayOf(-1f, -1f, 0f, 0f, 1f, -1f, 1f, 0f, -1f, 1f, 0f, 1f, 1f, 1f, 1f, 1f)
        val fb = ByteBuffer.allocateDirect(daten.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().put(daten).also { it.position(0) }
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, daten.size * 4, fb, GLES30.GL_STATIC_DRAW)
    }

    // Ausgangsbild hochladen (wird so lange benutzt, bis ein anderes kommt)
    suspend fun quelleSetzen(b: Bitmap) = auf {
        if (quelle == 0) { val t = IntArray(1); GLES30.glGenTextures(1, t, 0); quelle = t[0] }
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, quelle)
        GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, b, 0)
        GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)
        param(GLES30.GL_LINEAR_MIPMAP_LINEAR)
        quelleB = b.width; quelleH = b.height
    }

    // Größe des Ergebnisses (Ausschnitt im gedrehten Bild), lange Seite höchstens maxSeite
    fun ausgabeGroesse(r: FotoRezept, b: Int = quelleB, h: Int = quelleH, maxSeite: Int = Int.MAX_VALUE): Pair<Int, Int> {
        val (gb, gh) = if (r.drehung % 2 == 1) h to b else b to h
        val a = r.ausschnitt
        val w = (gb * (a[2] - a[0])).coerceAtLeast(1f); val hh = (gh * (a[3] - a[1])).coerceAtLeast(1f)
        val f = minOf(1f, maxSeite / max(w, hh))
        return (w * f).roundToInt().coerceAtLeast(1) to (hh * f).roundToInt().coerceAtLeast(1)
    }

    suspend fun zeichnen(r: FotoRezept, maxSeite: Int, mitMarkierungen: Boolean = true): Bitmap = auf {
        check(quelle != 0) { "Kein Bild geladen" }
        val (w, h) = ausgabeGroesse(r, maxSeite = minOf(maxSeite, maxTextur))
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo)

        // 1. Geometrie
        val a = ziel(w, h, "a")
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, a[1]); GLES30.glViewport(0, 0, w, h)
        GLES30.glUseProgram(progGeo); attribute(progGeo)
        textur(progGeo, "uBild", 0, quelle)
        val gedreht = r.drehung % 2 == 1
        val seite = if (gedreht) quelleH.toFloat() / quelleB else quelleB.toFloat() / quelleH
        uni(progGeo, "uAus", r.ausschnitt[0], r.ausschnitt[1], r.ausschnitt[2], r.ausschnitt[3])
        uni(progGeo, "uSeite", seite); uni(progGeo, "uWinkel", Math.toRadians(r.begradigen.toDouble()).toFloat())
        uni(progGeo, "uPersp", r.perspektiveH * 0.5f, r.perspektiveV * 0.5f)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(progGeo, "uDreh"), ((r.drehung % 4) + 4) % 4)
        uni(progGeo, "uSpiegel", if (r.spiegeln) 1f else 0f)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, a[0]); GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D); param(GLES30.GL_LINEAR_MIPMAP_LINEAR)

        // 2. Grob weichgezeichnet (lange Seite 256 px, Gauß in zwei Richtungen)
        val gf = 256f / max(w, h)
        val gw = (w * gf).roundToInt().coerceAtLeast(8); val gh = (h * gf).roundToInt().coerceAtLeast(8)
        val g1 = ziel(gw, gh, "g1"); val g2 = ziel(gw, gh, "g2")
        kopie(a[0], g1, gw, gh)
        blur(g1[0], g2, gw, gh, 1f / gw * 3f, 0f); blur(g2[0], g1, gw, gh, 0f, 1f / gh * 3f)
        blur(g1[0], g2, gw, gh, 1f / gw * 3f, 0f); blur(g2[0], g1, gw, gh, 0f, 1f / gh * 3f)

        // 3. Leicht weichgezeichnet (Abstand im Verhältnis zur Bildgröße – Vorschau und Speichern sehen gleich aus)
        val fein = r.wert(Regler.SCHAERFEN) > 0 || r.wert(Regler.ENTRAUSCHEN) > 0
        val k1 = if (fein) ziel(w, h, "k1") else a
        if (fein) {
            val k2 = ziel(w, h, "k2")
            val px = max(w, h) / 1500f
            blur(a[0], k2, w, h, px / w, 0f); blur(k2[0], k1, w, h, 0f, px / h)
        }

        // 4. Farbe, Tonwerte, Filter, Vignette
        val f = FotoFilter.von(r.filter)
        if (f?.id != kurveFilter) kurveLaden(f)
        val aus = ziel(w, h, "aus")
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, aus[1]); GLES30.glViewport(0, 0, w, h)
        GLES30.glUseProgram(progFarbe); attribute(progFarbe)
        textur(progFarbe, "uBild", 0, a[0]); textur(progFarbe, "uKlein", 1, k1[0]); textur(progFarbe, "uGross", 2, g1[0]); textur(progFarbe, "uKurve", 3, kurve)
        fun w(rg: Regler) = r.wert(rg) / 100f
        uni(progFarbe, "uHell", w(Regler.HELLIGKEIT)); uni(progFarbe, "uKontrast", w(Regler.KONTRAST))
        uni(progFarbe, "uWeiss", w(Regler.WEISSPUNKT)); uni(progFarbe, "uSchwarz", w(Regler.SCHWARZPUNKT))
        uni(progFarbe, "uLichter", w(Regler.LICHTER)); uni(progFarbe, "uSchatten", w(Regler.SCHATTEN))
        uni(progFarbe, "uSaett", w(Regler.SAETTIGUNG)); uni(progFarbe, "uDyn", w(Regler.DYNAMIK))
        uni(progFarbe, "uWaerme", w(Regler.WAERME)); uni(progFarbe, "uToen", w(Regler.TOENUNG))
        uni(progFarbe, "uHaut", w(Regler.HAUTTON)); uni(progFarbe, "uBlau", w(Regler.BLAUTON))
        uni(progFarbe, "uPop", w(Regler.POP)); uni(progFarbe, "uSchaerf", w(Regler.SCHAERFEN)); uni(progFarbe, "uRausch", w(Regler.ENTRAUSCHEN))
        uni(progFarbe, "uVign", w(Regler.VIGNETTE))
        uni(progFarbe, "uFilter", if (f != null) r.filterStaerke else 0f)
        uni(progFarbe, "uFSaett", f?.saettigung ?: 0f); uni(progFarbe, "uFGrau", if (f?.grau == true) 1f else 0f); uni(progFarbe, "uFTon", f?.tonStaerke ?: 0f)
        farbe(progFarbe, "uFSchatten", f?.schatten ?: 0x808080); farbe(progFarbe, "uFLichter", f?.lichter ?: 0x808080)
        uni(progFarbe, "uSeiten", w.toFloat() / max(w, h), h.toFloat() / max(w, h))
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)

        // Zurücklesen: Zeile 0 des Framebuffers ist bei uns oben im Bild – passt direkt ins Bitmap
        val puffer = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder())
        GLES30.glReadPixels(0, 0, w, h, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, puffer)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        puffer.position(0); bmp.copyPixelsFromBuffer(puffer)
        if (mitMarkierungen) markieren(bmp, r)
        bmp
    }

    private fun kopie(von: Int, nach: IntArray, w: Int, h: Int) {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, nach[1]); GLES30.glViewport(0, 0, w, h)
        GLES30.glUseProgram(progKopie); attribute(progKopie); textur(progKopie, "uBild", 0, von)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
    }

    private fun blur(von: Int, nach: IntArray, w: Int, h: Int, dx: Float, dy: Float) {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, nach[1]); GLES30.glViewport(0, 0, w, h)
        GLES30.glUseProgram(progBlur); attribute(progBlur); textur(progBlur, "uBild", 0, von)
        uni(progBlur, "uSchritt", dx, dy)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
    }

    private fun kurveLaden(f: FotoFilter?) {
        if (kurve == 0) { val t = IntArray(1); GLES30.glGenTextures(1, t, 0); kurve = t[0] }
        val daten = f?.kurven() ?: ByteArray(256 * 4) { i -> if (i % 4 == 3) 255.toByte() else (i / 4).toByte() }
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, kurve)
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA, 256, 1, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, ByteBuffer.wrap(daten))
        param(GLES30.GL_LINEAR)
        kurveFilter = f?.id
    }

    // Zeichnungen und Text: in Anteilen des Ergebnisses, darum unabhängig von der Größe
    private fun markieren(b: Bitmap, r: FotoRezept) {
        if (r.striche.isEmpty() && r.texte.isEmpty()) return
        val cv = Canvas(b)
        val lang = max(b.width, b.height).toFloat()
        for (s in r.striche) {
            if (s.punkte.isEmpty()) continue
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
                strokeWidth = s.breite * lang; color = s.farbe
                if (s.marker) { alpha = 110; strokeCap = Paint.Cap.SQUARE }
            }
            val pfad = Path()
            s.punkte.forEachIndexed { i, (x, y) -> if (i == 0) pfad.moveTo(x * b.width, y * b.height) else pfad.lineTo(x * b.width, y * b.height) }
            if (s.punkte.size == 1) pfad.lineTo(s.punkte[0].first * b.width + 0.5f, s.punkte[0].second * b.height)
            cv.drawPath(pfad, p)
        }
        for (t in r.texte) {
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = t.farbe; textSize = t.groesse * lang; textAlign = Paint.Align.CENTER
                typeface = android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
                setShadowLayer(textSize * 0.08f, 0f, textSize * 0.03f, 0x66000000)
            }
            cv.drawText(t.text, t.x * b.width, t.y * b.height - (p.ascent() + p.descent()) / 2, p)
        }
    }

    // ── Hilfen ──
    private fun ziel(w: Int, h: Int, name: String): IntArray = ziele.getOrPut("$w×$h:$name") {
        // alte Größen dieses Namens freigeben
        ziele.keys.filter { it.endsWith(":$name") }.forEach { k -> ziele.remove(k)?.let { GLES30.glDeleteTextures(1, it, 0); GLES30.glDeleteFramebuffers(1, it, 1) } }
        val t = IntArray(1); GLES30.glGenTextures(1, t, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, t[0])
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, w, h, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null)
        param(GLES30.GL_LINEAR)
        val fb = IntArray(1); GLES30.glGenFramebuffers(1, fb, 0)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fb[0])
        GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, t[0], 0)
        intArrayOf(t[0], fb[0])
    }

    private fun param(min: Int) {
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, min)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
    }

    private fun attribute(p: Int) {
        val pos = GLES30.glGetAttribLocation(p, "aPos"); val uv = GLES30.glGetAttribLocation(p, "aUv")
        GLES30.glEnableVertexAttribArray(pos); GLES30.glVertexAttribPointer(pos, 2, GLES30.GL_FLOAT, false, 16, 0)
        GLES30.glEnableVertexAttribArray(uv); GLES30.glVertexAttribPointer(uv, 2, GLES30.GL_FLOAT, false, 16, 8)
    }

    private fun textur(p: Int, name: String, einheit: Int, t: Int) {
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + einheit); GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, t)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(p, name), einheit)
    }
    private fun uni(p: Int, n: String, a: Float) = GLES30.glUniform1f(GLES30.glGetUniformLocation(p, n), a)
    private fun uni(p: Int, n: String, a: Float, b: Float) = GLES30.glUniform2f(GLES30.glGetUniformLocation(p, n), a, b)
    private fun uni(p: Int, n: String, a: Float, b: Float, c: Float, d: Float) = GLES30.glUniform4f(GLES30.glGetUniformLocation(p, n), a, b, c, d)
    private fun farbe(p: Int, n: String, rgb: Int) = GLES30.glUniform3f(GLES30.glGetUniformLocation(p, n), (rgb shr 16 and 0xFF) / 255f, (rgb shr 8 and 0xFF) / 255f, (rgb and 0xFF) / 255f)

    private fun programm(frag: String): Int {
        fun shader(typ: Int, quelle: String): Int {
            val s = GLES30.glCreateShader(typ)
            GLES30.glShaderSource(s, quelle); GLES30.glCompileShader(s)
            val ok = IntArray(1); GLES30.glGetShaderiv(s, GLES30.GL_COMPILE_STATUS, ok, 0)
            check(ok[0] != 0) { "Shader: " + GLES30.glGetShaderInfoLog(s) }
            return s
        }
        val p = GLES30.glCreateProgram()
        GLES30.glAttachShader(p, shader(GLES30.GL_VERTEX_SHADER, ECKEN)); GLES30.glAttachShader(p, shader(GLES30.GL_FRAGMENT_SHADER, frag))
        GLES30.glLinkProgram(p)
        val ok = IntArray(1); GLES30.glGetProgramiv(p, GLES30.GL_LINK_STATUS, ok, 0)
        check(ok[0] != 0) { "Programm: " + GLES30.glGetProgramInfoLog(p) }
        return p
    }

    override fun close() {
        handler.post {
            if (dpy != EGL14.EGL_NO_DISPLAY) {
                EGL14.eglMakeCurrent(dpy, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                EGL14.eglDestroySurface(dpy, surf); EGL14.eglDestroyContext(dpy, ctx); EGL14.eglTerminate(dpy)
            }
            ctx = EGL14.EGL_NO_CONTEXT
            faden.quitSafely()
        }
    }

    companion object {
        private const val ECKEN = """#version 300 es
in vec2 aPos; in vec2 aUv; out vec2 vUv;
void main() { vUv = aUv; gl_Position = vec4(aPos, 0.0, 1.0); }"""

        private const val KOPIE = """#version 300 es
precision highp float;
in vec2 vUv; out vec4 o; uniform sampler2D uBild;
void main() { o = texture(uBild, vUv); }"""

        // Gauß mit 9 Abtastungen in eine Richtung
        private const val BLUR = """#version 300 es
precision highp float;
in vec2 vUv; out vec4 o; uniform sampler2D uBild; uniform vec2 uSchritt;
void main() {
  vec4 s = texture(uBild, vUv) * 0.2270270;
  s += (texture(uBild, vUv + uSchritt * 1.3846154) + texture(uBild, vUv - uSchritt * 1.3846154)) * 0.3162162;
  s += (texture(uBild, vUv + uSchritt * 3.2307692) + texture(uBild, vUv - uSchritt * 3.2307692)) * 0.0702703;
  o = s;
}"""

        // Ausgabepunkt → Punkt im Original: Ausschnitt, Begradigen + Perspektive (um die Mitte), Spiegeln, Vierteldrehung
        private const val GEO = """#version 300 es
precision highp float;
in vec2 vUv; out vec4 o;
uniform sampler2D uBild; uniform vec4 uAus; uniform float uSeite; uniform float uWinkel; uniform vec2 uPersp; uniform int uDreh; uniform float uSpiegel;
void main() {
  vec2 p = vec2(mix(uAus.x, uAus.z, vUv.x), mix(uAus.y, uAus.w, vUv.y));
  vec2 q = (p - 0.5) * vec2(uSeite, 1.0);
  float c = cos(uWinkel), s = sin(uWinkel);
  q = vec2(c * q.x + s * q.y, -s * q.x + c * q.y);
  float w = 1.0 + uPersp.x * q.x / max(uSeite, 0.001) + uPersp.y * q.y;
  q /= w;
  p = q / vec2(uSeite, 1.0) + 0.5;
  if (uSpiegel > 0.5) p.x = 1.0 - p.x;
  vec2 t;
  if (uDreh == 1) t = vec2(p.y, 1.0 - p.x);
  else if (uDreh == 2) t = vec2(1.0 - p.x, 1.0 - p.y);
  else if (uDreh == 3) t = vec2(1.0 - p.y, p.x);
  else t = p;
  if (t.x < 0.0 || t.x > 1.0 || t.y < 0.0 || t.y > 1.0) o = vec4(0.0, 0.0, 0.0, 1.0);
  else o = texture(uBild, t);
}"""

        private const val FARBE = """#version 300 es
precision highp float;
in vec2 vUv; out vec4 o;
uniform sampler2D uBild, uKlein, uGross, uKurve;
uniform float uHell, uKontrast, uWeiss, uSchwarz, uLichter, uSchatten, uSaett, uDyn, uWaerme, uToen, uHaut, uBlau, uPop, uSchaerf, uRausch, uVign;
uniform float uFilter, uFSaett, uFGrau, uFTon; uniform vec3 uFSchatten, uFLichter; uniform vec2 uSeiten;
float luma(vec3 c) { return dot(c, vec3(0.2126, 0.7152, 0.0722)); }
vec3 hsv(vec3 c) {
  vec4 K = vec4(0.0, -1.0 / 3.0, 2.0 / 3.0, -1.0);
  vec4 p = mix(vec4(c.bg, K.wz), vec4(c.gb, K.xy), step(c.b, c.g));
  vec4 q = mix(vec4(p.xyw, c.r), vec4(c.r, p.yzx), step(p.x, c.r));
  float d = q.x - min(q.w, q.y); float e = 1.0e-10;
  return vec3(abs(q.z + (q.w - q.y) / (6.0 * d + e)), d / (q.x + e), q.x);
}
vec3 rgb(vec3 c) {
  vec4 K = vec4(1.0, 2.0 / 3.0, 1.0 / 3.0, 3.0);
  vec3 p = abs(fract(c.xxx + K.xyz) * 6.0 - K.www);
  return c.z * mix(K.xxx, clamp(p - K.xxx, 0.0, 1.0), c.y);
}
float tonNah(float h, float mitte, float breite) { float d = abs(fract(h - mitte + 0.5) - 0.5); return 1.0 - smoothstep(breite * 0.5, breite, d); }
vec3 ueberlagern(vec3 b, vec3 t) { return mix(2.0 * b * t, 1.0 - 2.0 * (1.0 - b) * (1.0 - t), step(0.5, b)); }
void main() {
  vec3 c = texture(uBild, vUv).rgb;
  vec3 k = texture(uKlein, vUv).rgb;
  vec3 g = texture(uGross, vUv).rgb;
  // Entrauschen (an Kanten schwächer), Schärfen, Pop (örtlicher Kontrast in den Mitteltönen)
  float kante = length(c - k);
  c = mix(c, k, uRausch * (1.0 - smoothstep(0.02, 0.12, kante)));
  c += (c - k) * uSchaerf * 2.5;
  float L = luma(c);
  float mitte = 1.0 - pow(abs(L - 0.5) * 2.0, 2.0);
  c += (c - g) * uPop * 0.9 * mitte;
  // Schwarz- und Weißpunkt
  float bp = uSchwarz * 0.12; float wp = 1.0 - uWeiss * 0.15;
  c = (c - bp) / max(0.05, wp - bp);
  // Lichter und Schatten mit örtlicher Maske (weichgezeichnete Helligkeit)
  float Lm = mix(luma(clamp(c, 0.0, 1.0)), luma(g), 0.6);
  float sm = 1.0 - smoothstep(0.0, 0.55, Lm); sm *= sm;
  float hm = smoothstep(0.45, 1.0, Lm); hm *= hm;
  c += uSchatten * 0.5 * sm * mix(c, 1.0 - c, step(0.0, uSchatten));
  c += uLichter * 0.5 * hm * mix(c, 1.0 - c, step(0.0, uLichter));
  c = clamp(c, 0.0, 1.0);
  // Helligkeit: Mitteltöne heben/senken, ohne Weiß und Schwarz zu verschieben
  c = pow(c, vec3(1.0 / (1.0 + uHell * (uHell > 0.0 ? 0.9 : 0.5))));
  // Kontrast: S-Kurve bzw. flacher
  vec3 s = c * c * (3.0 - 2.0 * c);
  c = uKontrast >= 0.0 ? mix(c, s, uKontrast) : mix(c, 0.5 + (c - 0.5) * 0.45, -uKontrast);
  // Wärme und Tönung
  c *= vec3(1.0 + uWaerme * 0.12, 1.0 - uToen * 0.09, 1.0 - uWaerme * 0.14);
  // Sättigung und Dynamik (schont schon kräftige Farben)
  float l2 = luma(c);
  float s0 = max(max(c.r, c.g), c.b) - min(min(c.r, c.g), c.b);
  c = mix(vec3(l2), c, 1.0 + uSaett);
  c = mix(vec3(l2), c, 1.0 + uDyn * (1.0 - clamp(s0, 0.0, 1.0)) * 1.2);
  // Hautton (Orange) und Blautöne
  vec3 h = hsv(clamp(c, 0.0, 1.0));
  float haut = tonNah(h.x, 0.07, 0.07) * smoothstep(0.08, 0.25, h.y);
  h.x = fract(h.x - uHaut * 0.025 * haut); h.y *= 1.0 + uHaut * 0.25 * haut;
  float blau = tonNah(h.x, 0.6, 0.1) * smoothstep(0.08, 0.25, h.y);
  h.y *= 1.0 + uBlau * 0.5 * blau; h.z *= 1.0 + uBlau * 0.06 * blau;
  c = rgb(vec3(h.x, clamp(h.y, 0.0, 1.0), h.z));
  // Filter: Kurven je Kanal, Sättigung, Tönung von Schatten/Lichtern
  if (uFilter > 0.0) {
    vec3 f = clamp(c, 0.0, 1.0);
    if (uFGrau > 0.5) f = vec3(luma(f));
    f = vec3(texture(uKurve, vec2(f.r, 0.5)).r, texture(uKurve, vec2(f.g, 0.5)).g, texture(uKurve, vec2(f.b, 0.5)).b);
    float lf = luma(f);
    f = mix(vec3(lf), f, 1.0 + uFSaett);
    vec3 ton = mix(uFSchatten, uFLichter, smoothstep(0.15, 0.85, lf));
    f = mix(f, ueberlagern(clamp(f, 0.0, 1.0), ton), uFTon);
    c = mix(c, f, uFilter);
  }
  // Vignette: dunkle (positiv) oder helle (negativ) Ecken
  vec2 d = (vUv - 0.5) * uSeiten;
  float r = length(d) / length(uSeiten * 0.5);
  float vm = smoothstep(0.35, 1.05, r);
  if (uVign > 0.0) c *= 1.0 - uVign * 0.65 * vm; else c = mix(c, vec3(1.0), -uVign * 0.55 * vm);
  o = vec4(clamp(c, 0.0, 1.0), 1.0);
}"""
    }
}

// ── „Verbessern“: aus dem Histogramm Tonwerte, Weißabgleich und etwas Farbe bestimmen – setzt nur Regler, die man sieht ──
object FotoAuto {
    fun werte(b: Bitmap): Map<Regler, Float> {
        val klein = Bitmap.createScaledBitmap(b, 128, (128f * b.height / b.width).roundToInt().coerceAtLeast(16), true)
        val px = IntArray(klein.width * klein.height); klein.getPixels(px, 0, klein.width, 0, 0, klein.width, klein.height)
        val hist = IntArray(256)
        var sr = 0.0; var sg = 0.0; var sb = 0.0; var sat = 0.0
        for (p in px) {
            val r = p shr 16 and 0xFF; val g = p shr 8 and 0xFF; val bl = p and 0xFF
            hist[(r * 54 + g * 183 + bl * 19) shr 8]++
            sr += r; sg += g; sb += bl
            sat += (maxOf(r, g, bl) - minOf(r, g, bl)) / 255.0
        }
        val n = px.size
        fun perzentil(q: Double): Int { var s = 0; for (i in 0 until 256) { s += hist[i]; if (s >= n * q) return i }; return 255 }
        val tief = perzentil(0.005); val hoch = perzentil(0.995); val mitte = perzentil(0.5)
        val w = HashMap<Regler, Float>()
        if (tief > 6) w[Regler.SCHWARZPUNKT] = (tief / 255f / 0.12f * 100f).coerceAtMost(45f)
        if (hoch < 248) w[Regler.WEISSPUNKT] = ((255 - hoch) / 255f / 0.15f * 100f).coerceAtMost(45f)
        if (mitte < 95) w[Regler.SCHATTEN] = ((95 - mitte) / 95f * 40f).coerceAtMost(35f)
        if (mitte > 170) w[Regler.LICHTER] = -((mitte - 170) / 85f * 35f).coerceAtMost(30f)
        // Grauwelt: Farbstich etwas ausgleichen (nur halb – Abendlicht soll warm bleiben)
        val mr = sr / n; val mb = sb / n; val mg = sg / n
        val stich = ((mr - mb) / maxOf(1.0, (mr + mg + mb) / 3)).toFloat()
        if (kotlin.math.abs(stich) > 0.08f) w[Regler.WAERME] = (-stich * 60f).coerceIn(-25f, 25f)
        val mittelSat = sat / n
        if (mittelSat < 0.25) w[Regler.DYNAMIK] = ((0.25 - mittelSat) / 0.25 * 30).toFloat().coerceIn(5f, 30f)
        w[Regler.POP] = 12f
        return w
    }
}
