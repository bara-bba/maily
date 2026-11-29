package app.swipemail.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.Close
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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@Composable
fun ComposeScreen(vm: MailViewModel, onClose: () -> Unit) {
    val d by vm.draft.collectAsStateWithLifecycle()
    val accounts by vm.accounts.collectAsStateWithLifecycle()
    val sending by vm.loading.collectAsStateWithLifecycle()
    val n = LocalNeutrals.current
    val from = accounts.firstOrNull { it.id == d.accountId } ?: accounts.firstOrNull()
    var pickFrom by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize().imePadding()) {
        Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onClose) { Icon(Icons.Outlined.Close, "Close") }
            Text(if (d.inReplyTo != null) "Reply" else "New message",
                style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            IconButton(onClick = { vm.send(onClose) }, enabled = !sending) {
                Icon(Icons.AutoMirrored.Outlined.Send, "Send")
            }
        }
        HorizontalDivider(color = n.divider)

        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("From", color = n.secondary, modifier = Modifier.padding(end = 8.dp))
            TextButton(onClick = { pickFrom = true }) {
                from?.let { AccountDot(it.colorIndex) }
                Text("  ${from?.email ?: "Pick account"}", color = n.text)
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
        Field("To", d.to, KeyboardType.Email) { v -> vm.updateDraft { it.copy(to = v) } }
        Field("Cc", d.cc, KeyboardType.Email) { v -> vm.updateDraft { it.copy(cc = v) } }
        Field("Subject", d.subject, KeyboardType.Text) { v -> vm.updateDraft { it.copy(subject = v) } }

        TextField(
            value = d.body,
            onValueChange = { v -> vm.updateDraft { it.copy(body = v) } },
            placeholder = { Text("Write something…", color = n.tertiary) },
            modifier = Modifier.fillMaxWidth().weight(1f),
            colors = plainFieldColors(),
            textStyle = MaterialTheme.typography.bodyLarge,
        )
        Spacer(Modifier.padding(4.dp))
    }
}

@Composable
private fun Field(label: String, value: String, type: KeyboardType, onChange: (String) -> Unit) {
    val n = LocalNeutrals.current
    Row(Modifier.fillMaxWidth().padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = n.secondary)
        TextField(
            value = value, onValueChange = onChange, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = type),
            modifier = Modifier.weight(1f), colors = plainFieldColors(),
        )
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
