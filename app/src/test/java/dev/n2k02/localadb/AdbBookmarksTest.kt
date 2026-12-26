package dev.n2k02.localadb

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdbBookmarksTest {
    private fun code(name: String) = listOf(File("src/main/java/dev/n2k02/localadb/$name"),
        File("app/src/main/java/dev/n2k02/localadb/$name")).first { it.isFile }.readText()

    @Test fun savingKeepsTheListSortedAndRemovingTakesOnlyThatCommand() {
        assertEquals(listOf("id", "ls") to AdbBookmarks.SAVED, AdbBookmarks.toggle(listOf("ls"), "id"))
        assertEquals(listOf("ls") to AdbBookmarks.REMOVED, AdbBookmarks.toggle(listOf("id", "ls"), "id"))
    }

    @Test fun fullListRefusesInsteadOfDroppingASavedCommand() {
        val full = listOf("a", "b")
        assertEquals(full to AdbBookmarks.FULL, AdbBookmarks.toggle(full, "c", limit = 2))
        assertEquals(listOf("b") to AdbBookmarks.REMOVED, AdbBookmarks.toggle(full, "a", limit = 2))
    }

    @Test fun savedStateIgnoresSurroundingSpaceAndInvalidInput() {
        assertTrue(AdbBookmarks.contains(listOf("id"), "  id \n"))
        assertFalse(AdbBookmarks.contains(listOf("id"), "ls"))
        assertFalse(AdbBookmarks.contains(listOf("id"), "   "))
    }

    @Test fun historyIsShownNewestFirstWithoutReversingItAgain() {
        val page = code("AdbConsolePage.kt")
        assertTrue(page.contains("if (selectedTab == 1) console.history\n"))
        assertFalse(page.contains("console.history.asReversed()"))
        assertFalse(page.contains("Save / Remove"))
    }

    @Test fun commandsPageLeavesTitleAndBackToTheAppHeader() {
        val commands = code("CommandLibraryPage.kt")
        assertFalse(commands.contains("Browse shell commands"))
        assertFalse(commands.contains("onBack"))
        assertTrue(code("LocalAdbScreen.kt").contains("if (page !in mainTabs) IconButton(onClick = { goBack() })"))
    }
}
