package dev.n2k02.localadb

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test
import java.io.File
import java.util.UUID

class ApkInstallContractTest {
    @Test fun inaccessibleApkOffersSystemDocumentPickerAndRestagesOnlyAfterError() {
        val activity = File("src/main/java/dev/n2k02/localadb/ApkInstallActivity.kt").readText()
        val model = File("src/main/java/dev/n2k02/localadb/ApkInstallViewModel.kt").readText()
        assertTrue(activity.contains("ActivityResultContracts.OpenDocument()"))
        assertTrue(activity.contains("Choose APK from Files"))
        assertTrue(activity.contains("model.selectAgain(uri)"))
        assertTrue(activity.contains("model.start(if (pickerPending) null else uri)"))
        assertTrue(model.contains("ApkInstallPolicy.canReselect(state.value.phase == ApkInstallUiState.Phase.ERROR, pendingCleanup)"))
        assertTrue(model.contains("failure is SecurityException"))
        assertTrue(model.contains("app.contentResolver.openInputStream(input)"))
        assertFalse(activity.contains("MANAGE_EXTERNAL_STORAGE"))
    }

    @Test fun nativeInstallerTimeoutRemovesStagedApkAndFencesLateResults() {
        val model = File("src/main/java/dev/n2k02/localadb/ApkInstallViewModel.kt").readText()
        val timeout = model.substringAfter("delay(ApkInstallPolicy.NATIVE_INSTALL_TIMEOUT_MS)")
            .substringBefore("fun permissionRequired()")
        assertTrue(timeout.contains("ApkInstallProvider.cleanup(app, session)"))
        assertTrue(timeout.contains("Outcome.UNVERIFIED"))
        assertTrue(timeout.contains("nativeAttempt = false"))
        assertTrue(model.substringAfter("fun complete(").contains("if (!nativeAttempt || state.value.phase != ApkInstallUiState.Phase.INSTALLING) return"))
    }

    @Test fun apkImportUsesPrivateStorageWithoutBroadStoragePermissions() {
        val manifest = File("src/main/AndroidManifest.xml").readText()
        val provider = File("src/main/java/dev/n2k02/localadb/ApkInstallProvider.kt").readText()
        val activity = File("src/main/java/dev/n2k02/localadb/ApkInstallActivity.kt").readText()
        val model = File("src/main/java/dev/n2k02/localadb/ApkInstallViewModel.kt").readText()
        for (permission in listOf("MANAGE_EXTERNAL_STORAGE", "READ_EXTERNAL_STORAGE", "WRITE_EXTERNAL_STORAGE")) {
            assertFalse(manifest.contains("android.permission." + permission))
        }
        assertTrue(provider.contains("File(context.cacheDir, \"apk_install\")"))
        assertTrue(model.contains("ApkInstallProvider.file(app, session)"))
        assertTrue(model.contains("app.contentResolver.openInputStream(input)"))
        assertTrue(activity.contains("Intent.FLAG_GRANT_READ_URI_PERMISSION"))
        assertFalse(model.contains("getExternalStorage"))
        assertFalse(activity.contains("ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION"))
    }

    @Test fun exportedHandlerFiltersOnlyApkMimeAndContentUris() {
        val xml = File("src/main/AndroidManifest.xml").readText()
        assertTrue(xml.contains("android:name=\".ApkInstallActivity\""))
        assertTrue(xml.contains("application/vnd.android.package-archive"))
        assertTrue(xml.contains("android.intent.action.VIEW"))
        assertTrue(xml.contains("android.intent.action.SEND"))
        assertTrue(xml.contains("android:scheme=\"content\""))
        assertTrue(xml.contains("android:exported=\"false\""))
    }

