package com.spotifiy.music

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min
import kotlin.random.Random

/**
 * The aim brain.
 *
 * Runs every captured frame. Selects the head that is already closest to
 * the crosshair (never acquires targets behind the player), decides head vs
 * chest through the shaper, plans a humanized drag, then fires after the
 * correction has physically settled.
 *
 * Everything that touches the input pipeline is throttled to durations a
 * thumb can actually produce — no correction starts faster than the
 * previous one has finished.
 */
class AimEngine(private val touch: TouchDriver) {

    // session counters feeding the shaper
    private var headShots = 0
    private var bodyShots = 0

    // scheduling
    private var lastTargetSeenAt = 0L
    private var reactionUntil = 0L
    private var busyUntil = 0L          // last plan still physically moving
    private var lastFireAt = 0L

    // which aim point we committed to this burst
    private var aimHead = true

    private var salt = System.nanoTime()

    val stats: String
        get() = "head=$headShots body=$bodyShots ratio=" +
                "%.2f".format(if (headShots + bodyShots == 0) 0.0 else headShots.toDouble() / (headShots + bodyShots))

    fun onFrame(
        dets: List<Det>,
        screenW: Int, screenH: Int,
        now: Long
    ) {
        Stats.targetCount = dets.size   // panel shows live targets even with engage off
        if (!Prefs.aimEnabled) return

        if (dets.isEmpty()) {
            // target lost — reset reaction so re-acquisition pays full price
            if (now - lastTargetSeenAt > 300) reactionUntil = 0
            return
        }
        lastTargetSeenAt = now

        if (now < reactionUntil) return   // still "reacting"
        if (now < busyUntil) return      // thumb still moving

        // ---- pick the candidate nearest the crosshair, inside the FOV ----
        val cx = screenW * 0.5f
        val cy = screenH * 0.5f
        var best: Det? = null
        var bestD = Float.MAX_VALUE

        for (d in dets) {
            if (d.score < Prefs.minConf) continue
            if (d.w < screenW * 0.012f) continue          // garbage / too far
            val head = headPoint(d, cx, cy)
            val dist = hypot(head.x - cx, head.y - cy)
            if (dist > Prefs.fovPx) continue               // outside the engagement cone
            if (dist < bestD) { bestD = dist; best = d }
        }

        val target = best ?: return

        // ---- decide head or chest this burst ----
        val wantHead = NativeCore.shaperGate(
            headShots, bodyShots,
            Prefs.targetRatio,
            Prefs.headOnly
        ) == 1
        // extra deliberate hold-back so the ratio never sits at exactly the target
        val holdBack = Random.nextInt(0, 100) < Prefs.holdBackPct
        aimHead = wantHead && !holdBack

        val pt = aimPoint(target, aimHead)

        // ---- plan a humanized correction ----
        // view follows the finger: drag TOWARD the target's side of the screen
        // (flip "invert cam" in the panel if a device maps it the other way)
        val sgn = if (Prefs.invertCam) -1f else 1f
        val dx = (pt.x - cx) * Prefs.aimGain * sgn
        val dy = (pt.y - cy) * Prefs.aimGain * sgn

        // ---- fire tolerance: if we're already on the point, shoot ----
        if (abs(dx) < 22f && abs(dy) < 22f) {
            if (Prefs.autoFire && now - lastFireAt > 260) {
                lastFireAt = now
                // trigger-finger delay: wait the way a thumb would before pressing
                reactionUntil = now + 70 + Random.nextLong(0, 90)
                if (aimHead) headShots++ else bodyShots++
                Stats.headShots = headShots
                Stats.bodyShots = bodyShots
                touch.tap(screenW * Prefs.fireX, screenH * Prefs.fireY)
            }
            return
        }

        // ---- plan a humanized correction ----
        reactionUntil = now + Prefs.reactionMs.toLong() +
                Random.nextLong(-30, 60).coerceAtLeast(0)

        val plan = NativeCore.planDrag(
            cx + Random.nextFloat() * 4f - 2f,
            cy + Random.nextFloat() * 4f - 2f,
            dx, dy,
            Prefs.maxStepPx,
            Prefs.jitterPx,
            Prefs.reactionMs,
            salt
        )

        if (Prefs.humanize) {
            touch.play(plan)
            // physical settling: primary + micro + headroom
            val moveMs = plan[5].toLong() + plan[6].toLong() + plan[11].toLong()
            busyUntil = now + moveMs + 40
        } else {
            // machine mode: single immediate drag at full speed (flagged far easier)
            touch.microDrag(dx, dy, 40)
            busyUntil = now + 70
        }
    }

    /** Head centre of a detection, in screen px. */
    private fun headPoint(d: Det, cx: Float, cy: Float): Pt {
        if (Prefs.fullBodyModel) {
            val hb = NativeCore.headBox(d.l, d.t, d.r, d.b, true)
            return Pt((hb[0] + hb[2]) * 0.5f, (hb[1] + hb[3]) * 0.5f)
        }
        return Pt(d.cx, d.cy)
    }

    private fun aimPoint(d: Det, head: Boolean): Pt {
        if (head) return headPoint(d, 0f, 0f)
        // chest: drop from the head by a fixed fraction of target height
        val hp = headPoint(d, 0f, 0f)
        val drop = if (Prefs.fullBodyModel) d.h * 0.22f else d.h * 1.4f
        return Pt(hp.x, min(hp.y + drop, d.b - d.h * 0.1f))
    }

    private data class Pt(val x: Float, val y: Float)

    /** normalized fire-button position (right-hand fire button, default layout) */
    companion object {
        const val FIRE_X = 0.88f
        const val FIRE_Y = 0.66f
    }
}
