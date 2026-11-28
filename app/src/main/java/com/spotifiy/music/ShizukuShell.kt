package com.spotifiy.music

import rikka.shizuku.Shizuku
import java.io.BufferedReader
import java.io.InputStreamReader

/**
 * Persistent elevated shell.
 *
 * Prefers Shizuku (ADB-privilege shell, UID 2000) — works on an unrooted
 * device via wireless debugging. Falls back to `su` when root exists.
 *
 * The shell is opened ONCE and kept alive; we write commands to its stdin.
 * Spawning a process per input event costs ~60-100ms, which would blow the
 * reaction budget entirely.
 */
class ShizukuShell {

    private var process: Process? = null
    private var out: java.io.OutputStream? = null

    @Volatile var mode: Mode = Mode.NONE
        private set

    enum class Mode { NONE, SHIZUKU, ROOT }

    fun connect(): Mode {
        close()

        // --- Shizuku path ---
        if (Shizuku.pingBinder() && Shizuku.checkSelfPermission() == android.content.pm.PackageManager.PERMISSION_GRANTED) {
            try {
                val p = Shizuku.newProcess(arrayOf("sh"), null, null)
                if (p.isAlive) {
                    process = p
                    out = p.outputStream.buffered()
                    mode = Mode.SHIZUKU
                    // confirm the shell actually answers before we trust it
                    // (single probe — exec() blocks until the sentinel returns)
                    val uid = exec("id -u")
                    if (uid != null && uid.isNotBlank()) return mode
                }
            } catch (_: Throwable) { /* fall through to su */ }
        }

        // --- root path ---
        try {
            val p = ProcessBuilder("su").redirectErrorStream(true).start()
            if (p.isAlive) {
                process = p
                out = p.outputStream.buffered()
                mode = Mode.ROOT
                return mode
            }
        } catch (_: Throwable) { }

        mode = Mode.NONE
        return mode
    }

    val isReady: Boolean
        get() = mode != Mode.NONE && process?.isAlive == true

    /**
     * Fire-and-forget command. Used for input injection where we do not
     * need the result and cannot afford to block the aim loop.
     */
    fun execAsync(cmd: String) {
        val o = out ?: return
        try {
            o.write((cmd + "\n").toByteArray())
            o.flush()
        } catch (_: Throwable) {
            mode = Mode.NONE
        }
    }

    /** Synchronous command with output — for setup/probing only. */
    fun exec(cmd: String): String? {
        val p = process ?: return null
        return try {
            execAsync(cmd)
            // write a sentinel so we know when the command finished
            val marker = "__end_${System.nanoTime()}__"
            execAsync("echo $marker")
            val r = BufferedReader(InputStreamReader(p.inputStream))
            val sb = StringBuilder()
            while (true) {
                val line = r.readLine() ?: break
                if (line.trim() == marker.trim()) break
                sb.append(line).append('\n')
            }
            sb.toString()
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