    @Test fun openWithApkUsesTransparentDialogHostInsteadOfMainAppBackground() {
        val manifest = File("src/main/AndroidManifest.xml").readText()
        val styles = File("src/main/res/values/styles.xml").readText()
        val handler = manifest.substringAfter("<activity android:name=\".ApkInstallActivity\"")
            .substringBefore("</activity>")
        assertTrue(handler.contains("android:theme=\"@style/Theme.LocalAdb.ApkInstaller\""))
        assertTrue(styles.contains("name=\"Theme.LocalAdb.ApkInstaller\""))
        assertTrue(styles.contains("<item name=\"android:windowIsTranslucent\">true</item>"))
        assertTrue(styles.contains("<item name=\"android:windowBackground\">@android:color/transparent</item>"))
        assertTrue(styles.contains("<item name=\"android:backgroundDimEnabled\">false</item>"))
        val activity = File("src/main/java/dev/n2k02/localadb/ApkInstallActivity.kt").readText()
        assertTrue(activity.contains("window?.setDimAmount(0f)"))
        assertTrue(activity.contains("window?.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)"))
        assertFalse(handler.contains("android.intent.category.LAUNCHER"))
    }

    @Test fun externalInstallerIsTaskIsolatedAndClosingNeverOpensHome() {
        val manifest = File("src/main/AndroidManifest.xml").readText()
        val installer = manifest.substringAfter("<activity android:name=\".ApkInstallActivity\"")
            .substringBefore("</activity>")
        assertTrue(installer.contains("android:taskAffinity=\"\""))
        assertTrue(installer.contains("android:documentLaunchMode=\"always\""))
        assertTrue(installer.contains("android:excludeFromRecents=\"true\""))
        val activity = File("src/main/java/dev/n2k02/localadb/ApkInstallActivity.kt").readText()
        assertTrue(activity.contains("val close = { closeInstaller() }"))
        assertTrue(activity.contains("if (isTaskRoot) finishAndRemoveTask() else finish()"))
        assertTrue(activity.contains("model.abandon()"))
        assertFalse(activity.contains("if (model.state.value.phase == ApkInstallUiState.Phase.INSTALLING) return"))
        assertFalse(activity.contains("MainActivity::class.java"))
        assertTrue(activity.contains("ApkInstallPopupPolicy.canOpenInstalledApp("))
        assertTrue(activity.contains("getLaunchIntentForPackage(state.packageName)"))
    }

    @Test fun successfulInstallNeverAutomaticallyLaunchesTarget() {
        val activity = File("src/main/java/dev/n2k02/localadb/ApkInstallActivity.kt").readText()
        val service = File("src/main/java/dev/n2k02/localadb/ApkInstallForegroundService.kt").readText()
        val model = File("src/main/java/dev/n2k02/localadb/ApkInstallViewModel.kt").readText()
        val direct = File("src/main/java/dev/n2k02/localadb/DirectApkInstallService.kt").readText()
        val result = activity.substringAfter("// Dismissal is the primary action.")
            .substringBefore("ApkInstallUiState.Phase.INSTALLING ->")
        assertTrue(result.indexOf("Button(onClick = close") in 0 until result.indexOf("ApkInstallPopupPolicy.canOpenInstalledApp"))
        assertTrue(result.contains("TextButton(onClick = {"))
        assertTrue(result.contains("startActivity(launch)"))
        assertEquals(1, Regex("startActivity\\(launch\\)").findAll(activity).count())
        for (source in listOf(service, model, direct)) {
            assertFalse(source.contains("getLaunchIntentForPackage"))
            assertFalse(source.contains("startActivity("))
            assertFalse(source.contains("am start"))
        }
        assertTrue(service.indexOf("ApkInstallProvider.cleanup(applicationContext, session)") <
            service.lastIndexOf("publishResult(session, ok, completedMessage)"))
    }

    @Test fun popupOutlineUsesSharedThemeAccentAndRoundedSurface() {
        val activity = File("src/main/java/dev/n2k02/localadb/ApkInstallActivity.kt").readText()
        val surface = activity.substringAfter(".widthIn(max = 460.dp)")
            .substringBefore("tonalElevation = 6.dp")
        assertTrue(surface.contains("shape = MaterialTheme.shapes.extraLarge"))
        assertTrue(surface.contains("border = BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.75f))"))
    }

    @Test fun installerKeepsPrimaryActionsOutsideScrollableContent() {
        val activity = File("src/main/java/dev/n2k02/localadb/ApkInstallActivity.kt").readText()
        assertTrue(activity.contains("weight(1f, fill = false)"))
        assertTrue(activity.indexOf(".verticalScroll(rememberScrollState())") <
            activity.indexOf("// Footer is outside the scrolling content."))
        assertTrue(activity.indexOf("// Footer is outside the scrolling content.") <
            activity.indexOf("Button(onClick = ::beginAdbInstall"))
        assertTrue(activity.contains("enabled = !closing.value && shizuku.serviceReady"))
        assertTrue(activity.contains("ApkInstallPopupPolicy.stageLabel("))
        assertTrue(activity.contains("LaunchedEffect(state.activitySteps.lastOrNull())"))
    }

