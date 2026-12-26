package dev.n2k02.localadb

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SmartCommandsTest {
    private val packages = listOf("com.google.android.youtube", "com.example.youtubekids.extra",
        "com.whatsapp", "com.android.settings")
    private val system = setOf("com.android.settings")
    private fun first(text: String) = SmartCommands.suggest(text, packages, system).firstOrNull()?.command

    @Test fun plainWordsFindTheRightCommand() {
        assertEquals("dumpsys battery", first("battery level"))
        assertEquals("df -h", first("how much space"))
        assertEquals("getprop ro.build.version.release", first("what android version is this"))
        assertEquals("pm list packages -3", first("user installed apps"))
        assertEquals("logcat -d -b crash", first("show crashes"))
        assertEquals("dumpsys meminfo", first("ram overview"))
        assertEquals("wm size", first("screen resolution"))
        assertEquals("dumpsys wifi", first("Wi-Fi status"))
    }

    @Test fun appNamesFillInThePackage() {
        assertEquals("am force-stop com.google.android.youtube", first("stop youtube"))
        assertEquals("pm clear com.whatsapp", first("clear whatsapp data"))
        assertEquals("pm path com.whatsapp", first("locate whatsapp apk"))
        // With an app named, a command that can't target one is never offered.
        assertTrue(SmartCommands.suggest("stop youtube", packages, system).all { "youtube" in it.command })
    }

    @Test fun shellSyntaxAndUnknownTextAreLeftAlone() {
        for (text in listOf("", "id", "pm list packages", "settings secure", "ls /sdcard", "echo a | cat",
            "getprop ro.x", "qwerty zxcv", "a=b", "\$(id)", "top cpu"))
            assertTrue(text, SmartCommands.suggest(text, packages, system).isEmpty())
    }

    @Test fun hostOnlyCommandsAreNeverSuggested() {
        for (text in listOf("connect over tcp", "pair wireless code", "pull file"))
            assertTrue(text, SmartCommands.suggest(text).all { it.entry.usableInLocalAdb })
    }

    @Test fun favoritesMoveUp() {
        val usual = SmartCommands.suggest("installed apps").map { it.command }
        assertTrue(usual.size > 1)
        val favorite = usual.last()
        assertEquals(favorite, SmartCommands.suggest("installed apps", chosen = mapOf(favorite to 50)).first().command)
    }

    @Test fun suggestionsReplaceTheWholeInputAndOnlyAtItsEnd() {
        val index = CompletionIndex(packages, system)
        val pick = AdbCommandCompletion.smartSuggestions("stop youtube", 12, index, emptyMap()).first()
        assertEquals(CompletionKind.SMART, pick.kind)
        assertEquals("am force-stop <package>", pick.detail)
        assertEquals("am force-stop com.google.android.youtube", AdbCommandCompletion.apply("stop youtube", pick)?.text)
        assertTrue(AdbCommandCompletion.smartSuggestions("stop youtube", 4, index, emptyMap()).isEmpty())
    }

    @Test fun failedCommandsGetAPlainReasonAndACertainFix() {
        fun advise(command: String, output: String, exit: Int? = 1, error: String? = null) =
            CommandAdvisor.advise(command, output, exit, error)
        assertNull(advise("id", "uid=2000(shell)", 0))
        assertNull(advise("false", ""))
        assertEquals("getprop ro.x", advise("getporp ro.x", "/system/bin/sh: getporp: inaccessible or not found", 127)?.fix)
        assertNull(advise("frobnicate", "/system/bin/sh: frobnicate: inaccessible or not found", 127)?.fix)
        assertTrue(advise("pm clear <package>", "syntax error")!!.text.contains("<package>"))
        assertTrue(advise("pm path x", "Unknown package: x")!!.text.contains("isn't installed"))
        assertTrue(advise("cat /data/x", "cat: /data/x: Permission denied")!!.text.contains("isn't allowed"))
        assertTrue(advise("pm grant a b", "java.lang.SecurityException: Permission b is not a changeable permission type")!!
            .text.contains("doesn't let ADB change"))
        assertEquals("pm help", advise("pm lst", "Unknown command: lst")?.fix)
        assertTrue(advise("logcat", "", null, "Command timed out")!!.text.contains("time limit"))
    }

    @Test fun distanceCountsASwapOnce() {
        assertEquals(0, CommandAdvisor.distance("pm", "pm"))
        assertEquals(1, CommandAdvisor.distance("getporp", "getprop"))
        assertEquals(1, CommandAdvisor.distance("dumpsy", "dumpsys"))
        assertEquals(2, CommandAdvisor.distance("ab", ""))
    }

    @Test fun assistantStaysOfflineAndNeverRunsAnything() {
        fun code(name: String) = listOf(java.io.File("src/main/java/dev/n2k02/localadb/$name"),
            java.io.File("app/src/main/java/dev/n2k02/localadb/$name")).first { it.isFile }.readText()
        for (name in listOf("SmartCommands.kt", "SmartChoices.kt")) {
            val source = code(name)
            for (banned in listOf("java.net", "okhttp", "AdbTransport", "AdbConsole.execute"))
                assertFalse("$name uses $banned", source.contains(banned))
        }
    }
}
