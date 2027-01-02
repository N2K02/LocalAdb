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
            it.contains("Verifying installed package") ||
            it.contains("Shizuku shell installer returned") ||
            it.contains("ADB package manager returned")
    } == true

    fun canOpenInstalledApp(verified: Boolean, target: String, ownPackage: String): Boolean =
        verified && target.isNotBlank() && target != ownPackage
}
