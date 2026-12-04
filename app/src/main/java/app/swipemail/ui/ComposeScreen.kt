package app.swipemail.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@Composable
fun ComposeScreen(vm: MailViewModel, onClose: () -> Unit) {
    val d by vm.draft.collectAsStateWithLifecycle()
    val accounts by vm.accounts.collectAsStateWithLifecycle()
    val sending by vm.sending.collectAsStateWithLifecycle()
    val n = LocalNeutrals.current
    val from = accounts.firstOrNull { it.id == d.accountId } ?: accounts.firstOrNull()
    var pickFrom by remember { mutableStateOf(false) }
    val pickFiles = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) vm.addAttachments(uris)
    }

    fun close(save: Boolean) {
        vm.closeDraft(save)
        onClose()
    }
    BackHandler(enabled = !sending) { close(save = true) }

    Column(Modifier.fillMaxSize().imePadding()) {
        Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { close(save = true) }) { Icon(Icons.Outlined.Close, "Close and save draft") }
            Text(d.title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            IconButton(onClick = { pickFiles.launch(arrayOf("*/*")) }) { Icon(Icons.Outlined.AttachFile, "Attach files", tint = n.secondary) }
            IconButton(onClick = { close(save = false) }) { Icon(Icons.Outlined.Delete, "Discard", tint = n.secondary) }
            if (sending) {
                CircularProgressIndicator(Modifier.padding(12.dp).size(24.dp), strokeWidth = 2.dp)
            } else {
                IconButton(onClick = { vm.send(onClose) }) { Icon(Icons.AutoMirrored.Outlined.Send, "Send") }
            }
        }
        HorizontalDivider(color = n.divider)

        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("From", color = n.secondary, modifier = Modifier.width(56.dp))
            TextButton(onClick = { pickFrom = true }, modifier = Modifier.weight(1f)) {
                from?.let { AccountDot(it.colorIndex) }
                Text("  ${from?.email ?: "Pick account"}", color = n.text, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f))
            }
            DropdownMenu(expanded = pickFrom, onDismissRequest = { pickFrom = false }) {
                accounts.forEach { a ->
                    DropdownMenuItem(
                        text = { Text(a.email) },
                        leadingIcon = { AccountDot(a.colorIndex) },
                        onClick = { vm.updateDraft { it.copy(accountId = a.id) }; pickFrom = false },
                    )
                }
            }
        }
        HorizontalDivider(color = n.divider)
        Field("To", d.to, KeyboardType.Email, trailing = {
            IconButton(onClick = { vm.updateDraft { it.copy(showCcBcc = !it.showCcBcc) } }) {
                Icon(if (d.showCcBcc) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, "Cc and Bcc", tint = n.tertiary)
            }
        }) { v -> vm.updateDraft { it.copy(to = v) } }
        if (d.showCcBcc) {
            Field("Cc", d.cc, KeyboardType.Email) { v -> vm.updateDraft { it.copy(cc = v) } }
            Field("Bcc", d.bcc, KeyboardType.Email) { v -> vm.updateDraft { it.copy(bcc = v) } }
        }
        Field("Subject", d.subject, KeyboardType.Text) { v -> vm.updateDraft { it.copy(subject = v) } }

        if (d.attachments.isNotEmpty()) {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                d.attachments.forEach { att ->
                    Row(
                        Modifier.border(1.dp, n.divider, RoundedCornerShape(8.dp)).padding(start = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Outlined.AttachFile, null, tint = n.tertiary, modifier = Modifier.size(14.dp))
                        Column(Modifier.padding(start = 6.dp).width(120.dp)) {
                            Text(att.name, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(formatSize(att.size), style = MaterialTheme.typography.labelMedium, color = n.tertiary)
                        }
                        IconButton(onClick = { vm.removeAttachment(att) }, modifier = Modifier.size(36.dp)) {
                            Icon(Icons.Outlined.Close, "Remove ${att.name}", tint = n.secondary, modifier = Modifier.size(16.dp))
                        }
                    }
                }
            }
            HorizontalDivider(color = n.divider)
        }

        TextField(
            value = d.body,
            onValueChange = { v -> vm.updateDraft { it.copy(body = v) } },
            placeholder = { Text("Write something…", color = n.tertiary) },
            modifier = Modifier.fillMaxWidth().weight(1f),
            colors = plainFieldColors(),
            textStyle = MaterialTheme.typography.bodyLarge,
        )
    }
}

@Composable
private fun Field(
    label: String,
    value: String,
    type: KeyboardType,
    trailing: (@Composable () -> Unit)? = null,
    onChange: (String) -> Unit,
) {
    val n = LocalNeutrals.current
    Row(Modifier.fillMaxWidth().padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = n.secondary, modifier = Modifier.width(56.dp))
        TextField(
            value = value, onValueChange = onChange, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = type),
            modifier = Modifier.weight(1f), colors = plainFieldColors(),
        )
        trailing?.invoke()
    }
    HorizontalDivider(color = n.divider)
}

@Composable
fun plainFieldColors() = TextFieldDefaults.colors(
    focusedContainerColor = Color.Transparent,
    unfocusedContainerColor = Color.Transparent,
    disabledContainerColor = Color.Transparent,
    focusedIndicatorColor = Color.Transparent,
    unfocusedIndicatorColor = Color.Transparent,
)
