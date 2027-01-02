package dev.n2k02.localadb

import kotlin.math.ln

/**
 * Offline command assistant. It turns plain words ("stop youtube", "how much space") into one of
 * LocalAdb's own documented commands. Everything runs in memory on the phone: no network, no model
 * download. A suggestion only fills the input field; running it stays the person's step.
 */
internal object SmartCommands {
    data class Suggestion(val entry: CommandExample, val command: String)

    private const val MIN_COVERAGE = 0.6
    private const val PACKAGE = "<package>"
    private val wordPattern = Regex("[a-z0-9]+")
    /** Plain words only: anything that looks like shell syntax is left to autocomplete. */
    private val plainText = Regex("[\\p{L}0-9 ,?!'’.-]+")

    private val filler = ("a an the my me i this that of for from in on at to is are was it its what which " +
        "how much many do does can could you please want need now current phone android all any and with " +
        "show see check read list display get give tell find inspect view look open run make").split(' ').toSet()

    /** Everyday words mapped to the word the library uses. */
    private val meaning: Map<String, String> = buildMap {
        fun say(canonical: String, words: String) = words.split(' ').forEach { put(it, canonical) }
        say("app", "app apps application applications package packages program programs")
        say("wifi", "wifi wlan wireless")
        say("memory", "memory ram meminfo")
        say("storage", "storage disk space volume capacity")
        say("clear", "clear delete erase wipe reset")
        say("stop", "stop kill close quit end force")
        say("version", "version release")
        say("boot", "boot uptime reboot restarted")
        say("crash", "crash crashed crashes crashing")
        say("log", "log logs logcat messages")
        say("network", "network networks internet networking")
        say("address", "address addresses ip")
        say("process", "process processes pid pids")
        say("screen", "screen display resolution")
        say("permission", "permission permissions")
        say("grant", "grant allow")
        say("revoke", "revoke deny remove")
        say("disable", "disable disabled freeze")
        say("enable", "enable unfreeze")
        say("cpu", "cpu processor load")
        say("battery", "battery charge charging")
        say("install", "install installed")
        say("notification", "notification notifications alerts")
        say("connection", "connection connections connected")
        say("setting", "setting settings")
        say("time", "time clock date")
        say("model", "model name")
        say("api", "api sdk")
        say("text", "text type typing write")
        say("press", "press push button")
    }

    private fun canonical(word: String): String = meaning[word]
        ?: meaning[word.removeSuffix("s")] ?: if (word.length > 4) word.removeSuffix("s") else word

    private fun terms(text: String): List<String> =
        wordPattern.findAll(text.lowercase(java.util.Locale.ROOT).replace("wi-fi", "wifi"))
            .map { it.value }.filter { it !in filler }.map(::canonical).toList()

    private class Indexed(val entry: CommandExample) {
        val title = titleTerms(entry.title)
        val command = terms(entry.command.replace(Regex("<[^>]+>"), " ")).toSet()
        val description = terms(entry.description).toSet()
        val all = title + command + description
        private fun titleTerms(text: String) =
            wordPattern.findAll(text.lowercase(java.util.Locale.ROOT).replace("wi-fi", "wifi"))
                .map { canonical(it.value) }.filter { it !in filler }.toSet()
    }

    private val index by lazy { CommandLibrary.entries.filter { it.usableInLocalAdb }.map { Indexed(it) } }
    private val rarity by lazy {
        val seen = HashMap<String, Int>()
        index.forEach { item -> item.all.forEach { seen[it] = (seen[it] ?: 0) + 1 } }
        seen.mapValues { (_, count) -> ln(1.0 + index.size.toDouble() / count) }
    }
    // Build the numeric index once, from the same canonical library index.
    // A signed Long carries all 64 bits; a larger future catalog uses Kotlin.
    private val numericIndex by lazy {
        if (index.size > 64) null else rarity.mapValues { (term, weight) ->
            var title = 0L
            var command = 0L
            var description = 0L
            index.forEachIndexed { i, item ->
                val bit = 1L shl i
                if (term in item.title) title = title or bit
                if (term in item.command) command = command or bit
                if (term in item.description) description = description or bit
            }
            NativeCommandRank.Term(weight, title, command, description)
        }
    }
    private val numericAppMask by lazy {
        if (index.size > 64) 0L else index.foldIndexed(0L) { i, mask, item ->
            if (PACKAGE in item.entry.command) mask or (1L shl i) else mask
        }
    }

