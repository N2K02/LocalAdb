package dev.n2k02.localadb

import java.util.concurrent.atomic.AtomicBoolean

/** In-memory confirmation freshness and one-shot state only. No permission
 * authority, persistent grant, Android object or command crosses the Rust ABI.
 * The original protected server pending request still decides actual validity. */
internal class ShizukuConsentTicket private constructor(
    private val createdMs: Long,
    private val binding: Binding,
) {
    internal data class Binding(val uid: Int, val pid: Int, val code: Int, val epoch: Long)
    internal enum class Claim { FRESH, STALE, DIFFERENT, REPLAY }
    private val consumed = AtomicBoolean(false)

    /** Invalid/different events can neither consume nor authorize another ticket. */
    fun claim(nowMs: Long, original: Binding): Claim {
        if (binding != original) return Claim.DIFFERENT
        if (!consumed.compareAndSet(false, true)) return Claim.REPLAY
        return if (stillFresh(nowMs)) Claim.FRESH else Claim.STALE
    }
    fun stillFresh(nowMs: Long): Boolean = NativeShizukuLifecycle.consentFresh(createdMs, nowMs)

    companion object {
        fun manual(createdMs: Long, uid: Int, epoch: Long): ShizukuConsentTicket {
            require(createdMs >= 0 && uid >= 0 && epoch >= 0)
            return ShizukuConsentTicket(createdMs, Binding(uid, 0, 0, epoch))
        }
        fun protectedPrompt(createdMs: Long, uid: Int, pid: Int, code: Int, epoch: Long): ShizukuConsentTicket {
            require(createdMs >= 0 && uid >= 0 && pid > 0 && code >= 0 && epoch >= 0)
            return ShizukuConsentTicket(createdMs, Binding(uid, pid, code, epoch))
        }
    }
}
