package dev.n2k02.localadb

/** Presentation-only decisions: no shell command or launch side effects. */
internal object ApkInstallPopupPolicy {
    private val transferPattern = Regex("""(\d+)% transferred""")

    fun transferPercent(steps: List<String>): Int? = steps.lastOrNull {
        it.contains("pm install-write:") && it.contains("% transferred")
    }?.let { transferPattern.find(it)?.groupValues?.get(1)?.toIntOrNull() }
        ?.takeIf { it in 0..100 }

    fun isFinalizing(stage: String?): Boolean = stage?.let {
        it.contains("pm install-write: completed") ||
            it.contains("pm install-commit") ||
            it.contains("Closing app before package update") ||
            it.contains("App closed before package update") ||
            it.contains("Verifying installed package") ||
            it.contains("Shizuku shell installer returned") ||
            it.contains("ADB package manager returned")
    } == true

    /** User-facing stages do not expose shell commands or imply a completed install. */
    fun stageLabel(stage: String?): String {
        val detail = stage.orEmpty().substringAfter("  ")
        return when {
            detail.startsWith("Validating APK") -> "Checking APK compatibility"
            detail.startsWith("Connecting to Shizuku") ||
                detail.startsWith("Starting Shizuku") -> "Connecting to Shizuku"
            detail.startsWith("pm install-create") -> "Preparing installation"
            detail.startsWith("pm install-write: completed") -> "APK transferred"
            detail.startsWith("pm install-write") -> "Transferring APK"
            detail.startsWith("Closing app before") ||
                detail.startsWith("App closed before") -> "Closing app before update"
            detail.startsWith("pm install-commit") -> "Applying package"
            detail.startsWith("Verifying installed package") ||
                detail.startsWith("Shizuku shell installer returned") ||
                detail.startsWith("ADB package manager returned") -> "Checking installed version"
            detail.startsWith("Opening Android package installer") -> "Waiting for Android installer"
            else -> "Preparing installation"
        }
    }

    fun canOpenInstalledApp(verified: Boolean, target: String, ownPackage: String): Boolean =
        verified && target.isNotBlank() && target != ownPackage
}
