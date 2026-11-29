// aim_core.cpp — trajectory + head-box + shaper math
// Runs in our process. Knows nothing about the game, reads no game memory.

#include <jni.h>
#include <cmath>
#include <cstdint>
#include <cstdlib>

namespace {

// xorshift64* — fast, non-cryptographic, no libc noise in the binary
uint64_t g_rng = 0x9E3779B97F4A7C15ULL;

inline void seed(uint64_t s) {
    g_rng = (s == 0) ? 0x9E3779B97F4A7C15ULL : s;
}

inline uint64_t next64() {
    uint64_t x = g_rng;
    x ^= x >> 12;
    x ^= x << 25;
    x ^= x >> 27;
    g_rng = x;
    return x * 0x2545F4914F6CDD1DULL;
}

// uniform float in [lo, hi)
inline float frand(float lo, float hi) {
    const float u = (float)((next64() >> 40) * (1.0f / 16777216.0f)); // 0..1
    return lo + (hi - lo) * u;
}

inline int irand(int lo, int hi) { // inclusive
    return lo + (int)(next64() % (uint64_t)(hi - lo + 1));
}

inline float clampf(float v, float lo, float hi) {
    return v < lo ? lo : (v > hi ? hi : v);
}

// cubic ease-out: fast attack, soft landing — this is how a thumb decelerates
inline float easeOut(float t) {
    const float p = 1.0f - t;
    return 1.0f - p * p * p;
}

constexpr float kPi = 3.14159265358979f;

} // namespace

