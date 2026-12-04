package app.swipemail.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.swipemail.data.AccountColors
import app.swipemail.mail.FolderRole
import app.swipemail.mail.MailFolder
import app.swipemail.mail.MailSummary

private val ArchiveGray = Color(0xFF787774)
private val JunkBrown = Color(0xFF9F6B53)

/** Stable color per folder: same name → same color, every time. */
fun folderColor(f: MailFolder): Color = when (f.role) {
    FolderRole.ARCHIVE, FolderRole.ALL -> ArchiveGray
    FolderRole.JUNK -> JunkBrown
    FolderRole.INBOX -> SkipBlue
    else -> Color(AccountColors[(f.fullName.lowercase().hashCode() and 0x7fffffff) % AccountColors.size])
}

/**
 * Bottom sheet listing the account's folders as colored chips.
 * Tap one to move [summary] there. Opened by swiping a triage card up.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun FolderSheet(
    vm: MailViewModel,
    items: List<MailSummary>,
    onDismiss: () -> Unit,
    onMoved: () -> Unit = {},
) {
    val summary = items.firstOrNull() ?: return
    val hiddenRoles = setOf(FolderRole.DRAFTS, FolderRole.SENT, FolderRole.ALL, FolderRole.FLAGGED, FolderRole.IMPORTANT, FolderRole.TRASH)
    val n = LocalNeutrals.current
    val all by vm.folders.collectAsStateWithLifecycle()
    val folders = all[summary.accountId]?.filter { it.role !in hiddenRoles && it.fullName != summary.folder }
    var query by remember { mutableStateOf("") }
    var creating by remember { mutableStateOf(false) }
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    LaunchedEffect(summary.accountId) { vm.loadFolders(summary.accountId) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = state,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = n.text,
    ) {
        Column(Modifier.padding(horizontal = 20.dp).navigationBarsPadding()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Move to", style = MaterialTheme.typography.titleLarge)
                    Text(if (items.size == 1) summary.subject else "${items.size} emails", style = MaterialTheme.typography.bodyMedium, color = n.secondary,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                IconButton(onClick = { vm.loadFolders(summary.accountId, force = true) }) {
                    Icon(Icons.Outlined.Refresh, "Reload folders", tint = n.secondary)
                }
            }
            Spacer(Modifier.height(12.dp))

            if (folders == null) {
                Box(Modifier.fillMaxWidth().height(120.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            } else {
                if (folders.size > 10) {
                    OutlinedTextField(
                        value = query, onValueChange = { query = it },
                        placeholder = { Text("Filter folders") }, singleLine = true,
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
                    )
                }
                val shown = folders.filter {
                    query.isBlank() || it.displayName.contains(query, true) || it.path.contains(query, true)
                }
                FlowRow(
                    Modifier.fillMaxWidth().heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    shown.forEach { f ->
                        FolderChip(f) { vm.moveTo(items, f); onDismiss(); onMoved() }
                    }
                    NewFolderChip { creating = true }
                }
                if (folders.isEmpty()) {
                    Text("No folders yet. Create one to file this email.",
                        style = MaterialTheme.typography.bodyMedium, color = n.secondary,
                        modifier = Modifier.padding(top = 8.dp))
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }

    if (creating) {
        var name by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { creating = false },
            title = { Text("New folder") },
            text = {
                OutlinedTextField(name, { name = it }, singleLine = true, placeholder = { Text("e.g. Receipts") })
            },
            confirmButton = {
                TextButton(
                    enabled = name.isNotBlank(),
                    onClick = { vm.createFolderAndMove(items, name); creating = false; onDismiss(); onMoved() },
                ) { Text("Create & move") }
            },
            dismissButton = { TextButton(onClick = { creating = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun FolderChip(f: MailFolder, onClick: () -> Unit) {
    val n = LocalNeutrals.current
    val c = folderColor(f)
    val shape = RoundedCornerShape(10.dp)
    Row(
        Modifier
            .background(c.copy(alpha = 0.14f), shape)
            .border(1.dp, c.copy(alpha = 0.45f), shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (f.role == FolderRole.NONE) Box(Modifier.size(10.dp).background(c, CircleShape))
        else Icon(roleIcon(f.role), null, tint = c, modifier = Modifier.size(16.dp))
        Column(Modifier.padding(start = 8.dp)) {
            Text(f.displayName, style = MaterialTheme.typography.bodyMedium, color = n.text, maxLines = 1)
            if (f.path.isNotBlank()) {
                Text(f.path, style = MaterialTheme.typography.labelMedium, color = n.tertiary, maxLines = 1)
            }
        }
    }
}

@Composable
private fun NewFolderChip(onClick: () -> Unit) {
    val n = LocalNeutrals.current
    val shape = RoundedCornerShape(10.dp)
    Row(
        Modifier
            .border(1.dp, n.divider, shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Outlined.Add, null, tint = n.secondary, modifier = Modifier.size(16.dp))
        Text("  New folder", style = MaterialTheme.typography.bodyMedium, color = n.secondary)
    }
}
