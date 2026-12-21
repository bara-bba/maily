package app.swipemail.ui

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.swipemail.sync.Notifier

@Composable
fun SettingsScreen(vm: MailViewModel, onBack: () -> Unit, onImport: () -> Unit = {}) {
    val n = LocalNeutrals.current
    val s by vm.settings.collectAsStateWithLifecycle()
    val ctx = LocalContext.current
    val askPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        vm.updateSettings { it.copy(notifications = granted) }
    }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back") }
            Text("Settings", style = MaterialTheme.typography.titleLarge)
        }
        HorizontalDivider(color = n.divider)
        Column(Modifier.verticalScroll(rememberScrollState())) {
            ToggleRow(
                "New mail notifications",
                "Checks your inboxes in the background, even when Maily is closed.",
                s.notifications,
            ) { on ->
                if (on && Build.VERSION.SDK_INT >= 33 && !Notifier.canNotify(ctx)) {
                    askPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                } else {
                    vm.updateSettings { it.copy(notifications = on) }
                }
            }
            if (s.notifications) {
                Column(Modifier.padding(horizontal = 20.dp, vertical = 4.dp)) {
                    Text("Check every", style = MaterialTheme.typography.bodyMedium, color = n.secondary)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
                        listOf(15, 30, 60).forEach { m ->
                            FilterChip(
                                selected = s.checkMinutes == m,
                                onClick = { vm.updateSettings { it.copy(checkMinutes = m) } },
                                label = { Text(if (m < 60) "$m min" else "1 hour") },
                                shape = RoundedCornerShape(6.dp),
                            )
                        }
                    }
                    Text(
                        "Android may delay checks to save battery. 15 minutes is the shortest interval it allows.",
                        style = MaterialTheme.typography.labelMedium, color = n.tertiary, modifier = Modifier.padding(top = 6.dp),
                    )
                    TextButton(onClick = { vm.checkNow() }, modifier = Modifier.padding(top = 4.dp)) { Text("Check now") }
                }
            }
            HorizontalDivider(color = n.divider)
            ToggleRow(
                "Group into conversations",
                "Show replies together in one thread, like Gmail.",
                s.conversations,
            ) { on -> vm.updateSettings { it.copy(conversations = on) } }
            HorizontalDivider(color = n.divider)
            ImportEmlRow(vm, onImport)
            HorizontalDivider(color = n.divider)
            ArchiveSection(vm)
            HorizontalDivider(color = n.divider)
            SyncStatus(vm)
            HorizontalDivider(color = n.divider)
            ConnectionTest(vm)
            HorizontalDivider(color = n.divider)
            val version = runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull()
            Text("Maily ${version ?: ""}", style = MaterialTheme.typography.labelMedium, color = n.tertiary,
                modifier = Modifier.padding(20.dp))
        }
    }
}

@Composable
private fun ToggleRow(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    val n = LocalNeutrals.current
    Row(
        Modifier.fillMaxWidth().clickable { onChange(!checked) }.padding(horizontal = 20.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = n.secondary)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun ConnectionTest(vm: MailViewModel) {
    val n = LocalNeutrals.current
    val accounts by vm.accounts.collectAsStateWithLifecycle()
    var running by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<String?>(null) }
    var report by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<String?>(null) }
    Column(Modifier.padding(horizontal = 20.dp, vertical = 14.dp)) {
        Text("Connection test", style = MaterialTheme.typography.titleMedium)
        Text("Checks every address of your mail servers and the login. Use it when Maily can't reach the server.",
            style = MaterialTheme.typography.bodyMedium, color = n.secondary)
        accounts.forEach { a ->
            TextButton(
                enabled = running == null,
                onClick = {
                    running = a.id
                    vm.diagnose(a.id) { r -> report = "${a.email}\n\n$r"; running = null }
                },
            ) { Text(if (running == a.id) "Testing ${a.email}…" else "Test ${a.email}") }
        }
    }
    report?.let { r ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { report = null },
            title = { Text("Connection test") },
            text = {
                androidx.compose.foundation.text.selection.SelectionContainer {
                    Text(r, style = MaterialTheme.typography.bodyMedium.copy(fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace))
                }
            },
            confirmButton = { TextButton(onClick = { report = null }) { Text("OK") } },
        )
    }
}

