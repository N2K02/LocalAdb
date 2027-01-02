package dev.n2k02.localadb

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Numeric ranking kernel for the existing offline command assistant. It only
 * sees precomputed term masks, weights, preference bonuses and catalog indices.
 * Kotlin still owns input parsing, the approved catalog, package matching and
 * suggestion construction. Neither path executes any command.
 */
internal object NativeCommandRank {
    data class Term(val weight: Double, val title: Long, val command: Long, val description: Long)

    private const val MAX_CANDIDATES = 64
    private const val MAX_TERMS = 80
    private const val MAX_RESULTS = 7
    private const val HEADER = 40
    private const val MAX_BYTES = HEADER + MAX_TERMS * 32 + MAX_CANDIDATES * 8
    private val scratch = object : ThreadLocal<ByteBuffer>() {
        override fun initialValue(): ByteBuffer = ByteBuffer.allocateDirect(MAX_BYTES).order(ByteOrder.LITTLE_ENDIAN)
    }
    @Volatile private var enabled = try {
        // Shares the existing pinned LocalADB native package, not the
        // shell-side supervisor, for zero additional library loading cost.
        System.loadLibrary("localadb_shizuku_lifecycle")
        true
    } catch (_: LinkageError) {
        false
    } catch (_: SecurityException) {
        false
    }

    private val used = AtomicBoolean(false)
    private val diagnostic = AtomicBoolean(false)
    private val typoUsed = AtomicBoolean(false)
    internal val typoUsedForTesting: Boolean get() = enabled && typoUsed.get()
    val available: Boolean get() = enabled
    internal val nativeUsedForTesting: Boolean get() = enabled && used.get()

    @JvmStatic private external fun nativeRank(buffer: ByteBuffer, length: Int): Long

    /** Null means use the original Kotlin fallback. Empty is a valid result. */
    fun rank(
        count: Int,
        terms: List<Term>,
        needed: Double,
        target: Boolean,
        appMask: Long,
        bonuses: DoubleArray,
        limit: Int,
    ): List<Int>? {
        if (!enabled || count !in 1..MAX_CANDIDATES || terms.size !in 1..MAX_TERMS ||
            limit !in 1..MAX_RESULTS || bonuses.size != count ||
            !needed.isFinite() || needed <= 0.0 || bonuses.any { !it.isFinite() }) return null
        val buffer = scratch.get() ?: return null
        buffer.clear()
        buffer.putInt(1).putInt(count).putInt(terms.size).putInt(limit)
            .putDouble(needed).putLong(appMask).putInt(if (target) 1 else 0).putInt(0)
        terms.forEach { t ->
            buffer.putDouble(t.weight).putLong(t.title).putLong(t.command).putLong(t.description)
        }
        bonuses.forEach { buffer.putDouble(it) }

        val packed = try {
            nativeRank(buffer, buffer.position())
        } catch (_: LinkageError) {
            enabled = false
            return null
        } catch (_: SecurityException) {
            enabled = false
            return null
        }
        if (packed < 0) return null
        // Defend against malformed output: in-bounds and unique indices,
        // only target-compatible rows, no nonzero entries after padding.
        var seen = 0L
        var padding = false
        val result = ArrayList<Int>(limit)
        for (i in 0..7) {
            val oneBased = (packed ushr (8 * i) and 255L).toInt()
            if (oneBased == 0) {
                padding = true
                continue
            }
            if (padding || i >= limit || oneBased !in 1..count) return null
            val index = oneBased - 1
            val bit = 1L shl index
            if (seen and bit != 0L || target && appMask and bit == 0L) return null
            seen = seen or bit
            result += index
        }
        if (result.isNotEmpty()) used.set(true)
        return result
    }

    /** One batched advisory kernel; null means managed fallback, zero means
     * no unique hint. Never pass a full command, output, or arguments. */
    fun closest(word: String, names: List<String>): Int? {
        fun valid(s: String) = s.length in 1..64 &&
            s.all { it in 'a'..'z' || it in '0'..'9' || it in "_.-" }
        if (!enabled || word.length < 2 || !valid(word) || names.size !in 1..64 ||
            names.any { !valid(it) }) return null
        val bytes = HEADER + word.length + names.sumOf { 4 + it.length }
        if (bytes > MAX_BYTES) return null
        val buffer = scratch.get() ?: return null
        buffer.clear()
        buffer.putInt(2).putInt(names.size).putInt(word.length)
        repeat(7) { buffer.putInt(0) }
        word.forEach { buffer.put(it.code.toByte()) }
        names.forEach { name ->
            buffer.putInt(name.length)
            name.forEach { buffer.put(it.code.toByte()) }
        }
        val index = try {
            nativeRank(buffer, buffer.position())
        } catch (_: LinkageError) {
            enabled = false
            return null
        } catch (_: SecurityException) {
            enabled = false
            return null
        }
        if (index !in 0L..names.size.toLong()) return null
        typoUsed.set(true)
        return index.toInt()
    }

    /** A privacy-safe, once-per-process marker only from the actual UI path. */
    fun consumeUiDiagnostic(): Boolean = enabled && used.get() && diagnostic.compareAndSet(false, true)
}
