package dev.n2k02.localadb

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class UiPerformanceContractTest {
    private fun code(name: String) = File("src/main/java/dev/n2k02/localadb/$name").readText()

    @Test fun completionRankingRunsOnWorkerAndResultsAreInputScoped() {
        val source = code("AdbConsolePage.kt")
        val block = source.substringAfter("val completionResult = remember(")
            .substringBefore("LaunchedEffect(completions)")
        assertTrue(block.contains("input.selection"))
        assertTrue(block.contains("mutableStateOf<List<CommandCompletion>>(emptyList())"))
        assertTrue(block.contains("LaunchedEffect(completionResult)"))
        assertTrue(block.contains("completionResult.value = withContext(Dispatchers.Default)"))
        assertTrue(block.indexOf("withContext(Dispatchers.Default)") <
            block.indexOf("AdbCommandCompletion.suggestions("))
    }

    @Test fun visiblePagesCollectOnlyWhileStarted() {
        for (name in listOf("LocalAdbScreen.kt", "AppsPage.kt", "AdbConsolePage.kt",
            "AndroidAutoInstallerCard.kt")) {
            val source = code(name)
            assertTrue(name, source.contains("collectAsStateWithLifecycle()"))
            assertTrue(name, !source.contains(".collectAsState()"))
        }
    }

    @Test fun pageStateIsRetainedWithoutKeepingPermissionScreensAlive() {
        val screen = code("LocalAdbScreen.kt")
        val apps = code("AppsPage.kt")
        assertTrue(screen.contains("rememberSaveableStateHolder()"))
        assertTrue(screen.contains("pageState.SaveableStateProvider(page.name)"))
        assertTrue(apps.contains("var search by rememberSaveable"))
        assertTrue(apps.contains("!loading && native.serviceReady"))
        assertTrue(apps.contains("!loading && adb.connected"))
        assertTrue(apps.contains("&& !registering"))
        assertTrue(screen.contains("withFrameNanos { }"))
    }

    @Test fun summaryCacheCannotBeUsedForGrantDecisions() {
        val source = code("AppAccessRepository.kt")
        assertTrue(source.contains("FreshSummaryCache<Pair<Int, Int>>(5_000L)"))
        assertTrue(source.contains("homeCounts.publish(generation"))
        val mutation = source.substringAfter("suspend fun changeAndroidGrant(")
        assertTrue(mutation.contains("invalidateDashboardCounts()"))
        assertTrue(!mutation.contains("homeCounts.read("))
        assertTrue(code("MainActivity.kt").contains("AppAccessRepository.invalidateDashboardCounts()"))
    }

    @Test fun fullScanSharesEligibilityAndMemoizesPermissionMetadata() {
        val source = code("AppAccessRepository.kt")
        val list = source.substringAfter("suspend fun list(")
            .substringBefore("private fun isGrantable")
        assertTrue(list.contains("eligiblePackages(context)"))
        assertTrue(list.contains("grantable.getOrPut(permission)"))
        assertTrue(list.contains("ensureActive()"))
        assertTrue(source.contains("if (seen.add(pkg.packageName to ai.uid))"))
    }
}
