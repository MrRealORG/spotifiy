package com.spotifiy.music

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.util.DisplayMetrics
import android.view.WindowManager

/**
 * Foreground service holding the capture pipeline:
 *
 *   ImageReader -> Bitmap -> Detector -> AimEngine -> TouchDriver
 *
 * The loop self-throttles: it only starts a new inference when the previous
 * one finished, so a slow device degrades into a slower aimbot instead of a
 * queue of stale frames aiming at where a target used to be.
 */
class CaptureService : Service() {

    private var projection: MediaProjection? = null
    private var vDisplay: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var thread: HandlerThread? = null
    private var handler: Handler? = null

    private var detector: Detector? = null
    private var shell: ShizukuShell? = null
    private var engine: AimEngine? = null
    private var touch: TouchDriver? = null

    @Volatile private var running = false

    // frame pacing
    @Volatile private var lastInferAt = 0L
    @Volatile private var fps = 0
    @Volatile private var lastShellRetry = 0L
    @Volatile private var lastMetricsAt = 0L
    @Volatile private var pendingRebuild = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        Prefs.init(this)
        startAsForeground()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> { stopAll(); return START_NOT_STICKY }
            ACTION_START -> startPipeline(intent)
        }
        return START_NOT_STICKY
    }

    private fun startPipeline(intent: Intent) {
        if (running) return
        lastErr = null

        val resultCode = intent.getIntExtra("code", -1)
        val data: Intent? = intent.getParcelableExtra("data")
        if (resultCode == -1 || data == null) { lastErr = "no projection result"; return }

        // --- display metrics drive every coordinate we emit ---
        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val dm = DisplayMetrics()
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getRealMetrics(dm)
        TouchDriver.SCREEN_W = dm.widthPixels
        TouchDriver.SCREEN_H = dm.heightPixels

        // --- elevated shell ---
        // non-fatal: even without Shizuku the loop runs, so the panel shows
        // live targets while the shell is being sorted out. TouchDriver
        // no-ops on every call until the shell is actually ready.
        val sh = ShizukuShell()
        val mode = sh.connect()
        shell = sh
        if (mode == ShizukuShell.Mode.NONE) {
            lastErr = "shell: " + (sh.lastError ?: "unknown failure")
            Stats.shellMode = "failed"
        } else {
            Stats.shellMode = when (mode) {
                ShizukuShell.Mode.ROOT -> "root"
                else -> "shizuku"
            }
            if (sh.lastError != null) lastErr = sh.lastError   // e.g. input binary note
        }
        touch = TouchDriver(sh)
        engine = AimEngine(touch!!)

        // --- detector ---
        val det = Detector(this)
        if (!det.ready) {
            val m = "model: ${det.lastError}"
            lastErr = if (lastErr == null) m else "$lastErr | $m"
            Stats.modelStatus = "err: ${det.lastError}"
            return
        }
        detector = det
        Stats.modelStatus = "ok ${det.inputW}x${det.inputH}"

        // --- projection ---
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val mp = mpm.getMediaProjection(resultCode, data)
        projection = mp
        mp.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() { stopAll() }
        }, Handler(Looper.getMainLooper()))

        // capture at half resolution: inference quality barely drops, cost halves
        val capW = (dm.widthPixels / 2).coerceAtMost(1080)
        val capH = (dm.heightPixels * capW / dm.widthPixels)

        val r = ImageReader.newInstance(capW, capH, PixelFormat.RGBA_8888, 2)
        reader = r

        thread = HandlerThread("cap").also { it.start() }
        handler = Handler(thread!!.looper)

        vDisplay = mp.createVirtualDisplay(
            "spot", capW, capH, dm.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            r.surface, null, null
        )

        running = true
        r.setOnImageAvailableListener({ onFrame() }, handler)
        Stats.start(this)
    }

    /** Runs on the capture thread. */
    private fun onFrame() {
        if (!running) return
        val rd = reader ?: return
        val det = detector ?: return
        val eng = engine ?: return

        val img = try { rd.acquireLatestImage() } catch (_: Throwable) { null } ?: return
        val now = System.currentTimeMillis()

        // Shizuku may come up after Start was pressed — reconnect quietly
        if (shell?.isReady != true && now - lastShellRetry > 3000) {
            lastShellRetry = now
            val m = shell?.connect() ?: ShizukuShell().also { shell = it }.connect()
            if (m != ShizukuShell.Mode.NONE) {
                Stats.shellMode = if (m == ShizukuShell.Mode.ROOT) "root" else "shizuku"
                if (lastErr?.startsWith("shell:") == true) lastErr = null
            } else {
                Stats.shellMode = "failed"
                lastErr = "shell: " + (shell?.lastError ?: "unknown failure")
            }
        }

        // keep screen metrics fresh — rotation invalidates them
        if (now - lastMetricsAt > 2000) {
            lastMetricsAt = now
            try {
                val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
                val dm2 = DisplayMetrics()
                @Suppress("DEPRECATION")
                wm.defaultDisplay.getRealMetrics(dm2)
                if (dm2.widthPixels != TouchDriver.SCREEN_W || dm2.heightPixels != TouchDriver.SCREEN_H) {
                    TouchDriver.SCREEN_W = dm2.widthPixels
                    TouchDriver.SCREEN_H = dm2.heightPixels
                    // reader was built for the old orientation -> frames stretch
                    val fa = rd.width.toFloat() / rd.height
                    val sa = dm2.widthPixels.toFloat() / dm2.heightPixels
                    if (Math.abs(fa - sa) / sa > 0.06f) pendingRebuild = true
                }
            } catch (_: Throwable) {}
        }

        try {
            // pace inference — ~12-15 fps is plenty for aim correction
            if (now - lastInferAt >= 66) {
                lastInferAt = now
                val frame = imageToBitmap(img) ?: return
                val dets = det.detect(frame, TouchDriver.SCREEN_W, TouchDriver.SCREEN_H)
                frame.recycle()
                fps = fps * 3 / 4 + if (dets.isNotEmpty()) 1 else 0
                eng.onFrame(dets, TouchDriver.SCREEN_W, TouchDriver.SCREEN_H, now)
            }
        } catch (t: Throwable) {
            lastErr = t.message ?: "frame error"
        } finally {
            try { img.close() } catch (_: Throwable) {}
        }

        // rotation: rebuild reader + virtual display for the new orientation
        if (pendingRebuild) {
            pendingRebuild = false
            rebuildCapture()
        }
    }

    /** Rebuild reader + virtual display after a rotation. */
    private fun rebuildCapture() {
        val mp = projection ?: return
        val h = handler ?: return
        try {
            val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
            val dm = DisplayMetrics()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(dm)
            TouchDriver.SCREEN_W = dm.widthPixels
            TouchDriver.SCREEN_H = dm.heightPixels
            val capW = (dm.widthPixels / 2).coerceAtMost(1080)
            val capH = dm.heightPixels * capW / dm.widthPixels
            try { vDisplay?.release() } catch (_: Throwable) {}
            try { reader?.close() } catch (_: Throwable) {}
            val r = ImageReader.newInstance(capW, capH, PixelFormat.RGBA_8888, 2)
            reader = r
            vDisplay = mp.createVirtualDisplay(
                "spot", capW, capH, dm.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                r.surface, null, null
            )
            r.setOnImageAvailableListener({ onFrame() }, h)
        } catch (t: Throwable) {
            lastErr = "rotate: " + (t.message ?: "capture rebuild failed")
        }
    }

    /** RGBA_8888 image -> bitmap, tolerating row/pixel stride padding. */
    private fun imageToBitmap(img: Image): Bitmap? {
        val plane = img.planes[0]
        val buf = plane.buffer
        val w = img.width
        val h = img.height
        val rowStride = plane.rowStride
        val pixStride = plane.pixelStride

        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        if (pixStride == 4 && rowStride == w * 4) {
            buf.rewind()
            out.copyPixelsFromBuffer(buf)
            return out
        }

        // padded / packed-stride rows: copy row by row into ARGB ints
        val row = ByteArray(if (pixStride == 4) w * 4 else rowStride)
        val line = IntArray(w)
        for (y in 0 until h) {
            buf.position(y * rowStride)
            val want = if (pixStride == 4) w * 4 else minOf(rowStride, buf.remaining())
            buf.get(row, 0, want)
            if (pixStride == 4) {
                for (x in 0 until w) {
                    val d = x * 4
                    // little-endian RGBA bytes -> ARGB int
                    line[x] = ((row[d + 3].toInt() and 0xFF) shl 24) or
                            ((row[d].toInt() and 0xFF) shl 16) or
                            ((row[d + 1].toInt() and 0xFF) shl 8) or
                            (row[d + 2].toInt() and 0xFF)
                }
            } else {
                for (x in 0 until w) {
                    val s = x * pixStride
                    line[x] = ((row[s + 3].toInt() and 0xFF) shl 24) or
                            ((row[s].toInt() and 0xFF) shl 16) or
                            ((row[s + 1].toInt() and 0xFF) shl 8) or
                            (row[s + 2].toInt() and 0xFF)
                }
            }
            out.setPixels(line, 0, w, 0, y, w, 1)
        }
        return out
    }

    private fun startAsForeground() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(
                NotificationChannel("p", getString(R.string.notif_channel),
                    NotificationManager.IMPORTANCE_MIN)
            )
        }
        val n: Notification = if (Build.VERSION.SDK_INT >= 29) {
            Notification.Builder(this, "p")
                .setSmallIcon(android.R.drawable.ic_media_play)
                .setContentTitle(getString(R.string.notif_title))
                .setContentText(getString(R.string.notif_text))
                .build()
        } else {
            Notification.Builder(this)
                .setSmallIcon(android.R.drawable.ic_media_play)
                .setContentTitle(getString(R.string.notif_title))
                .build()
        }
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(7, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(7, n)
        }
    }

    private fun stopAll() {
        running = false
        try { vDisplay?.release() } catch (_: Throwable) {}
        try { reader?.setOnImageAvailableListener(null, null) } catch (_: Throwable) {}
        try { reader?.close() } catch (_: Throwable) {}
        try { projection?.stop() } catch (_: Throwable) {}
        try { shell?.close() } catch (_: Throwable) {}
        try { detector?.close() } catch (_: Throwable) {}
        thread?.quitSafely()
        vDisplay = null; reader = null; projection = null
        shell = null; detector = null; engine = null; touch = null
        running = false
        Stats.stop()
        stopSelf()
    }

    override fun onDestroy() { stopAll(); super.onDestroy() }

    companion object {
        const val ACTION_START = "com.spotifiy.music.START"
        const val ACTION_STOP = "com.spotifiy.music.STOP"

        @Volatile var lastErr: String? = null
        @Volatile var live: Boolean = false

        fun start(ctx: Context, resultCode: Int, data: Intent) {
            val i = Intent(ctx, CaptureService::class.java)
                .setAction(ACTION_START)
                .putExtra("code", resultCode)
                .putExtra("data", data)
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i)
            live = true
        }

        fun stop(ctx: Context) {
            val i = Intent(ctx, CaptureService::class.java).setAction(ACTION_STOP)
            ctx.startService(i)
            live = false
        }
    }
}
