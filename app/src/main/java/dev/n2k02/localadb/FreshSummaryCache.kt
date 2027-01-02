package dev.n2k02.localadb

/** Small advisory dashboard cache only. Never use it for privilege decisions. */
internal class FreshSummaryCache<T : Any>(private val ttlMs: Long) {
    private var revision = 0L
    private var value: T? = null
    private var recordedAt = 0L

    @Synchronized fun generation(): Long = revision

    @Synchronized fun read(nowMs: Long): T? =
        value?.takeIf { nowMs >= recordedAt && nowMs - recordedAt < ttlMs }

    @Synchronized fun publish(generation: Long, nowMs: Long, result: T) {
        if (generation != revision) return
        value = result
        recordedAt = nowMs
    }

    @Synchronized fun invalidate() {
        revision++
        value = null
    }
}
