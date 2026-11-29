package com.spotifiy.music

import android.content.pm.PackageManager
import rikka.shizuku.Shizuku

/**
 * Persistent elevated shell.
 *
 * Prefers Shizuku (ADB-privilege shell, UID 2000) — works on an unrooted
 * device via wireless debugging. Falls back to `su` when root exists.
 *
 * The shell is opened ONCE and kept alive; we write commands to its stdin.
 * Spawning a process per input event costs ~60-100ms, which would blow the
 * reaction budget entirely.
 *
 * Shizuku note: Shizuku.newProcess(String[], String[], String) is private
 * in the 13.x API (removed in 14). We hold it by reflection — the method
 * returns ShizukuRemoteProcess, which extends java.lang.Process, so the
 * returned handle behaves like any normal process. Proguard keeps
 * rikka.shizuku.** so the name survives minification.
 */
class ShizukuShell {

    private var process: Process? = null
    private var out: java.io.OutputStream? = null

    @Volatile var mode: Mode = Mode.NONE
        private set

    /** last connection failure, shown on the panel */
    @Volatile var lastError: String? = null
        private set

    enum class Mode { NONE, SHIZUKU, ROOT }

    /** true when a live shell is attached and commands will be accepted */
    val isReady: Boolean
        get() = mode != Mode.NONE && process != null && out != null

    fun connect(): Mode {
        close()
        lastError = null

        // --- Shizuku path ---
        shizukuProcess()?.let { p ->
            process = p
            out = p.outputStream.buffered()
            mode = Mode.SHIZUKU
            val probe = exec("echo shizuku_ok; ls /system/bin/input 2>/dev/null")
            if (probe != null && probe.contains("shizuku_ok")) {
                if (!probe.contains("/system/bin/input"))
                    lastError = "shell ok but /system/bin/input missing"
                return mode
            }
            lastError = "shizuku shell started but silent (probe failed)"
            close()
        }
        if (lastError == null) {
            lastError = when {
                !Shizuku.pingBinder() -> "binder not received - Shizuku app not running"
                Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED ->
                    "permission denied - open Shizuku and allow Spotifiy"
                else -> "newProcess reflection failed - Shizuku API mismatch"
            }
        }

        // --- root path ---
        try {
            val p = ProcessBuilder("su").redirectErrorStream(true).start()
            process = p
            out = p.outputStream.buffered()
            mode = Mode.ROOT
            val probe = exec("echo su_ok; ls /system/bin/input 2>/dev/null")
            if (probe != null && probe.contains("su_ok")) {
                if (!probe.contains("/system/bin/input"))
                    lastError = "root ok but /system/bin/input missing"
                return mode
            }
            close()
            lastError = (lastError ?: "") + " | su: no root shell"
        } catch (_: Throwable) {
            close()
            lastError = (lastError ?: "") + " | su: unavailable"
        }

        mode = Mode.NONE
        return mode
    }

    /**
     * Reflective handle on Shizuku's private newProcess().
     * Returns null when Shizuku isn't running, permission is denied,
     * or the API shape changed (Shizuku 14 removes it).
     */
    private fun shizukuProcess(): Process? = try {
        if (!Shizuku.pingBinder()) null
        else if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) null
        else {
            val m = Shizuku::class.java.getDeclaredMethod(
                "newProcess",
                Array<String>::class.java,
                Array<String>::class.java,
                String::class.java
            )
            m.isAccessible = true
            // runs "sh" with no env, cwd = null (server default)
            m.invoke(null, arrayOf("sh"), null, null) as? Process
        }
    } catch (_: Throwable) {
        null
    }

    /**
     * Fire-and-forget command. Used for input injection where we do not
     * need the result and cannot afford to block the aim loop.
     */
    fun execAsync(cmd: String) {
        val o = out ?: return
        try {
            o.write((cmd + "\n").toByteArray())
            o.flush()
            if (cmd.startsWith("/system/bin/input")) Stats.injSent++
        } catch (_: Throwable) {
            mode = Mode.NONE
        }
    }

    /**
     * Synchronous command with output — for setup/probing only.
     * Hard 1.5s deadline: a wedged shell must never block a thread forever.
     */
    fun exec(cmd: String): String? {
        val p = process ?: return null
        return try {
            execAsync(cmd)
            // write a sentinel so we know when the command finished
            val marker = "__end_${System.nanoTime()}__"
            execAsync("echo $marker")
            val r = p.inputStream
            val sb = StringBuilder()
            var acc = StringBuilder()
            val deadline = System.currentTimeMillis() + 1500
            while (System.currentTimeMillis() < deadline) {
                while (r.available() > 0) {
                    val b = r.read()
                    if (b < 0) return null
                    val c = b.toChar()
                    acc.append(c)
                    if (acc.indexOf(marker) >= 0) return sb.toString()
                    if (c == '\n') { sb.append(acc); acc = StringBuilder() }
                }
                try { Thread.sleep(15) } catch (_: InterruptedException) { break }
            }
            null   // timed out — shell is wedged or produced nothing
        } catch (_: Throwable) {
            null
        }
    }

    fun close() {
        try { out?.close() } catch (_: Throwable) {}
        try { process?.destroy() } catch (_: Throwable) {}
        out = null
        process = null
        mode = Mode.NONE
    }
}