extern "C" {

// --- motion -------------------------------------------------------------

// Plan one correction from crosshair (cx,cy) toward target delta (dx,dy).
// Returns 12 floats, packed as:
//   [0]  preDelayMs   reaction time before the thumb commits
//   [1]  sx, [2] sy   swipe start (crosshair + idle jitter)
//   [3]  ex, [4] ey   swipe end (slight overshoot past the target)
//   [5]  durMs        primary swipe duration
//   [6]  mDelayMs     pause before the micro-correction
//   [7]  msx, [8] msy micro swipe start
//   [9]  mex, [10] mey micro swipe end (pulls back off the overshoot)
//   [11] mDurMs       micro swipe duration
//
// hard rules enforced here:
//   * per-swap delta clamped to maxStep  -> never a 180-degree snap
//   * every duration >= 33ms             -> never faster than a touch scan
//   * jitter on start point              -> trajectories are never identical
JNIEXPORT jfloatArray JNICALL
Java_com_spotifiy_music_NativeCore_planDrag(
        JNIEnv* env, jclass,
        jfloat cx, jfloat cy,
        jfloat dx, jfloat dy,
        jfloat maxStep,
        jfloat jitter,
        jfloat reactionMs,
        jlong  salt) {

    if (salt != 0) seed((uint64_t)salt);

    // 1. clamp the step — behavioural classifiers look for impossible angular jumps
    float len = std::sqrt(dx * dx + dy * dy);
    if (len > maxStep && len > 0.0001f) {
        const float k = maxStep / len;
        dx *= k;
        dy *= k;
        len = maxStep;
    }

    // 2. reaction delay scales with distance: far flicks take longer to "notice"
    const float distFactor = clampf(len / 300.0f, 0.0f, 1.0f);
    const float preDelay = clampf(
            reactionMs * (0.65f + 0.75f * distFactor) + frand(-25.0f, 35.0f),
            45.0f, 420.0f);

    // 3. idle jitter where the thumb lands on the glass
    const float sx = cx + frand(-jitter, jitter);
    const float sy = cy + frand(-jitter, jitter);

    // 4. overshoot 2..6% past the point, then correct back — pure mechanical humans do this
    const float over = frand(1.02f, 1.06f);
    const float ex = sx + dx * over;
    const float ey = sy + dy * over;

    // 5. duration: bigger moves take longer, always >= 33ms
    float dur = 38.0f + len * 0.22f + frand(0.0f, 55.0f);
    dur = clampf(dur, 40.0f, 260.0f);

    // 6. micro-correction: settle back off the overshoot with a small counter-drag
    const float back = frand(0.6f, 0.9f);
    const float mDelay = frand(35.0f, 110.0f);
    const float msx = ex + frand(-jitter * 0.5f, jitter * 0.5f);
    const float msy = ey + frand(-jitter * 0.5f, jitter * 0.5f);
    const float mex = msx - (ex - sx) * (1.0f - over) * back;
    const float mey = msy - (ey - sy) * (1.0f - over) * back;
    const float mDur = clampf(frand(35.0f, 90.0f), 35.0f, 120.0f);

    float out[12] = { preDelay, sx, sy, ex, ey, dur,
                     mDelay, msx, msy, mex, mey, mDur };
    jfloatArray arr = env->NewFloatArray(12);
    env->SetFloatArrayRegion(arr, 0, 12, out);
    return arr;
}

// --- head box -----------------------------------------------------------

// Derive a head box from a detection.
//   fullBody = true  -> model gave a whole person, cut the top of it
//   fullBody = false -> model already detects heads, pass through with a shrink
// returns [l, t, r, b]
JNIEXPORT jfloatArray JNICALL
Java_com_spotifiy_music_NativeCore_headBox(
        JNIEnv* env, jclass,
        jfloat l, jfloat t, jfloat r, jfloat b,
        jboolean fullBody) {

    const float w = r - l;
    const float h = b - t;

    float hl, ht, hr, hb;
    if (fullBody) {
        // head occupies roughly the top 15% of a standing figure, width ~0.42 of torso
        const float headH = h * 0.15f;
        const float headW = w * 0.42f;
        const float cx = (l + r) * 0.5f;
        hl = cx - headW * 0.5f;
        ht = t + h * 0.015f;              // hairline sits just below the bbox top
        hr = cx + headW * 0.5f;
        hb = ht + headH;
    } else {
        // shrink inward 6% so we don't aim at the silhouette edge
        hl = l + w * 0.06f;
        ht = t + h * 0.06f;
        hr = r - w * 0.06f;
        hb = b - h * 0.10f;
    }
    float out[4] = { hl, ht, hr, hb };
    jfloatArray arr = env->NewFloatArray(4);
    env->SetFloatArrayRegion(arr, 0, 4, out);
    return arr;
}

// --- statistical camouflage --------------------------------------------

// Probabilistic head/body gate.
// Keeps the observed headshot ratio inside the band a real player produces,
// instead of walking at a flat 100%.
//   headShots, bodyShots = session counts
//   targetRatio           = desired headshot rate (0..1)
// returns 1 = aim the head this burst, 0 = aim the chest.
JNIEXPORT jint JNICALL
Java_com_spotifiy_music_NativeCore_shaperGate(
        JNIEnv*, jclass,
        jint headShots, jint bodyShots,
        jfloat targetRatio,
        jboolean allowHead) {

    if (!allowHead) return 0;

    // light smoothing so the first 5 shots don't swing the decision
    const float total = (float)(headShots + bodyShots) + 6.0f;
    const float current = ((float)headShots + 2.0f) / total;

    // gentle pull toward the target band, never binary
    float p = (targetRatio - current) * 1.7f + targetRatio;
    p = clampf(p, 0.05f, 0.97f);

    // long headshot streaks cool off: a human misses the head sometimes
    if (headShots > 0 && (headShots % 7) == 0 && bodyShots < headShots / 3) {
        p *= 0.35f;
    }

    const float u = (float)((next64() >> 40) * (1.0 / 16777216.0));
    return (jint)(u < p ? 1 : 0);
}

// reset rng state between sessions
JNIEXPORT void JNICALL
Java_com_spotifiy_music_NativeCore_reseed(JNIEnv*, jclass, jlong salt) {
    seed((uint64_t)salt);
}

} // extern "C"
