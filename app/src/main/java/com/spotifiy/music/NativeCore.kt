package com.spotifiy.music

/**
 * JNI bridge into libaimcore.so.
 * All trajectory / head-box / shaper math lives in native code so the
 * bytecode-level strings never describe what the numbers do.
 */
object NativeCore {

    init {
        System.loadLibrary("aimcore")
    }

    /**
     * Plans one humanized correction.
     * @return float[12]: see aim_core.cpp —
     *   [0] preDelayMs, [1] sx, [2] sy, [3] ex, [4] ey, [5] durMs,
     *   [6] mDelayMs,  [7] msx, [8] msy, [9] mex, [10] mey, [11] mDurMs
     */
    @JvmStatic external fun planDrag(
        cx: Float, cy: Float,
        dx: Float, dy: Float,
        maxStep: Float,
        jitter: Float,
        reactionMs: Float,
        salt: Long
    ): FloatArray

    /** Derives a head box from a detection box. Returns float[4] = l,t,r,b */
    @JvmStatic external fun headBox(
        l: Float, t: Float, r: Float, b: Float,
        fullBody: Boolean
    ): FloatArray

    /**
     * Probabilistic head/body gate keeping the session headshot ratio
     * inside a human distribution.
     * @return 1 = aim head this burst, 0 = aim chest
     */
    @JvmStatic external fun shaperGate(
        headShots: Int, bodyShots: Int,
        targetRatio: Float,
        allowHead: Boolean
    ): Int

    @JvmStatic external fun reseed(salt: Long)
}
