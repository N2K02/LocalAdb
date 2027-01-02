package dev.n2k02.localadb

import org.junit.Assert.*
import org.junit.Test

class InstallNotificationHistoryTest {
    @Test fun lateStagesCannotRecreateProgress() {
        val gate = InstallNotificationGate()
        val events = mutableListOf<String>()
        gate.begin("a")
        gate.stage("a") { events.add("progress") }
        gate.finish("a") { events.add("remove") }
        gate.stage("a") { events.add("late") }
        gate.finish("a") { events.add("duplicate") }
        gate.begin("b")
        gate.stage("a") { events.add("old") }
        gate.finish("a") { events.add("old removal") }
        gate.stage("b") { events.add("new") }
        assertEquals(listOf("progress", "remove", "new"), events)
    }
    @Test fun expiryAtExactlyThreeDays() {
        val now = 1_800_000_000_000L
        val ttl = InstallHistoryPolicy.RETENTION_MS
        assertEquals(259200000L, ttl)
        assertTrue(InstallHistoryPolicy.retained(now - ttl + 1, now))
        assertFalse(InstallHistoryPolicy.retained(now - ttl, now))
        assertFalse(InstallHistoryPolicy.retained(now - ttl - 1, now))
        assertFalse(InstallHistoryPolicy.retained(now + 1, now))
        assertFalse(InstallHistoryPolicy.retained(0, now))
    }
}