    @Test fun eachApkSessionUsesUniqueConstrainedUri() {
        val provider = File("src/main/java/dev/n2k02/localadb/ApkInstallProvider.kt").readText()
        val vm = File("src/main/java/dev/n2k02/localadb/ApkInstallViewModel.kt").readText()
        assertTrue(provider.contains("validSession(session)"))
        assertTrue(provider.contains("MODE_READ_ONLY"))
        assertTrue(provider.contains("mode != \"r\""))
        assertTrue(provider.contains("uri.pathSegments.size != 1"))
        assertTrue(vm.contains("UUID.randomUUID().toString()"))
        assertTrue(vm.contains("require(!output.exists())"))
        assertTrue(vm.contains("ApkInstallPolicy.MAX_APK_BYTES"))
    }

    @Test fun android17RestorePreventionStopsOnlyBeforeCommit() {
        val direct = File("src/main/java/dev/n2k02/localadb/DirectApkInstallService.kt").readText()
        val caller = File("src/main/java/dev/n2k02/localadb/AndroidAutoPackageInstaller.kt").readText()
        assertTrue(caller.contains("val parsed = validateInstallCompatibility(context, file)"))
        assertTrue(caller.contains("getPackagesForUid(info.uid)?.singleOrNull() == parsed.packageName"))
        assertTrue(direct.contains("Binder.getCallingUid()"))
        assertTrue(direct.contains("DirectInstallRestartPolicy.trustedCaller(callerPackages, callerUid)"))
        assertTrue(direct.contains("DirectInstallRestartPolicy.canStopTarget(target, thirdParty)"))
        assertTrue(direct.contains("listOf(\"--pkg\", target)"))
        val transfer = direct.indexOf("stage(\"pm install-write: completed\")")
        val stop = direct.indexOf("runCommand(DirectInstallRestartPolicy.stopArgs(target)")
        val commit = direct.indexOf("val outcome = runCommand(listOf(\"install-commit\", id))")
        assertTrue(transfer >= 0 && transfer < stop && stop < commit)
    }

    @Test fun directInstallUsesGeneratedAidlAndShellSessions() {
        val activity = File("src/main/java/dev/n2k02/localadb/ApkInstallActivity.kt").readText()
        val model = File("src/main/java/dev/n2k02/localadb/ApkInstallViewModel.kt").readText()
        val helper = File("src/main/java/dev/n2k02/localadb/DirectApkInstallService.kt").readText()
        val caller = File("src/main/java/dev/n2k02/localadb/AndroidAutoPackageInstaller.kt").readText()
        val aidl = File("src/main/aidl/dev/n2k02/localadb/IDirectApkInstallService.aidl").readText()
        assertTrue(activity.contains("::beginAdbInstall"))
        assertTrue(activity.contains("Native install"))
        assertTrue(model.contains("Shizuku.getUid() == Process.SHELL_UID"))
        assertTrue(caller.contains("IDirectApkInstallService.Stub.asInterface"))
        assertTrue(caller.contains("installer.installApk(fd, file.length(), requestedInstaller.orEmpty(),"))
        assertTrue(caller.contains("parsed.packageName, stopBeforeCommit, callback)"))
        assertTrue(caller.contains("installer.serviceUid == Process.SHELL_UID"))
        assertTrue(helper.contains("IDirectApkInstallService.Stub()"))
        assertTrue(helper.contains("Process.myUid() == Process.SHELL_UID"))
        assertTrue(helper.contains("DirectInstallAttribution.sessionCreateArgs("))
        val policy = File("src/main/java/dev/n2k02/localadb/DirectInstallAttribution.kt").readText()
        assertTrue(policy.contains("install-create"))
        assertTrue(helper.contains("install-write"))
        assertTrue(helper.contains("install-commit"))
        assertTrue(helper.contains("install-abandon"))
        assertTrue(aidl.contains("ParcelFileDescriptor"))
        assertFalse(caller.substringAfter("internal suspend fun installDirect(")
            .substringBefore("internal suspend fun startWithLocalHelper(").contains("transact("))
        val oldHelper = File("src/main/java/dev/n2k02/localadb/LocalHelperService.kt").readText()
        assertFalse(oldHelper.contains("INSTALL_APK_DIRECT"))
    }