    private val shellWords by lazy {
        (AdbCommandCompletion.commandCatalog + CommandLibrary.entries.map { it.command })
            .map { it.substringBefore(' ') }.toSet()
    }

    /** [chosen] counts how often each library command was picked before, so favorites move up. */
    fun suggest(input: String, packages: List<String> = emptyList(), systemPackages: Set<String> = emptySet(),
                chosen: Map<String, Int> = emptyMap(), limit: Int = 3): List<Suggestion> =
        suggestImpl(input, packages, systemPackages, chosen, limit, true)

    /** Original Kotlin scoring remains the independent parity reference. */
    internal fun suggestKotlinForTesting(input: String, packages: List<String> = emptyList(),
                systemPackages: Set<String> = emptySet(), chosen: Map<String, Int> = emptyMap(),
                limit: Int = 3): List<Suggestion> =
        suggestImpl(input, packages, systemPackages, chosen, limit, false)

    private fun suggestImpl(input: String, packages: List<String>, systemPackages: Set<String>,
                chosen: Map<String, Int>, limit: Int, native: Boolean): List<Suggestion> {
        val text = input.trim()
        if (text.length !in 3..160 || !plainText.matches(text)) return emptyList()
        if (text.substringBefore(' ').lowercase(java.util.Locale.ROOT) in shellWords) return emptyList()
        val wanted = terms(text).distinct()
        val (known, unknown) = wanted.partition { it in rarity }
        if (known.isEmpty()) return emptyList()
        // A word the library doesn't know is probably an app: "youtube" in "stop youtube".
        val target = unknown.firstNotNullOfOrNull { appFor(it, packages, systemPackages) }
        val needed = known.sumOf { rarity.getValue(it) } + unknown.size * (if (target != null) 0.0 else 1.0)
        fun suggestion(item: Indexed) = Suggestion(item.entry,
            if (target != null) item.entry.command.replace(PACKAGE, target) else item.entry.command)
        if (native && limit in 1..7 && NativeCommandRank.available) numericIndex?.let { numeric ->
            val terms = known.map { numeric.getValue(it) }
            // The log bonus must preserve the former score and FP order.
            // Most candidates have never been chosen; ln(1.0) == 0.0.
            val bonuses = DoubleArray(index.size) { i ->
                val count = chosen[index[i].entry.command] ?: 0
                if (count == 0) 0.0 else ln(1.0 + count)
            }
            NativeCommandRank.rank(index.size, terms, needed, target != null, numericAppMask, bonuses, limit)
                ?.let { ranked -> return ranked.map { suggestion(index[it]) } }
        }
        return index.mapNotNull { item ->
            val found = known.filter { it in item.all }
            if (found.none { it in item.title || it in item.command }) return@mapNotNull null
            if (found.sumOf { rarity.getValue(it) } / needed < MIN_COVERAGE) return@mapNotNull null
            val takesApp = PACKAGE in item.entry.command
            if (target != null && !takesApp) return@mapNotNull null
            val score = found.sumOf { term ->
                rarity.getValue(term) * when (term) {
                    in item.title -> 3.0
                    in item.command -> 2.0
                    else -> 1.0
                }
            } + ln(1.0 + (chosen[item.entry.command] ?: 0)) - (if (takesApp && target == null) 0.5 else 0.0)
            score to suggestion(item)
        }.sortedByDescending { it.first }.take(limit).map { it.second }
    }

    /** The person's own apps first, then the shortest name; null when nothing matches a whole part. */
    private fun appFor(word: String, packages: List<String>, system: Set<String>): String? {
        if (word.length < 3) return null
        return packages.filter { name -> name.lowercase(java.util.Locale.ROOT).split('.').any { it.contains(word) } }
            .minWithOrNull(compareBy<String>({ it in system }, { it.length }, { it }))
    }
}

