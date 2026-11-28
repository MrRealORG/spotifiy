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

    private var startedAt = 0L

    fun start(ctx: android.content.Context) {
        running = true
        startedAt = System.currentTimeMillis()
    }

    fun stop() {
        running = false
        targetCount = 0
    }

    val uptimeSec: Long
        get() = if (running) (System.currentTimeMillis() - startedAt) / 1000 else 0
}