@Composable
private fun SyncStatus(vm: MailViewModel) {
    val n = LocalNeutrals.current
    val pending by vm.pendingCount.collectAsStateWithLifecycle()
    val error by vm.syncError.collectAsStateWithLifecycle()
    Column(Modifier.padding(horizontal = 20.dp, vertical = 14.dp)) {
        Text("Sync", style = MaterialTheme.typography.titleMedium)
        Text(
            if (pending == 0) "All changes are on the server."
            else "$pending change${if (pending == 1) "" else "s"} (delete, move, read, star) saved on the phone, waiting to sync.",
            style = MaterialTheme.typography.bodyMedium, color = n.secondary,
        )
        error?.let {
            androidx.compose.foundation.text.selection.SelectionContainer {
                Text("Last error: $it", style = MaterialTheme.typography.labelMedium, color = DangerRed,
                    modifier = Modifier.padding(top = 4.dp))
            }
        }
        TextButton(onClick = { vm.syncNow() }) { Text("Sync now") }
    }
}

@Composable
private fun ArchiveSection(vm: MailViewModel) {
    val n = LocalNeutrals.current
    val s by vm.settings.collectAsStateWithLifecycle()
    var stats by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<app.swipemail.mail.ArchiveStats?>(null) }
    var confirmDelete by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    // Refresh progress every few seconds while this screen is open.
    androidx.compose.runtime.LaunchedEffect(Unit) {
        while (true) {
            stats = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { vm.archiveStats() }
            kotlinx.coroutines.delay(3_000)
        }
    }
    Column(Modifier.padding(horizontal = 20.dp, vertical = 14.dp)) {
        Text("Offline archive", style = MaterialTheme.typography.titleMedium)
        Text(
            "A copy of every email's sender, subject and text on the phone, so search is instant and works offline. " +
                "Images and attachments are not included. Downloads on Wi-Fi while charging.",
            style = MaterialTheme.typography.bodyMedium, color = n.secondary,
        )
        stats?.let { st ->
            val total = maxOf(st.serverTotal, st.headers)
            val mb = st.bytes / (1024 * 1024)
            Text(
                when {
                    !s.archive -> "Off"
                    total == 0 -> "Waiting for Wi-Fi + charger to start…"
                    st.withText >= total -> "Complete: ${"%,d".format(total)} emails · $mb MB"
                    else -> "${"%,d".format(st.withText)} of ${"%,d".format(total)} emails downloaded · $mb MB"
                },
                style = MaterialTheme.typography.labelMedium, color = n.tertiary, modifier = Modifier.padding(top = 6.dp),
            )
            if (s.archive && total > 0 && st.withText < total) {
                androidx.compose.material3.LinearProgressIndicator(
                    progress = { st.withText.toFloat() / total },
                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                )
            }
        }
        Row {
            TextButton(onClick = { vm.archiveDownloadNow() }) { Text("Download now") }
            if (s.archive) TextButton(onClick = { confirmDelete = true }) { Text("Delete archive", color = DangerRed) }
        }
        Text("\"Download now\" also uses mobile data and doesn't need a charger.",
            style = MaterialTheme.typography.labelMedium, color = n.tertiary)
    }
    if (confirmDelete) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete the offline archive?") },
            text = { Text("Frees the space on the phone and stops archiving. Your emails stay on the server; search falls back to Gmail.") },
            confirmButton = { TextButton(onClick = { vm.archiveDelete(); confirmDelete = false }) { Text("Delete", color = DangerRed) } },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun ImportEmlRow(vm: MailViewModel, onImport: () -> Unit) {
    val n = LocalNeutrals.current
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) { vm.prepareImport(uris); onImport() }
    }
    Column(Modifier.fillMaxWidth().clickable { pick.launch(arrayOf("message/rfc822", "application/octet-stream", "*/*")) }
        .padding(horizontal = 20.dp, vertical = 14.dp)) {
        Text("Import .eml files", style = MaterialTheme.typography.titleMedium)
        Text("Upload saved emails into one of your folders. You can also open or share .eml files with Maily.",
            style = MaterialTheme.typography.bodyMedium, color = n.secondary)
    }
}
