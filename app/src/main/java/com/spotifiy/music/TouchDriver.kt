package com.spotifiy.music

import kotlin.math.hypot

/**
 * Turns aim plans into shell-level touch events.
 *
 * `input swipe` runs as shell and lands in the game's input queue exactly
 * like a finger — no MotionEvent object crosses a process boundary, no
 * library inside the game, no overlay the game can enumerate as a cheat.
 *
 * Latency note: each command round-trips app_process (~15-40ms). We batch
 * the two segments of a plan back-to-back and never queue more than one
 * correction at a time, so the loop self-throttles to realistic thumb speed.
 */
class TouchDriver(private val shell: ShizukuShell) {

    /** true when the last command was accepted */
    var lastOk = false
        private set

    /**
     * Executes a plan produced by NativeCore.planDrag.
     * Coordinates are in screen pixels.
     */
    fun play(plan: FloatArray) {
        if (!shell.isReady) return
        if (plan.size < 12) { Stats.planBad++; return }

        val preDelay  = plan[0].toLong()
        val sx = plan[1]; val sy = plan[2]
        val ex = plan[3]; val ey = plan[4]
        val dur = plan[5].toLong().coerceIn(40L, 300L)

        val mDelay = plan[6].toLong()
        val msx = plan[7]; val msy = plan[8]
        val mex = plan[9]; val mey = plan[10]
        val mDur = plan[11].toLong().coerceIn(35L, 150L)

        // reaction delay is slept by the caller so we don't block input;
        // here we just emit the drag itself.
        shell.execAsync("$IN swipe ${sx.i()} ${sy.i()} ${ex.i()} ${ey.i()} $dur")

        // micro-correction after the overshoot settles
        if (mDur > 0 && (hypot(mex - msx, mey - msy) > 1.5f)) {
            // sleep takes SECONDS with decimal precision: 57ms -> 0.057,
            // not "0.57" which would be a half-second stall per correction
            val pauseSec = (mDelay.coerceIn(35L, 119L)) / 1000.0
            shell.execAsync("sleep %.3f".format(pauseSec))
            shell.execAsync("$IN swipe ${msx.i()} ${msy.i()} ${mex.i()} ${mey.i()} $mDur")
        }
        lastOk = true
    }

    /** Plain tap — used for the fire button. */
    fun tap(x: Float, y: Float) {
        if (!shell.isReady) return
        shell.execAsync("$IN tap ${x.i()} ${y.i()}")
    }

    /**
     * Absolute camera-relative correction fallback: when the detected head
     * is closer than a swipe would resolve, nudge with a short drag whose
     * length is the remaining pixel delta. Kept for small corrections.
     */
    fun microDrag(dx: Float, dy: Float, durMs: Long) {
        if (!shell.isReady) return
        val sx = SCREEN_W * 0.62f
        val sy = SCREEN_H * 0.55f
        shell.execAsync(
            "$IN swipe ${sx.i()} ${sy.i()} ${(sx + dx).i()} ${(sy + dy).i()} ${durMs.coerceIn(33L, 260L)}"
        )
    }

    private fun Float.i(): Int = (this + 0.5f).toInt().coerceIn(0, 4096)

    companion object {
        // absolute path: the Shizuku-spawned shell may carry a minimal PATH
        // where bare "input" resolves to nothing and every command dies silent
        const val IN = "/system/bin/input"

        // set by CaptureService from the real display metrics
        @Volatile var SCREEN_W = 1080
        @Volatile var SCREEN_H = 2340
    }
}