/** Explains a failed command in plain words and, where the fix is certain, offers it. */
internal object CommandAdvisor {
    data class Advice(val text: String, val fix: String? = null)

    private val missing = Regex("""(?:^|\s)([A-Za-z0-9_.-]+): (?:inaccessible or )?not found""")
    private val placeholder = Regex("<[a-z][a-z0-9]*>")

    fun advise(command: String, output: String, exitCode: Int?, error: String?): Advice? {
        if (exitCode == 0 && error == null) return null
        placeholder.find(command)?.let {
            return Advice("Replace ${it.value} with a real value before running this.")
        }
        val text = (error.orEmpty() + "\n" + output).take(8_000)
        fun has(vararg parts: String) = parts.any { text.contains(it, ignoreCase = true) }
        missing.find(text)?.groupValues?.get(1)?.let { word ->
            val near = closest(word)
            return if (near != null && command.trimStart().startsWith(word))
                Advice("\u201c$word\u201d isn't a command on this phone. Did you mean \u201c$near\u201d?",
                    near + command.trimStart().removePrefix(word))
            else Advice("\u201c$word\u201d isn't a command on this phone.")
        }
        return when {
            has("not a changeable permission", "managed by role", "has not requested permission") ->
                Advice("Android doesn't let ADB change this permission for this app.")
            has("Unknown package", "is not installed for", "Unable to find package", "No package found") ->
                Advice("That app isn't installed for this user. Type part of its name to pick the exact package.")
            has("SecurityException", "Permission denial", "Permission denied", "Operation not permitted") ->
                Advice("The ADB shell isn't allowed to do this. Some settings and app data need root.")
            has("No such file or directory") -> Advice("That path doesn't exist, or the ADB shell can't see it.")
            has("Unknown option", "Unknown command", "unknown command") ->
                Advice("The command exists, but one of its options doesn't. Its help lists the valid ones.",
                    helpFor(command))
            has("timed out", "timeout") ->
                Advice("It ran longer than the time limit. Commands that never end, like logcat without -d, need a limit.")
            else -> null
        }
    }

    private fun helpFor(command: String): String? {
        val words = command.trim().split(Regex("\\s+"))
        return when (words.firstOrNull()) {
            "cmd" -> words.getOrNull(1)?.let { "cmd $it help" }
            "pm", "am", "wm", "settings", "appops", "svc" -> words.first() + " help"
            else -> null
        }
    }

    private val commands by lazy {
        AdbCommandCompletion.commandCatalog.map { it.substringBefore(' ') }.distinct()
    }

    private fun closest(word: String): String? {
        if (word.length < 2) return null
        val normalized = word.lowercase(java.util.Locale.ROOT)
        NativeCommandRank.closest(normalized, commands)?.let { index ->
            return commands.getOrNull(index - 1)
        }
        return closestKotlinForTesting(normalized, commands)
    }

    internal fun closestKotlinForTesting(normalized: String, names: List<String>): String? {
        val reach = if (normalized.length <= 4) 1 else 2
        val ranked = names.filter { kotlin.math.abs(normalized.length - it.length) <= reach }
            .map { it to distance(normalized, it) }
            .filter { it.second in 1..reach }.sortedBy { it.second }
        // Two equally close names would be a guess.
        if (ranked.isEmpty() || ranked.size > 1 && ranked[0].second == ranked[1].second) return null
        return ranked[0].first
    }

    /** Edits needed to turn one word into the other; swapping two neighbors counts once. */
    internal fun distance(a: String, b: String): Int {
        val d = Array(a.length + 1) { i -> IntArray(b.length + 1) { j -> if (i == 0) j else if (j == 0) i else 0 } }
        for (i in 1..a.length) for (j in 1..b.length) {
            val cost = if (a[i - 1] == b[j - 1]) 0 else 1
            d[i][j] = minOf(d[i - 1][j] + 1, d[i][j - 1] + 1, d[i - 1][j - 1] + cost)
            if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1])
                d[i][j] = minOf(d[i][j], d[i - 2][j - 2] + 1)
        }
        return d[a.length][b.length]
    }
}
