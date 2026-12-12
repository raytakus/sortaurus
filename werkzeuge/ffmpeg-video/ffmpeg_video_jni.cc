// Sortaurus: Software-Videodecoder für alte MPEG-4-Filme (XviD, DivX 4/5, DivX 3/MS-MPEG-4) mit FFmpegs libavcodec.
// Wird beim Bau der Media3-FFmpeg-Erweiterung (.github/workflows/ffmpeg.yml) mit in libffmpegJNI.so übersetzt (LGPL 2.1).
// Gegenstück: de.herdenzentrale.cloud.FfmpegVideoDekoder (Kotlin, in der App).
//
// Ablauf: Paket hinein (pts = Zeit in µs), alle fertigen Bilder in eine kleine Warteschlange (der Decoder sortiert B-Frames
// selbst um; XviD-„packed bitstream“ liefert manchmal zwei Bilder aus einem Paket und danach eins aus keinem). Je Aufruf gibt
// ffvBild das älteste Bild als YUV 4:2:0 in den Ausgabepuffer von Media3; ffvZeichnen kopiert es in die Surface (YV12).

#include <android/log.h>
#include <android/native_window.h>
#include <android/native_window_jni.h>
#include <jni.h>
#include <stdint.h>
#include <string.h>

extern "C" {
#include <libavcodec/avcodec.h>
#include <libavutil/imgutils.h>
}

#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, "sortaurus_ffv", __VA_ARGS__)

namespace {

const int kWarteschlange = 16;

struct Kontext {
  AVCodecContext* codec = nullptr;
  AVPacket* paket = nullptr;
  AVFrame* bilder[kWarteschlange] = {};
  int anzahl = 0;
  ANativeWindow* fenster = nullptr;
  jobject surface = nullptr;
  int fensterB = 0, fensterH = 0;
};

jmethodID initForYuvFrame = nullptr;
jfieldID datenFeld = nullptr, zeitFeld = nullptr, ebenenFeld = nullptr, schritteFeld = nullptr, breiteFeld = nullptr, hoeheFeld = nullptr;

bool felderHolen(JNIEnv* env, jobject puffer) {
  if (initForYuvFrame) return true;
  jclass k = env->GetObjectClass(puffer);
  initForYuvFrame = env->GetMethodID(k, "initForYuvFrame", "(IIIII)Z");
  datenFeld = env->GetFieldID(k, "data", "Ljava/nio/ByteBuffer;");
  ebenenFeld = env->GetFieldID(k, "yuvPlanes", "[Ljava/nio/ByteBuffer;");
  schritteFeld = env->GetFieldID(k, "yuvStrides", "[I");
  breiteFeld = env->GetFieldID(k, "width", "I");
  hoeheFeld = env->GetFieldID(k, "height", "I");
  zeitFeld = env->GetFieldID(k, "timeUs", "J");
  return initForYuvFrame && datenFeld && zeitFeld && ebenenFeld && schritteFeld && breiteFeld && hoeheFeld;
}

void leeren(Kontext* k) {
  for (int i = 0; i < k->anzahl; i++) av_frame_free(&k->bilder[i]);
  k->anzahl = 0;
}

int abholen(Kontext* k) {
  while (true) {
    AVFrame* f = av_frame_alloc();
    int r = avcodec_receive_frame(k->codec, f);
    if (r != 0) { av_frame_free(&f); return (r == AVERROR(EAGAIN) || r == AVERROR_EOF) ? 0 : r; }
    if (k->anzahl == kWarteschlange) { av_frame_free(&k->bilder[0]); memmove(k->bilder, k->bilder + 1, sizeof(AVFrame*) * (kWarteschlange - 1)); k->anzahl--; }
    k->bilder[k->anzahl++] = f;
  }
}

}  // namespace

