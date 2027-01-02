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
        assertTrue(build.contains("dev.n2k02:updater:0.1.0-exp-3de2e7f2c331"))
        assertFalse(build.contains("implementation(\"dev.n2k02:networkcore:"))
        assertTrue(build.contains("val networkCoreVersion = \"0.1.0-exp-504f687a4a62\""))
        assertTrue(build.contains("configurationName.endsWith(\"RuntimeClasspath\")"))
        assertTrue(build.contains("requested.version == networkCoreVersion"))
        assertTrue(build.contains("selected.version == networkCoreVersion"))
        assertTrue(build.contains("dependencySubstitution"))
        assertTrue(build.contains("selected.name == \"networkcore-updater\""))
        assertTrue(build.contains("e43e422e92539bf870eb2dd0bd4e2c20a121e082e5e4bb79f49e06c5e6b4451f"))
        assertTrue(build.contains("298842d3409e41eabb88a9b21e39bf59fed641d81588f48f4f8a75f93d39d8ed"))
        assertTrue(build.contains("dependsOn(verifyExperimentalUpdaterArtifacts)"))
        assertTrue(build.contains("\"updater\" to \"0.1.0-exp-3de2e7f2c331\""))
        assertTrue(build.contains("dev.n2k02:adb-core:0.1.0-exp-c99288d07829"))
        assertTrue(build.contains("53b55fa53c24112894153e83449d17e35fbdc2fb29f5e1175ff91a7ddd858168"))
        assertTrue(build.contains("dependsOn(verifyAdbCoreArtifact)"))
    }
}