    @Test fun directInstallReusesExistingShizukuInstallerSafetyChecks() {
        val existing = File("src/main/java/dev/n2k02/localadb/AndroidAutoPackageInstaller.kt").readText()
        val viewModel = File("src/main/java/dev/n2k02/localadb/ApkInstallViewModel.kt").readText()
        assertTrue(existing.contains("fun validateInstallCompatibility("))
        assertTrue(existing.contains("compatibleSigner(parsed, old)"))
        assertTrue(existing.contains("check(newCode >= oldCode)"))
        assertTrue(File("src/main/java/dev/n2k02/localadb/ApkInstallForegroundService.kt").readText().contains("AndroidAutoPackageInstaller.validateInstallCompatibility(applicationContext, file)"))
        val service = File("src/main/java/dev/n2k02/localadb/ApkInstallForegroundService.kt").readText()
        assertTrue(service.indexOf("validateInstallCompatibility(applicationContext, file)") <
            service.indexOf("AndroidAutoPackageInstaller.installDirect(applicationContext, file)"))
    }

    @Test fun optionalPlayRecordModeIsSharedAndAlwaysReadBack() {
        val direct = File("src/main/java/dev/n2k02/localadb/DirectApkInstallService.kt").readText()
        val caller = File("src/main/java/dev/n2k02/localadb/AndroidAutoPackageInstaller.kt").readText()
        val model = File("src/main/java/dev/n2k02/localadb/ApkInstallViewModel.kt").readText()
        val ui = File("src/main/java/dev/n2k02/localadb/ApkInstallActivity.kt").readText()
        val aidl = File("src/main/aidl/dev/n2k02/localadb/IDirectApkInstallService.aidl").readText()
        assertTrue(direct.contains("DirectInstallAttribution.sessionCreateArgs("))
        assertTrue(caller.contains("DirectInstallAttribution.requestedInstaller(context)"))
        assertTrue(caller.contains("DirectInstallAttribution.readBack(app, selected.packageName)"))
        assertTrue(caller.contains("attributionStatus = verdict"))
        assertTrue(File("src/main/java/dev/n2k02/localadb/ApkInstallForegroundService.kt").readText().contains("DirectInstallAttribution.readBack(applicationContext, pkg)"))
        assertFalse(ui.contains("Google Play as installer of record"))
        assertFalse(ui.contains("DirectInstallAttribution.setEnabled("))
        assertTrue(File("src/main/java/dev/n2k02/localadb/DirectInstallAttribution.kt").readText().contains("fun enabled(context: Context): Boolean = playInstalled(context)"))
        assertTrue(ui.contains("Live activity"))
        assertTrue(aidl.contains("String installerPackageName"))
        assertTrue(ui.contains("Native install"))
        assertTrue(caller.contains("internal suspend fun startWithLocalHelper("))
    }

    @Test fun versionComparisonDisplaysCurrentAndTargetWithSafeFallbacks() {
        val ui = File("src/main/java/dev/n2k02/localadb/ApkInstallActivity.kt").readText()
        val model = File("src/main/java/dev/n2k02/localadb/ApkInstallViewModel.kt").readText()
        assertTrue(ui.contains("Installed: "))
        assertTrue(ui.contains("APK: "))
        assertTrue(ui.contains("New installation"))
        assertTrue(ui.contains("Current version unavailable"))
        assertTrue(ui.contains("Reinstall / same version code"))
        assertTrue(ui.contains("Downgrade"))
        assertTrue(ui.contains("Update"))
        assertTrue(ui.contains("state.targetVersionCode > state.installedVersionCode"))
        assertTrue(ui.contains("state.targetVersionCode < state.installedVersionCode"))
        assertTrue(model.contains("catch (_: PackageManager.NameNotFoundException)"))
        assertTrue(model.contains("installedVersion = old?.versionName"))
        assertTrue(model.contains("installedVersionCode = priorVersion"))
        assertTrue(model.contains("targetVersionCode = versionCode(info)"))
    }

