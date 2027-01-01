package dev.n2k02.localadb

/** Serializes the final removal with progress updates from Binder threads. */
internal class InstallNotificationGate {
    private var active: String? = null
    @Synchronized fun begin(session: String) { check(active == null); active = session }
    @Synchronized fun stage(session: String, action: () -> Unit) {
        if (active == session) action()
    }
    @Synchronized fun finish(session: String, action: () -> Unit) {
        if (active != session) return
        active = null
        action()
    }
}
