package dev.n2k02.localadb

import org.junit.Assert.*
import org.junit.Test

class DirectInstallRestartPolicyTest {
    private val p = DirectInstallRestartPolicy
    @Test fun onlyAndroid17ExistingExclusiveThirdPartyAppsAreStopped() {
        fun stop(sdk: Int = 37, uid: Int = 10234, target: String = "example.app",
                 installed: Boolean = true, system: Boolean = false, exclusive: Boolean = true) =
            p.shouldStop(sdk, uid, target, "dev.n2k02.localadb", installed, system, exclusive)
        assertTrue(stop())
        assertFalse(stop(sdk = 36))
        assertFalse(stop(uid = 110234))
        assertFalse(stop(installed = false))
        assertFalse(stop(system = true))
        assertFalse(stop(exclusive = false))
        assertFalse(stop(target = "dev.n2k02.localadb"))
        assertFalse(stop(target = "example.app; echo bad"))
    }

    @Test fun callerAndTargetMustMatchExactPackage() {
        assertTrue(p.trustedCaller("package:dev.n2k02.localadb uid:10234", 10234))
        assertTrue(p.trustedCaller("  package:dev.n2k02.localadb uid:10234\n", 10234))
        assertFalse(p.trustedCaller("package:dev.n2k02.localadb", 10234))
        assertFalse(p.trustedCaller("package:dev.n2k02.localadb uid:10235", 10234))
        assertFalse(p.trustedCaller("package:dev.n2k02.localadb.other uid:10234", 10234))
        assertFalse(p.trustedCaller("package:dev.n2k02.localadb uid:10234\npackage:example.other uid:10234", 10234))
        assertFalse(p.trustedCaller("package:dev.n2k02.localadb uid:10234,10235", 10234))
        assertFalse(p.trustedCaller("package:dev.n2k02.localadb uid:2000", 2000))
        assertTrue(p.canStopTarget("example.app", "package:example.app\npackage:example.app.other"))
        assertFalse(p.canStopTarget("example.app", "package:example.app.other"))
        assertFalse(p.canStopTarget("dev.n2k02.localadb", "package:dev.n2k02.localadb"))
        assertEquals(listOf("force-stop", "--user", "0", "example.app"), p.stopArgs("example.app"))
    }
}