    @Test fun composeDialogAndRealActivityResultAreUsed() {
        val code = File("src/main/java/dev/n2k02/localadb/ApkInstallActivity.kt").readText()
        assertTrue(code.contains("N2K02Theme"))
        assertTrue(code.contains("Dialog("))
        assertTrue(code.contains("usePlatformDefaultWidth = false"))
        assertTrue(code.contains("Text(\"Install with Shizuku\")"))
        assertTrue(code.contains("MaterialTheme.shapes.extraLarge"))
        assertTrue(code.contains("ActivityResultContracts.StartActivityForResult()"))
        assertTrue(code.contains("model.complete("))
        assertTrue(code.contains("::beginAdbInstall"))
        assertTrue(code.contains("MaterialTheme.colorScheme.errorContainer"))
        assertTrue(code.contains("state.isError"))
        assertTrue(code.contains("state.size / 1048576.0"))
        assertTrue(code.contains("getPackageArchiveInfo(archive.absolutePath, 0)"))
        assertTrue(code.contains("packageManager.getApplicationIcon(info)"))
        assertTrue(code.contains("contentDescription = \"Application icon\""))
        assertFalse(code.contains("Switch(checked = playRecord"))
        assertFalse(code.contains("Install directly with ADB, or use Native install"))
        assertFalse(code.contains("android.app.AlertDialog"))
    }

    @Test fun installerShowsRealStagesInsteadOfResultCard() {
        val activity = File("src/main/java/dev/n2k02/localadb/ApkInstallActivity.kt").readText()
        val model = File("src/main/java/dev/n2k02/localadb/ApkInstallViewModel.kt").readText()
        val service = File("src/main/java/dev/n2k02/localadb/ApkInstallForegroundService.kt").readText()
        assertTrue(activity.contains("Live activity"))
        assertTrue(activity.contains("state.activitySteps.forEach"))
        assertFalse(activity.contains("InstallerOutcomeBadge("))
        assertFalse(activity.contains("state.sourceDetails.isNotBlank()"))
        assertTrue(activity.contains("model.installing(native = true)"))
        assertTrue(model.contains("Native package installation verified"))
        assertTrue(model.contains("Opening Android package installer"))
        assertTrue(activity.contains("if (closing.value) return"))
        assertTrue(activity.contains("Closing…"))
        assertTrue(activity.contains("withContext(Dispatchers.IO) { model.abandon() }"))
        assertTrue(model.contains("|| pendingCleanup) return"))
        assertTrue(model.contains("fun appendInstallStage("))
        assertTrue(model.contains("fun directInstallResult("))
        assertTrue(service.contains("AndroidAutoPackageInstaller.installDirect(applicationContext, file) { step ->"))
        assertTrue(service.contains("Verifying installed package version"))
        val helper = File("src/main/java/dev/n2k02/localadb/DirectApkInstallService.kt").readText()
        val caller = File("src/main/java/dev/n2k02/localadb/AndroidAutoPackageInstaller.kt").readText()
        val aidl = File("src/main/aidl/dev/n2k02/localadb/IDirectApkInstallService.aidl").readText()
        assertTrue(aidl.contains("IInstallProgressCallback callback"))
        assertTrue(caller.contains("IInstallProgressCallback.Stub()"))
        assertTrue(helper.contains("pm install-create: starting"))
        assertTrue(helper.contains("pm install-write: completed"))
        assertTrue(helper.contains("pm install-commit: completed"))
        assertTrue(helper.contains("pm install-write: 0% transferred"))
        assertTrue(helper.contains("pm install-write: 100% transferred"))
        assertFalse(helper.contains("percent / 10"))
        assertFalse(helper.contains("lastProgress"))
        assertTrue(activity.contains("state.message.isNotBlank()"))
    }

