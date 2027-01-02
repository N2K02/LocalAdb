package dev.n2k02.localadb

/** Fixed, original LocalADB payload preparation and result contract. The
 * shared authenticated ADB transport and Android owner are still authority.
 * No generic command, pathname, package or process input is accepted. */
internal object ShizukuSupervisorPlan {
    const val PACKAGE = "dev.n2k02.localadb"
    const val ROOT = "/data/local/tmp/dev.n2k02.localadb-shizuku"
    const val BINARY = "$ROOT/localadb-shizuku-supervisor"
    const val TIMEOUT_MS = 75_000L
    private val dollar = '$'
    private val pinPattern = Regex("[0-9a-f]{64}")
    enum class Payload(val endpoint: String, val mode: Int) {
        BASE("embedded", 400), STARTER("starter", 700), RISH("rish", 644), SUPERVISOR("supervisor", 700),
    }
    data class Pins(val supervisor: String, val base: String, val starter: String, val rish: String) {
        fun digest(payload: Payload) = when (payload) {
            Payload.BASE -> base; Payload.STARTER -> starter; Payload.RISH -> rish; Payload.SUPERVISOR -> supervisor
        }
    }
    fun parsePins(text: String): Pins {
        require(text.length <= 512)
        val lines = text.removeSuffix("\n").split('\n')
        val labels = listOf("supervisor", "base", "starter", "rish")
        require(lines.size == labels.size)
        val hashes = labels.zip(lines).map { (label, line) ->
            require(line.startsWith("$label="))
            line.removePrefix("$label=").also { require(pinPattern.matches(it)) }
        }
        return Pins(hashes[0], hashes[1], hashes[2], hashes[3])
    }
    private fun shortAbi(abi: ShizukuNativeLibraries.Target): String {
        require(ShizukuNativeLibraries.select(listOf(abi.apkAbi)) == abi)
        return abi.serverAbi
    }
    private fun requireDirectory(path: String, root: Boolean, create: Boolean = true): String {
        // Fixed application-owned paths only. Never chmod a symlink, foreign
        // directory, parent /data/local/tmp, or any directory recursively.
        val stage = if (root) "root" else if (path == "$ROOT/lib") "lib" else "abi"
        fun fail(reason: String) = "{ echo localadb_dir:$stage:$reason; exit 1; }"
        val modes = if (root) "[ \"${dollar}mode\" = 700 ]" else "{ [ \"${dollar}mode\" = 700 ] || [ \"${dollar}mode\" = 755 ]; }"
        val dir = "\"${dollar}d\""
        val make = if (create) "{ test -d $dir || { test ! -e $dir || ${fail("not_directory")}; mkdir -m 700 $dir || ${fail("mkdir_failed")}; }; }"
            else "test -d $dir"
        val owner = "[ \"${dollar}(stat -c %u $dir)\" = 2000 ]"
        return "{ d=$path; test ! -L $dir || ${fail("symlink")}; " +
            "$make || ${fail("missing")}; " +
            "test -d $dir && test ! -L $dir || ${fail("not_directory")}; " +
            "$owner || ${fail("wrong_owner")}; " +
            "mode=${dollar}(stat -c %a $dir) || ${fail("stat_failed")}; " +
            "if ! $modes; then test -d $dir && test ! -L $dir && $owner && chmod 700 $dir || ${fail("chmod_failed")}; fi; " +
            "test -d $dir && test ! -L $dir && $owner || ${fail("ownership_changed")}; " +
            "mode=${dollar}(stat -c %a $dir) && $modes || ${fail("mode_invalid")}; " +
            "test -r $dir && test -w $dir && test -x $dir || ${fail("access_denied")}; true; }"
    }
    fun verifiedExistingRoot(): String = "( test -d $ROOT && test ! -L $ROOT && " +
        "[ \"${dollar}(stat -c %u $ROOT)\" = 2000 ] && [ \"${dollar}(stat -c %a $ROOT)\" = 700 ] && " +
        "echo localadb_owned_root )"
    fun repairExistingRoot(): String = "( " + requireDirectory(ROOT, true, create = false) + " && echo localadb_owned_root )"
    fun prepareDirectories(abi: ShizukuNativeLibraries.Target): String =
        "( [ \"${dollar}(id -u)\" = 2000 ] || { echo localadb_dir:shell:wrong_uid; exit 1; }; " +
            "test -d /data/local/tmp && test -w /data/local/tmp && test -x /data/local/tmp || { echo localadb_dir:parent:access_denied; exit 1; }; " +
            requireDirectory(ROOT, true) + " && " + requireDirectory("$ROOT/lib", false) + " && " +
            requireDirectory("$ROOT/lib/${shortAbi(abi)}", false) + " && echo localadb_supervisor_dirs_ready )"
    fun directoryFailure(output: String, exit: Int, truncated: Boolean): String {
        if (truncated) return "directory response truncated"
        val marker = Regex("localadb_dir:(shell|parent|root|lib|abi):(wrong_uid|access_denied|symlink|not_directory|mkdir_failed|missing|wrong_owner|stat_failed|chmod_failed|ownership_changed|mode_invalid)")
        val matches = output.lineSequence().mapNotNull { marker.matchEntire(it.trim()) }.take(2).toList()
        if (matches.size != 1) return "directory check returned exit $exit without a valid failure marker"
        val (stage, reason) = matches.single().destructured
        return "$stage: " + reason.replace('_', ' ')
    }
    fun destination(payload: Payload, abi: ShizukuNativeLibraries.Target): String = when (payload) {
        Payload.BASE -> "$ROOT/base.apk"
        Payload.STARTER -> "$ROOT/libshizuku.so"
        Payload.RISH -> "$ROOT/lib/${shortAbi(abi)}/librish.so"
        Payload.SUPERVISOR -> BINARY
    }
    fun extract(payload: Payload, abi: ShizukuNativeLibraries.Target, pins: Pins): String {
        val dest = destination(payload, abi)
        val parent = if (payload == Payload.RISH) "$ROOT/lib/${shortAbi(abi)}" else ROOT
        val expected = pins.digest(payload).also { require(pinPattern.matches(it)) }
        // Only the exact verified own directory/files. Never truncate an
        // existing link or foreign/non-regular destination. Atomic temp rename
        // after verifying the digest; shell UID is still a shared OS identity.
        val ensureDestination = "test ! -L $dest && { test ! -e $dest || { test -f $dest && " +
            "[ \"${dollar}(stat -c %u $dest)\" = 2000 ] && [ \"${dollar}(stat -c %h $dest)\" = 1 ]; }; }"
        return "( " + requireDirectory(ROOT, true) + " && " +
            (if (payload == Payload.RISH) requireDirectory("$ROOT/lib", false) + " && " + requireDirectory(parent, false) + " && " else "") +
            "$ensureDestination && tmp=${dollar}(mktemp $parent/.localadb-stage.XXXXXXXX) && " +
            "trap 'rm -f \"${dollar}tmp\"' EXIT && test -f \"${dollar}tmp\" && test ! -L \"${dollar}tmp\" && " +
            "content read --uri content://$PACKAGE.embedded-shizuku/${payload.endpoint} > \"${dollar}tmp\" && " +
            "test -s \"${dollar}tmp\" && chmod ${payload.mode} \"${dollar}tmp\" && " +
            "actual=${dollar}(sha256sum \"${dollar}tmp\") && [ \"${dollar}{actual%% *}\" = $expected ] && " +
            "$ensureDestination && mv -f \"${dollar}tmp\" $dest && sha256sum $dest )"
    }
    private val generationPattern = Regex("[0-9a-f]{32}")
    fun validGeneration(value: String): Boolean = generationPattern.matches(value)
    enum class Operation(val arg: String, val marker: String) {
        PREPARE("--prepare", "localadb_supervisor:prepared"),
        LAUNCH("--launch", "localadb_supervisor:starter_finished"),
        CANCEL("--cancel", "localadb_supervisor:cancel_acknowledged_idle"),
    }
    fun command(operation: Operation, generation: String): String {
        require(validGeneration(generation))
        return "$BINARY ${operation.arg} $generation"
    }
    fun acknowledged(operation: Operation, exit: Int, output: String, truncated: Boolean): Boolean =
        !truncated && exit == 0 && output.length <= 256 && output.trim() == operation.marker
    enum class CancelProof { IDLE, MAY_HAVE_STARTED, UNCONFIRMED }
    fun cancelProof(exit: Int, output: String, truncated: Boolean): CancelProof {
        if (truncated || exit != 0 || output.length > 256) return CancelProof.UNCONFIRMED
        return when (output.trim()) {
            "localadb_supervisor:cancel_acknowledged_idle" -> CancelProof.IDLE
            "localadb_supervisor:cancel_acknowledged_started" -> CancelProof.MAY_HAVE_STARTED
            else -> CancelProof.UNCONFIRMED
        }
    }
    fun priorBoot(earlier: Int, current: Int): Boolean = earlier >= 0 && current > earlier
    fun stoppedProof(cancel: CancelProof, earlierBinder: Boolean, currentBinder: Boolean,
                     earlierBoot: Int, currentBoot: Int, ownedPidStopped: Boolean): Boolean {
        if (currentBinder) return false
        return when (cancel) {
            CancelProof.IDLE -> true
            CancelProof.UNCONFIRMED -> false
            CancelProof.MAY_HAVE_STARTED -> earlierBinder || ownedPidStopped ||
                priorBoot(earlierBoot,currentBoot)
        }
    }
    fun digestCommand(): String = "( test -f $BINARY && test ! -L $BINARY && " +
        "[ \"${dollar}(stat -c %u $BINARY)\" = 2000 ] && [ \"${dollar}(stat -c %a $BINARY)\" = 700 ] && " +
        "[ \"${dollar}(stat -c %h $BINARY)\" = 1 ] && sha256sum $BINARY )"
    enum class Outcome { FINISHED, INTEGRITY, OWNERSHIP, UNCERTAIN }
    private val ownershipStages = setOf("root", "generation", "lib", "abi", "base", "starter", "rish",
        "base_hash", "rish_hash", "starter_hash", "server_log")
    fun ownershipStage(output: String): String? = output.trim().removePrefix("localadb_supervisor:ownership:")
        .takeIf { output.trim().startsWith("localadb_supervisor:ownership:") && it in ownershipStages }
    fun outcome(exit: Int, output: String, truncated: Boolean): Outcome {
        if (truncated || output.length > 256) return Outcome.UNCERTAIN
        if (exit != 0 && ownershipStage(output) != null) return Outcome.OWNERSHIP
        return when (output.trim()) {
            "localadb_supervisor:starter_finished" -> if (exit == 0) Outcome.FINISHED else Outcome.UNCERTAIN
            "localadb_supervisor:integrity" -> if (exit != 0) Outcome.INTEGRITY else Outcome.UNCERTAIN
            "localadb_supervisor:ownership" -> if (exit != 0) Outcome.OWNERSHIP else Outcome.UNCERTAIN
            else -> Outcome.UNCERTAIN
        }
    }
}
