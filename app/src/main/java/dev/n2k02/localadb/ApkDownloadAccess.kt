package dev.n2k02.localadb

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings

/** Optional owner-granted shared storage access for exact downloaded APK imports. */
internal object ApkDownloadAccess {
    fun supported(): Boolean = Build.VERSION.SDK_INT >= 30
    fun granted(): Boolean = supported() && Environment.isExternalStorageManager()
    fun settingsIntent(context: Context): Intent =
        Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:" + context.packageName))
    fun isDownload(uri: Uri): Boolean = ApkInstallPolicy.isDownloadUri(
        uri.scheme, uri.authority, uri.pathSegments, uri.query != null || uri.fragment != null
    )
}
