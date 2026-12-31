package dev.n2k02.localadb

import android.annotation.SuppressLint
import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.window.DialogProperties
import dev.n2k02.theme.N2K02Theme

/** In-memory only across configuration changes; never restored from disk. */
internal class ShizukuApprovalSessionModel : ViewModel() {
    internal data class Request(
        val authority: NativeShizukuManager.PermissionAuthority,
        val target: ShizukuPermissionTarget,
        val pid: Int,
        val code: Int,
        val ticket: ShizukuConsentTicket = ShizukuConsentTicket.protectedPrompt(
            SystemClock.elapsedRealtime(), target.uid, pid, code, authority.epoch),
        var answered: Boolean = false,
    )
    internal var request: Request? = null
}

/** Protected Shizuku server permission prompt, not an app-callable grant API. */
@SuppressLint("RestrictedApi")
class ShizukuApprovalActivity : ComponentActivity() {
    private var answered = false
    private var requestUid = -1
    private var requestPid = -1
    private var requestCode = -1
    private var current: ShizukuApprovalSessionModel.Request? = null

    private fun respond(allow: Boolean, permanent: Boolean) {
        if (answered) return
        answered = true
        current?.let { request ->
            if (!request.answered) {
                request.answered = true
                NativeShizukuManager.answerPermissionPrompt(this, request.authority,
                    request.target, request.pid, request.code, request.ticket, allow, permanent)
            }
        }
        finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val action = packageName + ".intent.action.REQUEST_PERMISSION"
        if (intent.action != action) {
            finish()
            return
        }
        requestUid = intent.getIntExtra("uid", -1)
        requestPid = intent.getIntExtra("pid", -1)
        requestCode = intent.getIntExtra("requestCode", -1)
        val application = if (Build.VERSION.SDK_INT >= 33)
            intent.getParcelableExtra("applicationInfo", ApplicationInfo::class.java)
        else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra<ApplicationInfo>("applicationInfo")
        }
        if (requestUid < 0 || requestPid <= 0 || requestCode < 0 ||
            application == null || application.uid != requestUid ||
            packageManager.getPackagesForUid(requestUid)?.contains(application.packageName) != true
        ) {
            finish()
            return
        }
        val model = ViewModelProvider(this)[ShizukuApprovalSessionModel::class.java]
        val retained = model.request
        // Rotation keeps the original authority and package identity. After
        // process death, do not recreate a stale protected intent or attach it
        // to a replacement server.
        if (savedInstanceState != null && retained == null) {
            finish()
            return
        }
        if (retained != null) {
            if (retained.answered || retained.target.uid != requestUid ||
                retained.target.packageName != application.packageName ||
                retained.pid != requestPid || retained.code != requestCode ||
                !NativeShizukuManager.authorityCurrent(this, retained.authority) ||
                !retained.target.stillMatches(this)) {
                finish()
                return
            }
            current = retained
        } else {
            val authority = NativeShizukuManager.permissionAuthority(this) ?: run {
                finish()
                return
            }
            val target = runCatching {
                ShizukuPermissionTarget.capture(this, application.packageName, requestUid)
            }.getOrNull() ?: run {
                // Same protected origin and original verified Binder, deny
                // only. Do not leave a shared or changed UID request hanging.
                NativeShizukuManager.denyUnverifiedPermissionPrompt(
                    this, authority, requestUid, requestPid, requestCode)
                answered = true
                finish()
                return
            }
            current = ShizukuApprovalSessionModel.Request(authority, target, requestPid, requestCode)
            model.request = current
        }
        // Show only the actual PackageManager identity, not labels supplied
        // in the external intent. User consent is still mandatory.
        val target = checkNotNull(current).target
        val label = target.label
        setContent {
            // A single real dialog window. Drawing a Surface on this host
            // would cover the requesting app even though the window is translucent.
            N2K02Theme {
                AlertDialog(
                    onDismissRequest = { respond(false, false) },
                    properties = DialogProperties(
                        dismissOnBackPress = true,
                        dismissOnClickOutside = true,
                        usePlatformDefaultWidth = true,
                    ),
                    title = { Text("Allow Shizuku API access?") },
                    text = { Text(
                        "$label (" + target.packageName + ") is requesting privileged " +
                        "Shizuku API access with Android shell UID 2000. " +
                        "Only grant this to an app you trust. This confirmation is valid for five minutes. " +
                        "If it expires, request access again."
                    ) },
                    confirmButton = {
                        TextButton(onClick = { respond(true, true) }) {
                            Text("Allow")
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = { respond(false, false) }) {
                            Text("Deny")
                        }
                    }
                )
            }
        }
    }

    override fun onDestroy() {
        if (!isChangingConfigurations && !answered && requestUid >= 0 && requestPid > 0 && requestCode >= 0) {
            respond(false, false)
        }
        super.onDestroy()
    }
}
