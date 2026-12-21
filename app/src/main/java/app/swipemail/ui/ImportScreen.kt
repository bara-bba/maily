package app.swipemail.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.swipemail.mail.FolderRole

/** Shows the .eml files to import, lets you pick account + folder, then uploads them. */
@Composable
fun ImportScreen(vm: MailViewModel, onBack: () -> Unit) {
    val n = LocalNeutrals.current
    val queue by vm.importQueue.collectAsStateWithLifecycle()
    val importing by vm.importing.collectAsStateWithLifecycle()
    val accounts by vm.accounts.collectAsStateWithLifecycle()
    val folders by vm.folders.collectAsStateWithLifecycle()
    var accountId by remember { mutableStateOf(accounts.firstOrNull()?.id) }
    var folder by remember { mutableStateOf("INBOX") }
    LaunchedEffect(accountId) { accountId?.let { vm.loadFolders(it, quiet = true) }; folder = "INBOX" }
    val ok = queue.count { it.error == null }
    val hidden = setOf(FolderRole.TRASH, FolderRole.DRAFTS, FolderRole.ALL, FolderRole.FLAGGED, FolderRole.IMPORTANT, FolderRole.JUNK)
    val choices = folders[accountId].orEmpty().filter { it.role !in hidden }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { vm.clearImport(); onBack() }) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back") }
            Text("Import emails", style = MaterialTheme.typography.titleLarge)
        }
        HorizontalDivider(color = n.divider)
        if (accounts.size > 1) {
            Text("Account", style = MaterialTheme.typography.labelMedium, color = n.secondary, modifier = Modifier.padding(start = 20.dp, top = 12.dp))
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                accounts.forEach { a ->
                    FilterChip(selected = a.id == accountId, onClick = { accountId = a.id },
                        label = { Text(a.email) }, leadingIcon = { AccountDot(a.colorIndex) }, shape = RoundedCornerShape(8.dp))
                }
            }
        }
        Text("Into folder", style = MaterialTheme.typography.labelMedium, color = n.secondary, modifier = Modifier.padding(start = 20.dp, top = 12.dp))
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            (if (choices.isEmpty()) listOf(app.swipemail.mail.MailFolder("INBOX", "INBOX", "", FolderRole.INBOX)) else choices).forEach { f ->
                FilterChip(selected = f.fullName == folder, onClick = { folder = f.fullName },
                    label = { Text(f.displayName) }, shape = RoundedCornerShape(8.dp))
            }
        }
        Text(
            "${queue.size} file${if (queue.size == 1) "" else "s"} · imported as read, with their original dates",
            style = MaterialTheme.typography.labelMedium, color = n.tertiary, modifier = Modifier.padding(start = 20.dp, top = 12.dp, bottom = 4.dp),
        )
        HorizontalDivider(color = n.divider)
        LazyColumn(Modifier.weight(1f)) {
            items(queue, key = { it.uri }) { e ->
                Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp)) {
                    Row {
                        Text(e.from, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        Text(shortDate(e.date), style = MaterialTheme.typography.labelMedium, color = n.tertiary)
                    }
                    Text(e.subject, style = MaterialTheme.typography.bodyMedium, color = n.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    e.error?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = DangerRed) }
                }
                HorizontalDivider(color = n.divider, modifier = Modifier.padding(start = 20.dp))
            }
        }
        HorizontalDivider(color = n.divider)
        Row(Modifier.fillMaxWidth().padding(16.dp)) {
            PressableButton(
                onClick = { if (!importing && ok > 0) accountId?.let { vm.runImport(it, folder, onBack) } },
                modifier = Modifier.fillMaxWidth(),
                container = MaterialTheme.colorScheme.primary, content = MaterialTheme.colorScheme.onPrimary,
            ) {
                if (importing) CircularProgressIndicator(Modifier.padding(end = 10.dp).size(20.dp), strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.onPrimary)
                Text(if (importing) "Importing…" else "Import $ok email${if (ok == 1) "" else "s"}", style = MaterialTheme.typography.titleMedium)
            }
        }
    }
}
