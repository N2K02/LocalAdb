package dev.n2k02.localadb

/** Android 17 package-replacement task restoration guard. No arbitrary command strings. */
internal object DirectInstallRestartPolicy {
    private const val LOCALADB = "dev.n2k02.localadb"
    private val packagePattern = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")

    fun validPackage(name: String): Boolean = name.length <= 255 && packagePattern.matches(name)
    fun primaryAppUid(uid: Int): Boolean = uid in 10000..19999
    fun shouldStop(sdk: Int, uid: Int, target: String, own: String, installed: Boolean,
                   system: Boolean, exclusiveUid: Boolean): Boolean =
        sdk >= 37 && primaryAppUid(uid) && installed && !system && exclusiveUid &&
            validPackage(target) && target != own && target != LOCALADB

    private fun packages(output: String): Set<String> = output.lineSequence()
        .map { it.trim() }.filter { it.startsWith("package:") }
        .map { it.removePrefix("package:") }.toSet()

    /** Android pm --uid implies UID display, e.g. package:example.app uid:10234.
     * Require the exact verified identity, not a prefix or shared UID. */
    fun trustedCaller(output: String, callerUid: Int): Boolean {
        if (!primaryAppUid(callerUid)) return false
        val rows = output.lineSequence().map { it.trim() }
            .filter { it.startsWith("package:") }.toList()
        return rows == listOf("package:$LOCALADB uid:$callerUid")
    }
    fun canStopTarget(target: String, thirdPartyOutput: String): Boolean =
        validPackage(target) && target != LOCALADB && target in packages(thirdPartyOutput)

    fun stopArgs(target: String): List<String> {
        require(validPackage(target) && target != LOCALADB)
        return listOf("force-stop", "--user", "0", target)
    }
}
