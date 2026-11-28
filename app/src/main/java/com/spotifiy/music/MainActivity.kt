package com.spotifiy.music

import android.app.Activity
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import rikka.shizuku.Shizuku

/**
 * Boot screen: walks the permission chain in the order Android demands it,
 * then fires the projection and the overlay.
 *
 *   shizuku -> overlay draw-over -> notifications -> screen capture
 */
class MainActivity : Activity() {

    private lateinit var status: TextView
    private lateinit var mpm: MediaProjectionManager

    private lateinit var permListener: Shizuku.OnRequestPermissionResultListener
    private val rcShizuku = 41
    private val rcOverlay = 42
    private val rcNotify = 43
    private val rcProj = 44

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Prefs.init(this)
        mpm = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 96, 48, 48)
        }

        root.addView(TextView(this).apply {
            text = "Spotifiy"
            textSize = 34f
            setTextColor(0xFF1DB954.toInt())
        })
        root.addView(TextView(this).apply {
            text = "local playback service"
            textSize = 14f
            setTextColor(0xFF999999.toInt())
        })

        status = TextView(this).apply {
            text = "idle"
            textSize = 15f
            setPadding(0, 40, 0, 40)
            setTextColor(0xFFDDDDDD.toInt())
        }
        root.addView(status)

        root.addView(Button(this).apply {
            text = "start"
            setOnClickListener { begin() }
        })
        root.addView(Button(this).apply {
            text = "stop"
            setOnClickListener { shutdown() }
        })

        setContentView(root)

        permListener = Shizuku.OnRequestPermissionResultListener { code, result ->
            if (code == rcShizuku) {
                setStatus(if (result == 0) "shizuku: granted" else "shizuku: denied")
                if (result == 0) stepOverlay()
            }
        }
        Shizuku.addRequestPermissionResultListener(permListener)
    }

    /** Permission chain — each step kicks the next. */
    private fun begin() {
        if (!Shizuku.pingBinder()) {
            setStatus("shizuku not running.\nstart the Shizuku app first (wireless debugging).")
            return
        }
        if (Shizuku.checkSelfPermission() != 0) {
            setStatus("requesting shizuku…")
            Shizuku.requestPermission(rcShizuku)
            return
        }
        stepOverlay()
    }

    private fun stepOverlay() {
        if (!Settings.canDrawOverlays(this)) {
            setStatus("needs draw-over-apps")
            startActivity(
                Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
            )
            return
        }
        stepNotify()
    }

    private fun stepNotify() {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != 0) {
            setStatus("needs notifications")
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), rcNotify)
            return
        }
        stepProject()
    }

    private fun stepProject() {
        setStatus("requesting capture…")
        startActivityForResult(mpm.createScreenCaptureIntent(), rcProj)
    }

    override fun onResume() {
        super.onResume()
        // coming back from the draw-over-apps screen: nothing to auto-fire,
        // the chain resumes on the next "start" press — predictable, no loops
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == rcProj) {
            if (resultCode == RESULT_OK && data != null) {
                CaptureService.start(this, resultCode, data)
                OverlayService.start(this)
                setStatus("running")
                Toast.makeText(this, "running", Toast.LENGTH_SHORT).show()
            } else {
                setStatus("capture cancelled")
            }
        }
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(code, perms, grantResults)
        if (code == rcNotify) stepProject()
    }

    private fun shutdown() {
        CaptureService.stop(this)
        OverlayService.stop(this)
        setStatus("stopped")
    }

    private fun setStatus(s: String) { status.text = s }

    override fun onDestroy() {
        try { Shizuku.removeRequestPermissionResultListener(permListener) } catch (_: Throwable) {}
        super.onDestroy()
    }
}