    @Test fun showMoreExpandsInsideDialogWithoutClosingAndResultHasOwnLayout() {
        val activity = File("src/main/java/dev/n2k02/localadb/ApkInstallActivity.kt").readText()
        assertTrue(activity.contains("showMore = !showMore"))
        assertTrue(activity.contains("Show more"))
        assertTrue(activity.contains("Show less"))
        assertTrue(activity.contains("state.phase == ApkInstallUiState.Phase.RESULT && showMore"))
        assertTrue(activity.contains("Successfully installed"))
        assertTrue(activity.contains("Open app"))
        assertTrue(activity.contains("Done"))
        assertTrue(activity.contains("Intent.FLAG_ACTIVITY_NEW_TASK"))
        assertTrue(activity.contains("Finalizing package installation"))
        assertTrue(activity.contains("dismissOnClickOutside = false"))
        assertTrue(activity.contains("dismissOnBackPress = true"))
        assertTrue(activity.contains("if (showMore) {"))
        assertTrue(activity.contains("showMore = false"))
        assertTrue(activity.contains("APK popup: Back collapsed details"))
        assertFalse(activity.contains("onDismissRequest = { if (!working"))
    }

    @Test fun installationTimelineRetainsAndScrollsThroughEarlierSteps() {
        val ui = File("src/main/java/dev/n2k02/localadb/ApkInstallActivity.kt").readText()
        val model = File("src/main/java/dev/n2k02/localadb/ApkInstallViewModel.kt").readText()
        assertTrue(ui.contains("val logScrollState = rememberScrollState()"))
        assertTrue(ui.contains(".heightIn(max = 240.dp)"))
        assertTrue(ui.contains(".verticalScroll(logScrollState)"))
        assertTrue(ui.contains("state.activitySteps.forEach"))
        assertTrue(ui.contains("logScrollState.animateScrollTo(logScrollState.maxValue)"))
        assertTrue(model.contains(".takeLast(250)"))
        assertFalse(model.contains(".takeLast(8)"))
    }

    @Test fun backgroundCloseActionUsesMaterialTonalButton() {
        val ui = File("src/main/java/dev/n2k02/localadb/ApkInstallActivity.kt").readText()
        val action = ui.substringAfter("ApkInstallUiState.Phase.INSTALLING ->\n")
            .substringBefore("else -> Unit")
        assertTrue(action.contains("FilledTonalButton("))
        assertTrue(action.contains("enabled = !closing.value"))
        assertTrue(action.contains("Modifier.fillMaxWidth().heightIn(min = 52.dp)"))
        assertTrue(action.contains("Close · continue in background"))
        assertFalse(action.contains("TextButton(onClick = close)"))
    }

    @Test fun modernTimelineShowsTimestampedRealProgress() {
        val activity = File("src/main/java/dev/n2k02/localadb/ApkInstallActivity.kt").readText()
        val model = File("src/main/java/dev/n2k02/localadb/ApkInstallViewModel.kt").readText()
        assertTrue(activity.contains("HorizontalDivider("))
        assertTrue(activity.contains("LinearProgressIndicator("))
        assertTrue(activity.contains("transferPercent.coerceIn(0, 100) / 100f"))
        assertTrue(activity.contains("package commit is separate"))
        assertTrue(activity.contains("Icons.Rounded.CheckCircle"))
        assertTrue(activity.contains("Icons.Rounded.HourglassTop"))
        assertTrue(activity.contains("timestamp"))
        assertTrue(model.contains("SimpleDateFormat("))
        assertTrue(model.contains("fun appendInstallStage("))
        assertTrue(model.contains("timedStep(stage)"))
    }

    @Test fun notificationUsesTransparentMonochromeSmallIcon() {
        val icon = File("src/main/res/drawable/ic_localadb_notification.xml").readText()
        val service = File("src/main/java/dev/n2k02/localadb/ApkInstallForegroundService.kt").readText()
        assertTrue(icon.contains("android:viewportWidth=\"24\""))
        assertTrue(icon.contains("android:fillColor=\"#FFFFFFFF\""))
        assertFalse(icon.contains("M0,0h24v24"))
        assertTrue(service.contains("setSmallIcon(R.drawable.ic_localadb_notification)"))
        assertFalse(service.contains("setSmallIcon(R.drawable.ic_localadb)"))
    }

