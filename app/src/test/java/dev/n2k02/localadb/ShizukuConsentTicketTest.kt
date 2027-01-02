package dev.n2k02.localadb

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class ShizukuConsentTicketTest {
    private val original = ShizukuConsentTicket.Binding(10123, 1234, 3, 4L)
    private fun ticket(start: Long = 10L) = ShizukuConsentTicket.protectedPrompt(start,
        original.uid, original.pid, original.code, original.epoch)

    @Test fun exactIdentityAndEpochOneShot() {
        val t = ticket()
        for (mismatch in listOf(original.copy(uid = 10124), original.copy(pid = 1235),
                original.copy(code = 4), original.copy(epoch = 5L))) {
            assertEquals(ShizukuConsentTicket.Claim.DIFFERENT, t.claim(11, mismatch))
        }
        assertEquals(ShizukuConsentTicket.Claim.FRESH, t.claim(11, original))
        assertEquals(ShizukuConsentTicket.Claim.REPLAY, t.claim(11, original))
        val manual = ShizukuConsentTicket.manual(10, original.uid, original.epoch)
        assertEquals(ShizukuConsentTicket.Claim.DIFFERENT, manual.claim(11, original))
        assertEquals(ShizukuConsentTicket.Claim.FRESH, manual.claim(11, original.copy(pid=0, code=0)))
    }

    @Test fun boundedMonotonicTimeAndExpiryCannotBeReused() {
        assertTrue(ticket().stillFresh(299_999))
        assertTrue(ticket().stillFresh(300_010))
        assertFalse(ticket().stillFresh(300_011))
        assertFalse(ticket().stillFresh(9))
        assertFalse(ticket().stillFresh(-1))
        assertFalse(ticket().stillFresh(Long.MAX_VALUE))
        assertTrue(ticket(Long.MAX_VALUE).stillFresh(Long.MAX_VALUE))
        val expired = ticket()
        assertEquals(ShizukuConsentTicket.Claim.STALE, expired.claim(300_011, original))
        assertEquals(ShizukuConsentTicket.Claim.REPLAY, expired.claim(11, original))
        assertEquals(ShizukuConsentTicket.Claim.STALE, ticket().claim(9, original))
    }

    @Test fun concurrentConfirmationsConsumeAtMostOnce() {
        val t = ticket()
        val count = AtomicInteger()
        val done = CountDownLatch(64)
        val go = CountDownLatch(1)
        val workers = Executors.newFixedThreadPool(8)
        try {
            repeat(64) { workers.submit {
                try {
                    go.await()
                    if (t.claim(11, original) == ShizukuConsentTicket.Claim.FRESH) count.incrementAndGet()
                } finally { done.countDown() }
            } }
            go.countDown()
            assertTrue(done.await(5, TimeUnit.SECONDS))
            assertEquals(1, count.get())
        } finally { workers.shutdownNow() }
    }

    @Test fun realManagerCannotBypassFreshnessOrReuseProtectedTicket() {
        val dir = listOf(File("src/main/java/dev/n2k02/localadb"),
            File("app/src/main/java/dev/n2k02/localadb")).first { it.isDirectory }
        val source = dir.resolve("NativeShizukuManager.kt").readText()
        val manual = source.substringAfter("suspend fun changeGrant(").substringBefore("fun denyUnverifiedPermissionPrompt(")
        assertTrue(manual.indexOf("selection.ticket.claim(") in 0 until manual.indexOf("authority.service.updateFlagsForUid"))
        assertTrue(manual.indexOf("selection.ticket.stillFresh(") in 0 until manual.indexOf("authority.service.updateFlagsForUid"))
        assertTrue(manual.contains("target.stillMatches(context)"))
        val protectedPath = source.substringAfter("fun answerPermissionPrompt(").substringBefore("fun resumeAfterQuit(")
        assertTrue(protectedPath.indexOf("authorityCurrent(context, authority)") in 0 until protectedPath.indexOf("ticket.claim("))
        assertTrue(protectedPath.contains("Claim.DIFFERENT || claim == ShizukuConsentTicket.Claim.REPLAY) return"))
        assertTrue(protectedPath.contains("val safeAllow = allow && claim == ShizukuConsentTicket.Claim.FRESH"))
        assertTrue(protectedPath.contains("val confirmedAllow = safeAllow && ticket.stillFresh("))
        assertTrue(protectedPath.contains("REQUEST_PERMISSION_REPLY_ALLOWED, confirmedAllow"))
        val approval = dir.resolve("ShizukuApprovalActivity.kt").readText()
        assertTrue(approval.contains("request.code, request.ticket, allow, permanent"))
        assertTrue(approval.contains("valid for five minutes"))
        assertTrue(approval.contains("If it expires, request access again."))
    }

    @Test fun malformedTicketCreationCannotBecomeAnAuthorization() {
        assertThrows(IllegalArgumentException::class.java) { ShizukuConsentTicket.manual(-1, 1, 0) }
        assertThrows(IllegalArgumentException::class.java) { ShizukuConsentTicket.manual(1, -1, 0) }
        assertThrows(IllegalArgumentException::class.java) { ShizukuConsentTicket.protectedPrompt(1, 1, 0, 1, 0) }
    }
}
