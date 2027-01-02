package dev.n2k02.localadb

import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class NativeCommandRankTest {
    private val packages = listOf("com.example.chat", "com.example.chatextra", "com.example.video",
        "com.android.settings", "com.example.battery", "com.example.app")
    private val system = setOf("com.android.settings")
    private val phrases = listOf(
        "battery level", "how much space", "what android version is this", "user installed apps", "show crashes",
        "ram overview", "screen resolution", "Wi-Fi status", "stop chat", "clear video data",
        "locate settings apk", "remove chat permission", "app storage", "battery level unknown",
        "please check cpu load", "listen to sound", "application freeze", "find process id",
        "show network address", "allow camera", "id", "pm list packages", "a=b", "未知", "écran",
    )
    private val vocabulary = listOf("app", "apps", "storage", "time", "clear", "stop", "enable",
        "disable", "wifi", "crash", "memory", "permission", "screen", "battery", "networks", "installed",
        "user", "boot", "address", "log", "show", "how", "phone", "chat", "video", "xyz")

    @Test fun productionNativeAndReferenceAgreeOnFullSuggestions() {
        val random = Random(20270101)
        val catalog = CommandLibrary.entries.filter { it.usableInLocalAdb }.map { it.command }
        val generated = List(2400) {
            List(random.nextInt(1, 12)) { vocabulary.random(random) }.joinToString(" ")
        }
        (phrases + generated).forEachIndexed { i, query ->
            val favored = if (i % 3 == 0) emptyMap() else
                List(4) { catalog.random(random) }.associateWith { random.nextInt(51) }
            val limit = 1 + i % 7
            assertEquals("query=$query, limit=$limit", SmartCommands.suggestKotlinForTesting(
                query, packages, system, favored, limit),
                SmartCommands.suggest(query, packages, system, favored, limit))
        }
        // Out-of-contract native result counts have exact managed fallback.
        assertEquals(SmartCommands.suggestKotlinForTesting("installed apps", limit = 50),
            SmartCommands.suggest("installed apps", limit = 50))
        if (System.getProperty("localadb.shizuku.native.required") == "true")
            assertTrue("production query ranking must invoke actual native library", NativeCommandRank.nativeUsedForTesting)
    }

    @Test fun nativeBoundsOrderingAndPackageCompatibility() {
        val terms = listOf(NativeCommandRank.Term(2.0, 0b101L, 0b010L, 0L))
        val result = NativeCommandRank.rank(3, terms, 2.0, false, 0L, doubleArrayOf(0.0, 3.0, 0.0), 2)
        if (NativeCommandRank.available) {
            assertEquals(listOf(1, 0), result)
            assertEquals(listOf(0, 2), NativeCommandRank.rank(3, terms, 2.0, true, 0b101L,
                doubleArrayOf(0.0, 3.0, 0.0), 2))
            assertEquals(emptyList<Int>(), NativeCommandRank.rank(3, terms, 20.0, false, 0L,
                doubleArrayOf(0.0, 3.0, 0.0), 2))
        } else assertNull(result)
        assertNull(NativeCommandRank.rank(3, terms, Double.NaN, false, 0L, doubleArrayOf(0.0, 0.0, 0.0), 2))
        assertNull(NativeCommandRank.rank(3, terms, 2.0, false, 0L, doubleArrayOf(0.0, 0.0, 0.0), 8))
        assertNull(NativeCommandRank.rank(65, terms, 2.0, false, 0L, DoubleArray(65), 2))
        assertNull(NativeCommandRank.rank(3, listOf(NativeCommandRank.Term(1.0, 8L, 0L, 0L)),
            1.0, false, 0L, DoubleArray(3), 2))
    }

    @Test fun commandAdvisorUsesNativeWithOriginalTieAndDistanceParity() {
        // Actual production advice entry point (no shell execution).
        assertEquals("getprop name", CommandAdvisor.advise("getporp name",
            "getporp: inaccessible or not found", 127, null)?.fix)
        if (System.getProperty("localadb.shizuku.native.required") == "true")
            assertTrue("production typo advice must invoke JNI", NativeCommandRank.typoUsedForTesting)
        val random = Random(20270102)
        val names = AdbCommandCompletion.commandCatalog.map { it.substringBefore(' ') }.distinct()
        val queries = names.flatMap { name ->
            if (name.length < 2) emptyList() else listOf(name, name.dropLast(1),
                name.takeLast(1) + name.dropLast(1), name + "x",
                name.take(1) + "x" + name.drop(1))
        } + List(500) { List(random.nextInt(2, 18)) { ('a'..'f').random(random) }.joinToString("") }
        for (query in queries.filter { it.length >= 2 }) {
            val result = NativeCommandRank.closest(query, names)
            if (NativeCommandRank.available) {
                assertNotNull(query, result)
                assertEquals(query, CommandAdvisor.closestKotlinForTesting(query, names),
                    names.getOrNull(result!! - 1))
            } else assertNull(result)
        }
        assertNull(NativeCommandRank.closest("a/b", names))
        assertNull(NativeCommandRank.closest("a".repeat(65), names))
        if (NativeCommandRank.available) {
            assertEquals(0, NativeCommandRank.closest("ab", listOf("ac", "ad")))
            assertEquals(2, NativeCommandRank.closest("getporp", listOf("pm", "getprop")))
        }
    }

    @Test fun actualJniRejectsHeapShortAndMalformedBuffers() {
        if (!NativeCommandRank.available) return
        val method = NativeCommandRank::class.java.getDeclaredMethod("nativeRank",
            java.nio.ByteBuffer::class.java, Int::class.javaPrimitiveType)
        method.isAccessible = true
        fun invoke(b: java.nio.ByteBuffer?, length: Int) = method.invoke(null, b, length)
        assertEquals(-1L, invoke(null, 40))
        assertEquals(-1L, invoke(java.nio.ByteBuffer.allocate(40), 40))
        assertEquals(-1L, invoke(java.nio.ByteBuffer.allocateDirect(8), 40))
        assertEquals(-1L, invoke(java.nio.ByteBuffer.allocateDirect(40), -1))
        assertEquals(-1L, invoke(java.nio.ByteBuffer.allocateDirect(40), 5000))
        assertEquals(-1L, invoke(java.nio.ByteBuffer.allocateDirect(40), 40))
    }

    @Test fun concurrentQueriesUseIndependentInputBuffers() {
        val failures = java.util.concurrent.ConcurrentLinkedQueue<Throwable>()
        val workers = List(6) { worker ->
            Thread {
                try {
                    repeat(200) { i ->
                        val query = phrases[(i + worker) % phrases.size]
                        assertEquals(SmartCommands.suggestKotlinForTesting(query, packages, system),
                            SmartCommands.suggest(query, packages, system))
                    }
                } catch (t: Throwable) { failures.add(t) }
            }.apply { start() }
        }
        workers.forEach { it.join() }
        assertTrue("thread-local query mismatch: ${failures.peek()}", failures.isEmpty())
    }

    @Test fun syntheticEndToEndBenchmark() {
        // Not a timing gate: CI scheduling/JIT and host ABI differ from Pixel.
        // Compare the actual suggestion API, including Kotlin preprocessing and JNI.
        fun run(useNative: Boolean, loops: Int): Pair<Long, Int> {
            var checksum = 0
            val start = System.nanoTime()
            repeat(loops) {
                phrases.forEach { query ->
                    val found = if (useNative) SmartCommands.suggest(query, packages, system)
                        else SmartCommands.suggestKotlinForTesting(query, packages, system)
                    checksum += found.sumOf { it.command.length }
                }
            }
            return (System.nanoTime() - start) to checksum
        }
        val warmReference = run(false, 80)
        val warmNative = run(true, 80)
        assertEquals(warmReference.second, warmNative.second)
        val times = (1..4).map { i ->
            if (i % 2 == 0) {
                val candidate = run(true, 180)
                val reference = run(false, 180)
                reference to candidate
            } else run(false, 180) to run(true, 180)
        }
        times.forEach { (reference, candidate) -> assertEquals(reference.second, candidate.second) }
        val ref = times.map { it.first.first }.sorted()
        val native = times.map { it.second.first }.sorted()
        println("Synthetic command suggestion host: ${phrases.size * 180} queries/run, " +
            "Kotlin median ${(ref[1] + ref[2]) / 2 / 1e6} ms, " +
            "native-or-fallback median ${(native[1] + native[2]) / 2 / 1e6} ms; JNI=${NativeCommandRank.nativeUsedForTesting}")
    }
}
