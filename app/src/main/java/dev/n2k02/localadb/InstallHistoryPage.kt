package dev.n2k02.localadb

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.text.DateFormat
import java.util.Date

internal fun installationHistoryTone(status: String): DashboardTone = when (status) {
    "Installed" -> DashboardTone.GOOD
    "Failed" -> DashboardTone.ERROR
    "Cancelled" -> DashboardTone.NEUTRAL
    else -> DashboardTone.WARN
}

internal fun installationHistoryVersion(name: String, code: Long?): String =
    listOfNotNull(name.takeIf { it.isNotBlank() }, code?.let { "($it)" })
        .joinToString(" ").ifBlank { "Unknown / not installed" }

@Composable
internal fun InstallHistoryPage(modifier: Modifier = Modifier) {
    val c = LocalContext.current.applicationContext
    val revision by InstallHistory.revision.collectAsState()
    val records by produceState(emptyList<JSONObject>(), revision) {
        while (true) {
            value = withContext(Dispatchers.IO) { runCatching { InstallHistory.read(c) }.getOrDefault(emptyList()) }
            delay(60_000)
        }
    }
    var query by rememberSaveable { mutableStateOf("") }
    var deleteTarget by rememberSaveable { mutableStateOf<String?>(null) }
    var deleting by remember { mutableStateOf(false) }
    var feedback by rememberSaveable { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val homeState by AndroidAutoPackageInstaller.state.collectAsState()

    deleteTarget?.let { target ->
        val all = target == "*"
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text(if (all) "Clear installation history?" else "Delete installation?") },
            text = { Text("Remove " + (if (all) "all completed and abandoned records" else "this record") +
                " and their temporary APK files." +
                (if (all) " Abandoned installer files are also cleaned up." else "") +
                " Active installations, installed apps and original APKs are kept.") },
            confirmButton = {
                TextButton(onClick = {
                    deleteTarget = null
                    deleting = true
                    feedback = ""
                    scope.launch {
                        try {
                            val homeBusy = AndroidAutoPackageInstaller.state.value.let { it.busy || it.pending }
                            val result = withContext(Dispatchers.IO) {
                                InstallHistory.delete(c, if (all) null else target, homeBusy)
                            }
                            val selectionCleaned = !all || AndroidAutoPackageInstaller.cleanupUnusedSelection(c)
                            feedback = buildString {
                                append("${result.removed} records removed")
                                if (result.abandonedFiles > 0) append(" · ${result.abandonedFiles} abandoned files removed")
                                if (result.retained > 0) append(" · ${result.retained} active or pending kept")
                                val failed = result.cleanupFailures + if (selectionCleaned) 0 else 1
                                if (failed > 0) append(" · $failed cleanup failures; retry")
                            }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            feedback = "Could not clear history or temporary APK files. Retry."
                        } finally {
                            deleting = false
                        }
                    }
                }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { deleteTarget = null }) { Text("Cancel") } }
        )
    }
    val filtered = remember(records, query) {
        records.filter { it.optString("name").contains(query, true) || it.optString("package").contains(query, true) }
    }
    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        item {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Last 3 days", style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold)
                    Text("Stored on device · deleted after 72 hours",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Text("${records.size} attempts", style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                IconButton(enabled = !deleting, onClick = { deleteTarget = "*" }) {
                    Icon(Icons.Rounded.DeleteSweep, "Delete all installation records and temporary APKs",
                        tint = if (deleting) MaterialTheme.colorScheme.onSurfaceVariant
                            else MaterialTheme.colorScheme.error)
                }
            }
        }
        if (deleting || feedback.isNotBlank()) item {
            Text(if (deleting) "Cleaning up…" else feedback, Modifier.padding(horizontal = 4.dp),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (records.isNotEmpty()) item {
            OutlinedTextField(
                value = query, onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth(), singleLine = true,
                shape = MaterialTheme.shapes.large,
                placeholder = { Text("Find an app") },
                leadingIcon = { Icon(Icons.Rounded.Search, null) },
                trailingIcon = {
                    if (query.isNotEmpty()) IconButton(onClick = { query = "" }) {
                        Icon(Icons.Rounded.Close, "Clear search")
                    }
                }
            )
        }
        if (filtered.isEmpty()) item {
            Text(if (records.isEmpty()) "No recorded installations yet" else "No matching applications",
                Modifier.padding(horizontal = 4.dp, vertical = 20.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        items(filtered, key = { it.optString("id") }) { entry ->
            val id = entry.optString("id")
            val active = ApkInstallProvider.isSessionInUse(id) ||
                (entry.optString("method").startsWith("Home ·") && (homeState.busy || homeState.pending))
            val canDelete = ApkInstallPolicy.validSession(id) && ApkInstallPolicy.canDeleteHistory(
                entry.has("finished"), entry.optLong("started"), System.currentTimeMillis(), active)
            InstallationHistoryRow(entry, canDelete && !deleting) { deleteTarget = id }
        }
    }
}

@Composable
private fun InstallationHistoryRow(entry: JSONObject, canDelete: Boolean, onDelete: () -> Unit) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val status = entry.optString("status").ifBlank { "Not verified" }
    val tone = installationHistoryTone(status)
    val name = entry.optString("name").ifBlank { entry.optString("package") }
    val timestamp = entry.optLong("finished", entry.optLong("started"))
    val date = remember(timestamp) { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(timestamp)) }
    val previous = installationHistoryVersion(entry.optString("previous"),
        if (entry.isNull("previous_code")) null else entry.optLong("previous_code"))
    val target = installationHistoryVersion(entry.optString("target"),
        if (entry.isNull("target_code")) null else entry.optLong("target_code"))
    val targetLabel = if (status == "Installed") "Installed" else "Target"
    val method = entry.optString("method")
    val icon = when (tone) {
        DashboardTone.GOOD -> Icons.Rounded.CheckCircle
        DashboardTone.ERROR -> Icons.Rounded.ErrorOutline
        DashboardTone.NEUTRAL -> Icons.Rounded.Info
        else -> Icons.Rounded.Schedule
    }
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Column {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Row(
                modifier = Modifier.weight(1f)
                    .clickable(role = Role.Button, onClickLabel = if (expanded) "Hide installation details" else "Show installation details") {
                        expanded = !expanded
                    }
                    .semantics { stateDescription = if (expanded) "Expanded" else "Collapsed" }
                    .heightIn(min = 48.dp)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(shape = MaterialTheme.shapes.medium, color = tone.uiAccent.copy(alpha = 0.12f),
                    modifier = Modifier.size(36.dp)) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(icon, null, tint = tone.uiAccent, modifier = Modifier.size(20.dp))
                    }
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold,
                        maxLines = if (expanded) Int.MAX_VALUE else 2, overflow = TextOverflow.Ellipsis)
                    Text(status, style = MaterialTheme.typography.labelMedium, color = tone.uiAccent)
                    Text(listOf(method, date).filter { it.isNotBlank() }.joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                Icon(if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    contentDescription = null, modifier = Modifier.size(20.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
                IconButton(enabled = canDelete, onClick = onDelete) {
                    Icon(Icons.Rounded.DeleteOutline, "Delete $name installation record",
                        tint = if (canDelete) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (expanded) {
                HorizontalDivider(Modifier.padding(horizontal = 12.dp), color = MaterialTheme.colorScheme.outlineVariant)
                SelectionContainer {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        InstallationHistoryDetail("Package", entry.optString("package"))
                        InstallationHistoryDetail("Previous", previous)
                        InstallationHistoryDetail(targetLabel, target)
                        InstallationHistoryDetail("Method", method)
                        InstallationHistoryDetail("Date", remember(timestamp) {
                            DateFormat.getDateTimeInstance().format(Date(timestamp))
                        })
                        if (entry.optString("apk").isNotBlank()) InstallationHistoryDetail("APK", entry.optString("apk"))
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Text("Installation details", style = MaterialTheme.typography.labelLarge)
                        Text(entry.optString("details", "No verified terminal result was recorded."),
                            style = MaterialTheme.typography.bodySmall)
                        val stages = entry.optJSONArray("stages")
                        if (stages != null && stages.length() > 0) {
                            Text("Activity", style = MaterialTheme.typography.labelLarge)
                            for (i in 0 until stages.length()) Text(stages.optString(i),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun InstallationHistoryDetail(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.Top) {
        Text(label, modifier = Modifier.width(76.dp), style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value.ifBlank { "Unknown" }, modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodySmall)
    }
}
