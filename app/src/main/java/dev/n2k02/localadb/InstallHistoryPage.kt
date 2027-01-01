package dev.n2k02.localadb

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.text.DateFormat
import java.util.Date

@Composable
internal fun InstallHistoryPage(modifier: Modifier = Modifier) {
    val c = LocalContext.current.applicationContext
    val revision by InstallHistory.revision.collectAsState()
    val records by produceState(emptyList<JSONObject>(), revision) {
        while (true) { value = withContext(Dispatchers.IO) { runCatching { InstallHistory.read(c) }.getOrDefault(emptyList()) }; delay(60_000) }
    }
    var query by rememberSaveable { mutableStateOf("") }
    val filtered = records.filter { it.optString("name").contains(query, true) || it.optString("package").contains(query, true) }
    LazyColumn(modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Text("Last 3 days · ${records.size} attempts", style = MaterialTheme.typography.titleMedium)
            Text("Automatically deleted after 72 hours. Stored only on this device.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (records.isNotEmpty()) item {
            OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), singleLine = true,
                placeholder = { Text("Find an app") }, leadingIcon = { Icon(Icons.Rounded.Search, null) })
        }
        if (filtered.isEmpty()) item { Text(if (records.isEmpty()) "No recorded installations yet" else "No matching applications", Modifier.padding(vertical = 24.dp)) }
        items(filtered, key = { it.optString("id") }) { entry ->
            var expanded by rememberSaveable { mutableStateOf(false) }
            Card {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(entry.optString("name").ifBlank { entry.optString("package") }, style = MaterialTheme.typography.titleLarge)
                    Text(entry.optString("package"), style = MaterialTheme.typography.bodySmall)
                    Text(entry.optString("status"), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                    fun version(name: String, code: String): String = listOfNotNull(entry.optString(name).takeIf { it.isNotBlank() },
                        if (entry.isNull(code)) null else "(${entry.optLong(code)})").joinToString(" ").ifBlank { "Unknown / not installed" }
                    Text("Previous: " + version("previous", "previous_code"))
                    Text((if (entry.optString("status") == "Installed") "Installed: " else "Target: ") + version("target", "target_code"))
                    Text(DateFormat.getDateTimeInstance().format(Date(entry.optLong("finished", entry.optLong("started")))), style = MaterialTheme.typography.bodySmall)
                    Text(entry.optString("method"), style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = { expanded = !expanded }, modifier = Modifier.fillMaxWidth()) {
                        Text("Installation details", Modifier.weight(1f))
                        Icon(if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null)
                    }
                    if (expanded) {
                        if (entry.optString("apk").isNotBlank()) Text("APK: " + entry.optString("apk"))
                        Text(entry.optString("details", "No verified terminal result was recorded."))
                        val stages = entry.optJSONArray("stages")
                        if (stages != null) for (i in 0 until stages.length()) Text(stages.optString(i), style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}
