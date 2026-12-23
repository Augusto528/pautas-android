// Sintetizador SoundFont (TinySoundFont) com reverberação, exposto ao Kotlin em audio/SoundFont.kt.
#include <jni.h>
#include <algorithm>
#include <cmath>
#include <vector>
#define TSF_IMPLEMENTATION
#define TSF_NO_STDIO
#include "tsf.h"

namespace {
// Limitador suave: orquestra cheia não estoura.
inline float limit(float v) { float a = std::fabs(v); return a < .7f ? v : std::copysign(.7f + .3f * std::tanh((a - .7f) / .3f), v); }

// Freeverb reduzido: 8 filtros pente + 4 passa-tudo por canal.
struct Reverb {
    struct Line { std::vector<float> b; size_t i = 0; float lp = 0; };
    Line comb[2][8], pass[2][4];
    void init(int rate) {
        const int c[8] = {1116, 1188, 1277, 1356, 1422, 1491, 1557, 1617}, p[4] = {556, 441, 341, 225};
        for (int s = 0; s < 2; s++) {
            for (int k = 0; k < 8; k++) comb[s][k].b.assign((c[k] + s * 23) * rate / 44100, 0.f);
            for (int k = 0; k < 4; k++) pass[s][k].b.assign((p[k] + s * 23) * rate / 44100, 0.f);
        }
    }
    void clear() { for (auto &r : comb) for (auto &l : r) { std::fill(l.b.begin(), l.b.end(), 0.f); l.lp = 0; } for (auto &r : pass) for (auto &l : r) std::fill(l.b.begin(), l.b.end(), 0.f); }
    void run(float *x, int n) {
        for (int f = 0; f < n; f++) {
            float in = (x[2 * f] + x[2 * f + 1]) * .015f + 1e-20f;
            for (int s = 0; s < 2; s++) {
                float o = 0;
                for (auto &l : comb[s]) { float y = l.b[l.i]; l.lp = y * .7f + l.lp * .3f; l.b[l.i] = in + l.lp * .82f; if (++l.i == l.b.size()) l.i = 0; o += y; }
                for (auto &l : pass[s]) { float y = l.b[l.i]; l.b[l.i] = o + y * .5f; o = y - o; if (++l.i == l.b.size()) l.i = 0; }
                x[2 * f + s] = limit(x[2 * f + s] * .9f + o * .55f);
            }
        }
    }
};
struct Synth { tsf *t; Reverb rev; };
inline Synth *S(jlong h) { return reinterpret_cast<Synth *>(h); }
}

#define FN(ret, name) extern "C" JNIEXPORT ret JNICALL Java_app_pautas_audio_SoundFont_##name

FN(jlong, nOpen)(JNIEnv *e, jclass, jobject buf, jint len, jint rate, jint voices) {
    tsf *t = tsf_load_memory(e->GetDirectBufferAddress(buf), len);
    if (!t) return 0;
    tsf_set_output(t, TSF_STEREO_INTERLEAVED, rate, -3.f);
    tsf_set_max_voices(t, voices);     // reserva fixa: não aloca memória na linha de áudio
    auto *s = new Synth{t, {}};
    s->rev.init(rate);
    return reinterpret_cast<jlong>(s);
}
FN(void, nClose)(JNIEnv *, jclass, jlong h) { tsf_close(S(h)->t); delete S(h); }
FN(void, nProgram)(JNIEnv *, jclass, jlong h, jint ch, jint p, jboolean drums) { tsf_channel_set_presetnumber(S(h)->t, ch, p, drums); }
FN(void, nMix)(JNIEnv *, jclass, jlong h, jint ch, jfloat v, jfloat pan) { tsf_channel_set_volume(S(h)->t, ch, v); tsf_channel_set_pan(S(h)->t, ch, pan); }
FN(void, nOn)(JNIEnv *, jclass, jlong h, jint ch, jint k, jint v) { tsf_channel_note_on(S(h)->t, ch, k, v / 127.f); }
FN(void, nOff)(JNIEnv *, jclass, jlong h, jint ch, jint k) { tsf_channel_note_off(S(h)->t, ch, k); }
FN(void, nSilence)(JNIEnv *, jclass, jlong h) { tsf_note_off_all(S(h)->t); }
FN(void, nRender)(JNIEnv *e, jclass, jlong h, jfloatArray out, jint off, jint frames) {
    float tmp[1024];
    while (frames > 0) {
        int n = frames < 512 ? frames : 512;
        tsf_render_float(S(h)->t, tmp, n, 0);
        S(h)->rev.run(tmp, n);
        e->SetFloatArrayRegion(out, off * 2, n * 2, tmp);
        off += n; frames -= n;
    }
}
