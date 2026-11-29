package com.spotifiy.music

import android.annotation.SuppressLint
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.os.IBinder
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView

/**
 * Floating control surface.
 *
 * Small pill button on the edge of the screen; tapping it expands the panel.
 * Everything writes straight into Prefs, which the capture loop reads live —
 * no restart, no IPC.
 */
class OverlayService : Service() {

    private lateinit var wm: WindowManager
    private var ball: View? = null
    private var panel: View? = null
    private lateinit var ctx: Context

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ctx = this
        wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        Prefs.init(this)
        addBall()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_HIDE -> hidePanel()
        }
        return START_NOT_STICKY
    }

    // ---------- floating ball ----------

    @SuppressLint("ClickableViewAccessibility", "SetTextI18n")
    private fun addBall() {
        val v = TextView(this).apply {
            text = "▶"
            textSize = 20f
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.argb(210, 26, 26, 26))
            setPadding(22, 14, 22, 14)
            typeface = Typeface.DEFAULT_BOLD
        }
        val lp = WindowManager.LayoutParams(
            120, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0; y = 900
        }

        var downX = 0f; var downY = 0f
        var startX = 0; var startY = 0
        var moved = false

        v.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY
                    startX = lp.x; startY = lp.y
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (e.rawX - downX).toInt()
                    val dy = (e.rawY - downY).toInt()
                    if (Math.abs(dx) > 8 || Math.abs(dy) > 8) moved = true
                    lp.x = startX + dx
                    lp.y = startY + dy
                    wm.updateViewLayout(v, lp)
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) togglePanel()
                    true
                }
                else -> false
            }
        }

        wm.addView(v, lp)
        ball = v
    }

    // ---------- panel ----------

    @SuppressLint("SetTextI18n")
    private fun togglePanel() {
        if (panel != null) { hidePanel(); return }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.argb(235, 14, 14, 14))
            setPadding(28, 24, 28, 24)
        }

        root.addView(label("SPOTIFIY  ·  assist", 18f, true))

        // toggles
        root.addView(switchRow("head only", Prefs.headOnly) { Prefs.headOnly = it; Prefs.save() })
        root.addView(switchRow("auto fire", Prefs.autoFire) { Prefs.autoFire = it; Prefs.save() })
        root.addView(switchRow("humanized aim", Prefs.humanize) { Prefs.humanize = it; Prefs.save() })
        root.addView(switchRow("engage", Prefs.aimEnabled) { Prefs.aimEnabled = it; Prefs.save() })
        root.addView(switchRow("invert cam", Prefs.invertCam) { Prefs.invertCam = it; Prefs.save() })

        // sliders
        root.addView(sliderRow("fov", 60f, 420f, Prefs.fovPx) { Prefs.fovPx = it; Prefs.save() })
        root.addView(sliderRow("smooth", 1f, 8f, Prefs.smooth) { Prefs.smooth = it; Prefs.save() })
        root.addView(sliderRow("reaction ms", 40f, 400f, Prefs.reactionMs) { Prefs.reactionMs = it; Prefs.save() })
        root.addView(sliderRow("snap ceiling", 60f, 400f, Prefs.maxStepPx) { Prefs.maxStepPx = it; Prefs.save() })
        root.addView(sliderRow("hold-back %", 0f, 60f, Prefs.holdBackPct.toFloat()) { Prefs.holdBackPct = it.toInt(); Prefs.save() })
        root.addView(sliderRow("head ratio", 10f, 70f, Prefs.targetRatio * 100) { Prefs.targetRatio = it / 100f; Prefs.save() })
        // ceiling 0.60 — higher starves this quantized model on game art
        root.addView(sliderRow("min conf", 30f, 60f, Prefs.minConf * 100) { Prefs.minConf = (it / 100f).coerceIn(0.30f, 0.60f); Prefs.save() })
        root.addView(sliderRow("fire x", 50f, 100f, Prefs.fireX * 100) { Prefs.fireX = it / 100f; Prefs.save() })
        root.addView(sliderRow("fire y", 30f, 90f, Prefs.fireY * 100) { Prefs.fireY = it / 100f; Prefs.save() })

        // status
        val status = TextView(this).apply {
            textSize = 12f
            setTextColor(Color.argb(160, 180, 180, 180))
            text = buildStatus()
            gravity = Gravity.CENTER
            setPadding(0, 18, 0, 0)
            tag = "status"
        }
        root.addView(status)

        val close = Button(this).apply {
            text = "close"
            setOnClickListener { hidePanel() }
        }
        root.addView(close)

        val scroll = ScrollView(this).apply {
            isFillViewport = true
            addView(root)
        }

        val lp = WindowManager.LayoutParams(
            720, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.CENTER
        }

        try { wm.addView(scroll, lp) } catch (_: Throwable) { return }
        panel = scroll

        // live status refresh
        scroll.postDelayed(object : Runnable {
            override fun run() {
                val s = findStatus(scroll) ?: return
                s.text = buildStatus()
                if (panel === scroll) scroll.postDelayed(this, 1000)
            }
        }, 1000)
    }

    private fun findStatus(v: View): TextView? {
        if (v is TextView && v.tag == "status") return v
        if (v is ViewGroup) for (i in 0 until v.childCount) {
            findStatus(v.getChildAt(i))?.let { return it }
        }
        return null
    }

    private fun buildStatus(): String {
        val sh = if (CaptureService.live) "capture on" else "capture off"
        val ratio = if (Stats.headShots + Stats.bodyShots == 0) 0.0
        else Stats.headShots.toDouble() / (Stats.headShots + Stats.bodyShots)
        // every link in the chain visible at a glance:
        // shell = injection path, model = asset loaded, top = best person
        // score seen, inj = commands actually written to the shell
        val base = "shell: ${Stats.shellMode}   model: ${Stats.modelStatus}\n" +
                "top: %.2f  inj: %d".format(Stats.topScore, Stats.injSent) +
                (if (Stats.planBad > 0) "  planBad: ${Stats.planBad}" else "") + "\n" +
                "$sh   targets: ${Stats.targetCount}\n" +
                "session ratio: %.2f (target %.2f)".format(ratio, Prefs.targetRatio)
        val err = CaptureService.lastErr
        return if (err.isNullOrBlank()) base else base + "\n! " + err
    }

    private fun hidePanel() {
        panel?.let { try { wm.removeView(it) } catch (_: Throwable) {} }
        panel = null
    }

    // ---------- widgets ----------

    private fun label(t: String, size: Float, bold: Boolean): TextView =
        TextView(this).apply {
            text = t; textSize = size
            setTextColor(Color.WHITE)
            if (bold) setTypeface(null, Typeface.BOLD)
            setPadding(0, 0, 0, 14)
        }

    private fun switchRow(t: String, init: Boolean, cb: (Boolean) -> Unit): View =
        Switch(this).apply {
            text = t; isChecked = init
            setTextColor(Color.argb(230, 230, 230, 230))
            setPadding(0, 8, 0, 8)
            setOnCheckedChangeListener { _, b -> cb(b) }
        }

    private fun sliderRow(t: String, lo: Float, hi: Float, init: Float, cb: (Float) -> Unit): View {
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 10, 0, 10)
        }
        val head = TextView(this).apply {
            textSize = 13f
            setTextColor(Color.argb(220, 220, 220, 220))
            text = "$t: ${"%.1f".format(init)}"
        }
        val bar = SeekBar(this).apply {
            max = 1000
            progress = (((init - lo) / (hi - lo)) * 1000).toInt().coerceIn(0, 1000)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    val v = lo + (hi - lo) * (p / 1000f)
                    head.text = "$t: ${"%.1f".format(v)}"
                    cb(v)
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        }
        wrap.addView(head)
        wrap.addView(bar)
        return wrap
    }

    override fun onDestroy() {
        hidePanel()
        ball?.let { try { wm.removeView(it) } catch (_: Throwable) {} }
        super.onDestroy()
    }

    companion object {
        const val ACTION_HIDE = "com.spotifiy.music.HIDE"

        @Volatile private var started = false

        fun start(ctx: Context) {
            if (started) return
            started = true
            ctx.startService(Intent(ctx, OverlayService::class.java))
        }

        fun stop(ctx: Context) {
            started = false
            ctx.stopService(Intent(ctx, OverlayService::class.java))
        }
    }
}