extern "C" {

JNIEXPORT jboolean JNICALL Java_de_herdenzentrale_cloud_FfmpegVideoDekoder_ffvKann(JNIEnv* env, jclass, jstring name) {
  const char* n = env->GetStringUTFChars(name, nullptr);
  const AVCodec* c = avcodec_find_decoder_by_name(n);
  env->ReleaseStringUTFChars(name, n);
  return c != nullptr;
}

JNIEXPORT jlong JNICALL Java_de_herdenzentrale_cloud_FfmpegVideoDekoder_ffvInit(JNIEnv* env, jobject, jstring name, jbyteArray extra, jint b, jint h, jint threads) {
  const char* n = env->GetStringUTFChars(name, nullptr);
  const AVCodec* codec = avcodec_find_decoder_by_name(n);
  env->ReleaseStringUTFChars(name, n);
  if (!codec) { LOGE("Kein Decoder"); return 0; }
  Kontext* k = new Kontext();
  k->codec = avcodec_alloc_context3(codec);
  k->codec->width = b; k->codec->height = h;
  k->codec->thread_count = threads;
  k->codec->thread_type = FF_THREAD_SLICE;               // keine zusätzliche Bildverzögerung
  k->codec->pkt_timebase = AVRational{1, 1000000};
  if (extra) {
    int groesse = env->GetArrayLength(extra);
    k->codec->extradata = (uint8_t*) av_mallocz(groesse + AV_INPUT_BUFFER_PADDING_SIZE);
    k->codec->extradata_size = groesse;
    env->GetByteArrayRegion(extra, 0, groesse, (jbyte*) k->codec->extradata);
  }
  if (avcodec_open2(k->codec, codec, nullptr) < 0) { LOGE("avcodec_open2"); avcodec_free_context(&k->codec); delete k; return 0; }
  k->paket = av_packet_alloc();
  return (jlong) k;
}

// 0 = gut, <0 = Fehler (ein kaputtes Paket überspringen wir: der nächste Schlüsselbild-Abschnitt läuft wieder)
JNIEXPORT jint JNICALL Java_de_herdenzentrale_cloud_FfmpegVideoDekoder_ffvDekodieren(JNIEnv* env, jobject, jlong ctx, jobject daten, jint laenge, jlong zeitUs) {
  Kontext* k = (Kontext*) ctx;
  uint8_t* p = (uint8_t*) env->GetDirectBufferAddress(daten);
  av_packet_unref(k->paket);
  if (av_new_packet(k->paket, laenge) < 0) return -1;
  memcpy(k->paket->data, p, laenge);
  k->paket->pts = zeitUs;
  k->paket->dts = AV_NOPTS_VALUE;
  int r = avcodec_send_packet(k->codec, k->paket);
  if (r == AVERROR(EAGAIN)) { abholen(k); r = avcodec_send_packet(k->codec, k->paket); }
  if (r < 0 && r != AVERROR_INVALIDDATA) return r;
  int a = abholen(k);
  return a < 0 && a != AVERROR_INVALIDDATA ? a : 0;
}

// 0 = Bild geliefert, 1 = (noch) keins, -1 = Fehler
JNIEXPORT jint JNICALL Java_de_herdenzentrale_cloud_FfmpegVideoDekoder_ffvBild(JNIEnv* env, jobject, jlong ctx, jobject puffer) {
  Kontext* k = (Kontext*) ctx;
  if (k->anzahl == 0) return 1;
  if (!felderHolen(env, puffer)) return -1;
  AVFrame* f = k->bilder[0];
  memmove(k->bilder, k->bilder + 1, sizeof(AVFrame*) * (k->anzahl - 1));
  k->anzahl--;
  if (f->format != AV_PIX_FMT_YUV420P && f->format != AV_PIX_FMT_YUVJ420P) { LOGE("Pixelformat %d", f->format); av_frame_free(&f); return -1; }
  int64_t pts = f->best_effort_timestamp != AV_NOPTS_VALUE ? f->best_effort_timestamp : f->pts;
  if (pts != AV_NOPTS_VALUE) env->SetLongField(puffer, zeitFeld, pts);
  int b = f->width, h = f->height;
  int yStride = f->linesize[0], uvStride = f->linesize[1];
  if (!env->CallBooleanMethod(puffer, initForYuvFrame, b, h, yStride, uvStride, 0 /* COLORSPACE_UNKNOWN */)) { av_frame_free(&f); return -1; }
  jobject daten = env->GetObjectField(puffer, datenFeld);
  uint8_t* ziel = (uint8_t*) env->GetDirectBufferAddress(daten);
  int uvH = (h + 1) / 2;
  memcpy(ziel, f->data[0], (size_t) yStride * h);
  memcpy(ziel + (size_t) yStride * h, f->data[1], (size_t) uvStride * uvH);
  memcpy(ziel + (size_t) yStride * h + (size_t) uvStride * uvH, f->data[2], (size_t) uvStride * uvH);
  env->DeleteLocalRef(daten);
  av_frame_free(&f);
  return 0;
}

JNIEXPORT void JNICALL Java_de_herdenzentrale_cloud_FfmpegVideoDekoder_ffvZuruecksetzen(JNIEnv*, jobject, jlong ctx) {
  Kontext* k = (Kontext*) ctx;
  avcodec_flush_buffers(k->codec);
  leeren(k);
}

JNIEXPORT void JNICALL Java_de_herdenzentrale_cloud_FfmpegVideoDekoder_ffvSchliessen(JNIEnv* env, jobject, jlong ctx) {
  Kontext* k = (Kontext*) ctx;
  if (!k) return;
  leeren(k);
  av_packet_free(&k->paket);
  avcodec_free_context(&k->codec);
  if (k->fenster) ANativeWindow_release(k->fenster);
  if (k->surface) env->DeleteGlobalRef(k->surface);
  delete k;
}

// YUV aus dem Ausgabepuffer in die Surface (YV12: Y, dann V, dann U; Zeilen auf 16 Byte ausgerichtet)
JNIEXPORT jint JNICALL Java_de_herdenzentrale_cloud_FfmpegVideoDekoder_ffvZeichnen(JNIEnv* env, jobject, jlong ctx, jobject surface, jobject puffer) {
  Kontext* k = (Kontext*) ctx;
  if (!felderHolen(env, puffer)) return -1;
  if (!k->surface || !env->IsSameObject(k->surface, surface)) {
    if (k->fenster) ANativeWindow_release(k->fenster);
    if (k->surface) env->DeleteGlobalRef(k->surface);
    k->surface = env->NewGlobalRef(surface);
    k->fenster = ANativeWindow_fromSurface(env, surface);
    k->fensterB = k->fensterH = 0;
  }
  if (!k->fenster) return -1;
  int b = env->GetIntField(puffer, breiteFeld), h = env->GetIntField(puffer, hoeheFeld);
  if (b != k->fensterB || h != k->fensterH) {
    ANativeWindow_setBuffersGeometry(k->fenster, b, h, 0x32315659 /* HAL_PIXEL_FORMAT_YV12 */);
    k->fensterB = b; k->fensterH = h;
  }
  jobjectArray ebenen = (jobjectArray) env->GetObjectField(puffer, ebenenFeld);
  jintArray schritte = (jintArray) env->GetObjectField(puffer, schritteFeld);
  if (!ebenen || !schritte) return -1;
  jint st[3];
  env->GetIntArrayRegion(schritte, 0, 3, st);
  jobject ye = env->GetObjectArrayElement(ebenen, 0), ue = env->GetObjectArrayElement(ebenen, 1), ve = env->GetObjectArrayElement(ebenen, 2);
  const uint8_t* y = (const uint8_t*) env->GetDirectBufferAddress(ye);
  const uint8_t* u = (const uint8_t*) env->GetDirectBufferAddress(ue);
  const uint8_t* v = (const uint8_t*) env->GetDirectBufferAddress(ve);
  ANativeWindow_Buffer ziel;
  if (ANativeWindow_lock(k->fenster, &ziel, nullptr) != 0) return -1;
  uint8_t* d = (uint8_t*) ziel.bits;
  int zeilen = h < ziel.height ? h : ziel.height;
  int breite = b < ziel.width ? b : ziel.width;
  for (int i = 0; i < zeilen; i++) memcpy(d + (size_t) i * ziel.stride, y + (size_t) i * st[0], breite);
  int cStride = ((ziel.stride / 2) + 15) & ~15;
  int cZeilen = (zeilen + 1) / 2, cBreite = (breite + 1) / 2;
  uint8_t* dv = d + (size_t) ziel.stride * ziel.height;
  uint8_t* du = dv + (size_t) cStride * (ziel.height / 2);
  for (int i = 0; i < cZeilen; i++) {
    memcpy(dv + (size_t) i * cStride, v + (size_t) i * st[1], cBreite);
    memcpy(du + (size_t) i * cStride, u + (size_t) i * st[2], cBreite);
  }
  env->DeleteLocalRef(ye); env->DeleteLocalRef(ue); env->DeleteLocalRef(ve);
  return ANativeWindow_unlockAndPost(k->fenster);
}

}  // extern "C"
