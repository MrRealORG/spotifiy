package com.spotifiy.music

/**
 * Tiny live-status holder the panel reads. Kept dumb on purpose —
 * nothing here ever leaves the process.
 */
object Stats {

    @Volatile var shellMode: String = "—"
    @Volatile var modelStatus: String = "—"
    @Volatile var targetCount: Int = 0
    @Volatile var headShots: Int = 0
    @Volatile var bodyShots: Int = 0
    @Volatile var running: Boolean = false

    // diagnostics — what the panel shows on its status line
    @Volatile var topScore: Float = 0f        // best person score pre-threshold
    @Volatile var injSent: Long = 0           // input commands written to the shell
    @Volatile var planBad: Int = 0            // native plans rejected (size/layout)

    private var startedAt = 0L

    fun start(ctx: android.content.Context) {
        running = true
        startedAt = System.currentTimeMillis()
    }

    fun stop() {
        running = false
        targetCount = 0
        topScore = 0f
    }

    val uptimeSec: Long
        get() = if (running) (System.currentTimeMillis() - startedAt) / 1000 else 0
}
