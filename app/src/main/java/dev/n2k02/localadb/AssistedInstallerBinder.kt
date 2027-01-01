package dev.n2k02.localadb

import android.annotation.SuppressLint
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.os.Process
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuBinderWrapper
import rikka.shizuku.SystemServiceHelper
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import dev.n2k02.localadb.AndroidAutoInstallPolicy.LaunchResult
import dev.n2k02.localadb.AndroidAutoInstallPolicy.LaunchStatus

/**
 * On recent Android, try the same system confirmation activity through the
 * existing authorized Shizuku Binder, without spawning a separate helper.
 * Do not relax hidden API restrictions globally. If preparation is unavailable,
 * the existing verified shell helper remains the compatibility path.
 */
internal object AssistedInstallerBinder {
    private data class Prepared(val target: Any, val method: Method, val args: Array<Any?>)

    /** Null means no launch was dispatched; only then may the caller fall back. */
    @SuppressLint("BlockedPrivateApi", "DiscouragedPrivateApi", "PrivateApi")
    fun launch(request: Intent, verifiedComponents: Set<String>, authority: String): LaunchResult? {
        if (Build.VERSION.SDK_INT < 35) return null
        val component = request.component ?: return LaunchResult(LaunchStatus.REJECTED, "Missing installer component")
        if (component.flattenToString() !in verifiedComponents ||
            request.action != AndroidAutoInstallPolicy.INSTALL_ACTION ||
            request.type != AndroidAutoInstallPolicy.APK_MIME_TYPE ||
            AndroidAutoInstallPolicy.sessionFromUri(request.dataString.orEmpty(), authority) == null ||
            request.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION == 0) {
            return LaunchResult(LaunchStatus.REJECTED, "Invalid verified installer request")
        }
        if (!runCatching { Shizuku.pingBinder() && Shizuku.getUid() == Process.SHELL_UID }
                .getOrDefault(false)) {
            return LaunchResult(LaunchStatus.REJECTED, "Authorized Shizuku shell unavailable")
        }

        val prepared = try {
            val binder = SystemServiceHelper.getSystemService("activity_task") ?: return null
            val stub = Class.forName("android.app.IActivityTaskManager\$Stub")
            val target = stub.getDeclaredMethod("asInterface", IBinder::class.java)
                .invoke(null, ShizukuBinderWrapper(binder)) ?: return null
            val method = target.javaClass.methods.firstOrNull {
                it.name == "startActivityAsUser" && it.returnType == Integer.TYPE &&
                    AndroidAutoInstallPolicy.activityStartShape(it.parameterTypes.map { type -> type.name }) != null
            } ?: return null
            val shape = AndroidAutoInstallPolicy.activityStartShape(method.parameterTypes.map { it.name })
                ?: return null
            // The request is reconstructed rather than forwarding arbitrary extras.
            val intent = Intent(AndroidAutoInstallPolicy.INSTALL_ACTION).apply {
                setDataAndType(request.data, AndroidAutoInstallPolicy.APK_MIME_TYPE)
                setComponent(component)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                putExtra(Intent.EXTRA_NOT_UNKNOWN_SOURCE, true)
                putExtra(Intent.EXTRA_INSTALLER_PACKAGE_NAME, AndroidAutoInstallPolicy.VENDING)
                putExtra("android.content.pm.extra.INSTALL_REASON", 1)
                putExtra(Intent.EXTRA_REFERRER_NAME, "android-app://" + AndroidAutoInstallPolicy.VENDING)
            }
            // Android UIDs encode their owning user. Do not hard-code user zero.
            val userId = Process.myUid() / 100_000
            val args: Array<Any?> = when (shape) {
                AndroidAutoInstallPolicy.ActivityStartShape.FEATURE_ID ->
                    arrayOf(null, "com.android.shell", null, intent, intent.type, null, null,
                        0, 0, null, null, userId)
                AndroidAutoInstallPolicy.ActivityStartShape.LEGACY ->
                    arrayOf(null, "com.android.shell", intent, intent.type, null, null,
                        0, 0, null, null, userId)
            }
            method.isAccessible = true
            Prepared(target, method, args)
        } catch (failure: Exception) {
            appLog.append("AA wrapped Binder preparation unavailable: " + failure.javaClass.simpleName)
            return null
        } catch (failure: LinkageError) {
            return null
        }

        // Once dispatched, a failure might still leave a confirmation activity.
        // Do not launch again, even if the remote result is ambiguous.
        return try {
            val code = prepared.method.invoke(prepared.target, *prepared.args) as Int
            LaunchResult(AndroidAutoInstallPolicy.binderLaunchStatus(code), "Wrapped Binder start result $code")
        } catch (failure: Exception) {
            val cause = (failure as? InvocationTargetException)?.targetException ?: failure
            LaunchResult(LaunchStatus.UNKNOWN, "Wrapped Binder result unavailable: " + cause.javaClass.simpleName)
        } catch (failure: LinkageError) {
            LaunchResult(LaunchStatus.UNKNOWN, "Wrapped Binder unavailable after dispatch")
        }
    }
}
