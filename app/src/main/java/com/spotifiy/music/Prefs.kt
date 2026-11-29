package com.spotifiy.music

import android.content.Context
import android.content.SharedPreferences

/**
 * Runtime configuration. Everything the panel changes lands here,
 * the capture loop reads it every frame.
 */
object Prefs {

    const val FILE = "cfg"

    @Volatile var aimEnabled: Boolean = true
    @Volatile var headOnly: Boolean = true
    @Volatile var autoFire: Boolean = true
    @Volatile var humanize: Boolean = true

    /** engagement cone around the crosshair, in px at 1080p-ish scale */
    @Volatile var fovPx: Float = 210f

    /** 1.0 = immediate snap, 8.0 = heavy drag. never go under ~2.5 */
    @Volatile var smooth: Float = 4.2f

    /** base reaction delay before the correction commits, ms */
    @Volatile var reactionMs: Float = 140f

    /** max px the crosshair may travel per correction — the snap ceiling */
    @Volatile var maxStepPx: Float = 190f

    /** idle jitter around the swipe origin, px */
    @Volatile var jitterPx: Float = 6f

    /** desired headshot ratio for the shaper, 0..1 */
    @Volatile var targetRatio: Float = 0.34f

    /** gain on the camera-relative correction — touch sensitivity compensation */
    @Volatile var aimGain: Float = 1.0f

    /** detections below this confidence are dropped (ceiling 0.60 — this
     *  class of quantized model rarely clears higher on stylized game art) */
    @Volatile var minConf: Float = 0.55f

    /** true when the model detects whole bodies and we cut the head from it */
    @Volatile var fullBodyModel: Boolean = true

    /** fraction of engagements that lock chest instead of head (extra camouflage) */
    @Volatile var holdBackPct: Int = 18

    /** normalized fire-button position — adjust if your HUD sits elsewhere */
    @Volatile var fireX: Float = 0.88f
    @Volatile var fireY: Float = 0.66f

    /** flip when the camera turns away from the target instead of toward it */
    @Volatile var invertCam: Boolean = false

    private lateinit var sp: SharedPreferences

    fun init(ctx: Context) {
        sp = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        aimEnabled   = sp.getBoolean("aim", true)
        headOnly     = sp.getBoolean("head", true)
        autoFire     = sp.getBoolean("fire", true)
        humanize     = sp.getBoolean("hum", true)
        fovPx        = sp.getFloat("fov", 210f)
        smooth       = sp.getFloat("smooth", 4.2f)
        reactionMs   = sp.getFloat("react", 140f)
        maxStepPx    = sp.getFloat("step", 190f)
        jitterPx     = sp.getFloat("jit", 6f)
        targetRatio  = sp.getFloat("ratio", 0.34f)
        aimGain      = sp.getFloat("gain", 1.0f)
        // ceiling 0.60: saved values above that starve this class of model
        // of detections (a maxed-out "min conf" reads as "strictest" and
        // makes the app look dead)
        minConf      = sp.getFloat("conf", 0.55f).coerceIn(0.30f, 0.60f)
        fullBodyModel= sp.getBoolean("bodymodel", true)
        holdBackPct  = sp.getInt("holdback", 18)
        fireX        = sp.getFloat("fx", 0.88f).coerceIn(0.50f, 1.0f)
        fireY        = sp.getFloat("fy", 0.66f).coerceIn(0.30f, 0.90f)
        invertCam    = sp.getBoolean("inv", false)
    }

    fun save() {
        if (!::sp.isInitialized) return
        sp.edit().apply {
            putBoolean("aim", aimEnabled)
            putBoolean("head", headOnly)
            putBoolean("fire", autoFire)
            putBoolean("hum", humanize)
            putFloat("fov", fovPx)
            putFloat("smooth", smooth)
            putFloat("react", reactionMs)
            putFloat("step", maxStepPx)
            putFloat("jit", jitterPx)
            putFloat("ratio", targetRatio)
            putFloat("gain", aimGain)
            putFloat("conf", minConf)
            putBoolean("bodymodel", fullBodyModel)
            putInt("holdback", holdBackPct)
            putFloat("fx", fireX)
            putFloat("fy", fireY)
            putBoolean("inv", invertCam)
        }.apply()
    }
}
