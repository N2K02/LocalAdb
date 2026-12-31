package dev.n2k02.localadb

import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** Prevent any second app-owned ADB transport after cutover. */
class AdbBrokenStreamRecoveryTest {
    private fun source(name: String) = listOf(
        File("src/main/java/dev/n2k02/localadb/" + name),
        File("app/src/main/java/dev/n2k02/localadb/" + name)
    ).first { it.isFile }.readText()

    @Test fun onlySharedCoreOwnsShellAndRecovery() {
        val transport = source("AdbTransport.kt")
        assertTrue(transport.contains("shared().execVerified(command, timeoutMs)"))
        assertFalse(transport.contains("AbsAdbConnectionManager"))
        assertFalse(transport.contains("AdbStream"))
        assertFalse(transport.contains("private var manager"))
        assertTrue(transport.contains("no legacy transport fallback"))
        val engine = source("AdbEngine.kt")
        assertFalse(engine.contains("NsdManager"))
        assertFalse(engine.contains("AdbTransport.connect("))
        assertTrue(engine.contains("SharedAdbHostAdapter.core(app)"))
        val adapter = source("SharedAdbHostAdapter.kt")
        assertTrue(adapter.contains("LibAdbWire(app, identity"))
        assertTrue(adapter.contains("LocalAdbDiscovery(app)"))
    }

    @Test fun cancelledCommandsDoNotBecomeSuccessfulResults() {
        val transport = source("AdbTransport.kt")
        assertTrue(transport.contains("catch (cancelled: CancellationException)"))
        assertTrue(transport.contains("throw cancelled"))
        assertTrue(transport.contains("AdbConsoleProtocol.wrap(validated, marker)"))
        assertTrue(transport.contains("AdbConsoleProtocol.parse(response, marker)"))
        assertTrue(source("AdbConsole.kt").contains("current?.cancel()"))
    }

    @Test fun approvedSharedLibrariesRemainPinned() {
        val build = listOf(File("app/build.gradle.kts"), File("../app/build.gradle.kts"))
            .first { it.isFile }.readText()
        assertTrue(build.contains("dev.n2k02:theme:0.1.21"))
        assertTrue(build.contains("dev.n2k02:updater:0.1.0-exp-a75ac468a5bf"))
        assertFalse(build.contains("implementation(\"dev.n2k02:networkcore:"))
        assertTrue(build.contains("val networkCoreVersion = \"0.1.0-exp-0da0bf8b156e\""))
        assertTrue(build.contains("configurationName.endsWith(\"RuntimeClasspath\")"))
        assertTrue(build.contains("requested.version == networkCoreVersion"))
        assertTrue(build.contains("selected.version == networkCoreVersion"))
        assertTrue(build.contains("f3377ae899420df89815a68bd5febd8afcdb9c44ee3825d44e728d3f9254cbb1"))
        assertTrue(build.contains("274d5549e4918b3be87618b368bcd51a68c9b189e5e4a87ead7b5eaf1c52bcb7"))
        assertTrue(build.contains("dependsOn(verifyExperimentalUpdaterArtifacts)"))
        assertTrue(build.contains("\"updater\" to \"0.1.0-exp-a75ac468a5bf\""))
        assertTrue(build.contains("dev.n2k02:adb-core:0.1.0-exp-9caa17b8470c"))
        assertTrue(build.contains("278275a8e5525a84398c7fbde8a5e169d9b14776c8625bd67725bb6d37c137c1"))
        assertTrue(build.contains("dependsOn(verifyAdbCoreArtifact)"))
    }
}