    @Test fun foregroundNotificationTracksEachLiveInstallStageAfterPopupCloses() {
        val service = File("src/main/java/dev/n2k02/localadb/ApkInstallForegroundService.kt").readText()
        val activity = File("src/main/java/dev/n2k02/localadb/ApkInstallActivity.kt").readText()
        assertTrue(service.contains("notifications.notify(ACTIVE_ID, notification("))
        assertTrue(service.contains("\"Installing \$activeInstallLabel\", stage, true"))
        assertTrue(service.contains("activeInstallLabel = label"))
        assertTrue(service.contains("reportStage(session, step)"))
        assertTrue(service.contains("reportStage(session, \"Verifying installed package version\")"))
        assertTrue(service.contains("setOnlyAlertOnce(ongoing)"))
        assertTrue(service.contains("setOngoing(ongoing)"))
        assertTrue(service.contains("stopForeground(STOP_FOREGROUND_REMOVE)"))
        assertTrue(service.contains("RESULT_ID, notification("))
        assertTrue(activity.contains("Close · continue in background"))
    }

    @Test fun blockedNotificationStateIsExplainedAndLogged() {
        val activity = File("src/main/java/dev/n2k02/localadb/ApkInstallActivity.kt").readText()
        val service = File("src/main/java/dev/n2k02/localadb/ApkInstallForegroundService.kt").readText()
        assertTrue(activity.contains("notificationProblem()"))
        assertTrue(activity.contains("Settings.ACTION_APP_NOTIFICATION_SETTINGS"))
        assertTrue(activity.contains("Notification settings"))
        assertTrue(activity.contains("POST_NOTIFICATIONS"))
        assertTrue(service.contains("fun notificationAvailability()"))
        assertTrue(service.contains("areNotificationsEnabled()"))
        assertTrue(service.contains("IMPORTANCE_NONE"))
        assertTrue(service.contains("APK notification: foreground start"))
        assertTrue(service.contains("APK notification: completion"))
    }

    @Test fun foregroundInstallNotificationsAndBackgroundDismissal() {
        val manifest = File("src/main/AndroidManifest.xml").readText()
        val service = File("src/main/java/dev/n2k02/localadb/ApkInstallForegroundService.kt").readText()
        val activity = File("src/main/java/dev/n2k02/localadb/ApkInstallActivity.kt").readText()
        val vm = File("src/main/java/dev/n2k02/localadb/ApkInstallViewModel.kt").readText()
        assertTrue(manifest.contains("android.permission.POST_NOTIFICATIONS"))
        assertTrue(manifest.contains("android.permission.FOREGROUND_SERVICE_DATA_SYNC"))
        assertTrue(manifest.contains("android:foregroundServiceType=\"dataSync\""))
        assertTrue(service.contains("startForeground(ACTIVE_ID"))
        assertTrue(service.contains("setProgress(if (ongoing) 0 else 0, 0, ongoing)"))
        assertTrue(service.contains("APK installed"))
        assertTrue(service.contains("APK installation failed"))
        assertTrue(service.contains("ApkInstallPolicy.verifiedTarget"))
        assertTrue(service.contains("stopForeground(STOP_FOREGROUND_REMOVE)"))
        assertTrue(activity.contains("Close · continue in background"))
        assertTrue(activity.contains("ActivityResultContracts.RequestPermission()"))
        assertTrue(activity.contains("installResultReceiver"))
        assertTrue(vm.contains("app.startForegroundService(request)"))
        assertTrue(vm.contains("fun directInstallResult("))
    }

    @Test fun lifecycleStateRetainedUntilInstallerResult() {
        val code = File("src/main/java/dev/n2k02/localadb/ApkInstallViewModel.kt").readText()
        assertTrue(code.contains("AndroidViewModel"))
        assertTrue(code.contains("if (started) return"))
        assertTrue(code.contains("Phase.INSTALLING"))
        assertTrue(code.contains("Phase.RESULT"))
        assertTrue(code.contains("override fun onCleared()"))
    }

    @Test fun installedVersionIsVerifiedBeforeReportingAdbSuccess() {
        val code = File("src/main/java/dev/n2k02/localadb/ApkInstallViewModel.kt").readText()
        assertTrue(code.contains("fun installed(): Boolean"))
        assertTrue(code.contains("ApkInstallPolicy.verifiedTarget"))
        assertTrue(code.contains("app.revokeUriPermission(stagedUri()"))
    }
}
