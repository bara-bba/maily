package app.swipemail.ui

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Mail
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.swipemail.data.Account
import app.swipemail.data.AuthType
import app.swipemail.data.ServerPresets

@Composable
fun AccountsScreen(vm: MailViewModel, onBack: () -> Unit, onAddImap: () -> Unit) {
    val accounts by vm.accounts.collectAsStateWithLifecycle()
    val errors by vm.errors.collectAsStateWithLifecycle()
    val n = LocalNeutrals.current
    var confirmRemove by remember { mutableStateOf<Account?>(null) }
    var rename by remember { mutableStateOf<Account?>(null) }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back") }
            Text("Accounts", style = MaterialTheme.typography.titleLarge)
        }
        HorizontalDivider(color = n.divider)

        accounts.forEach { a ->
            Row(
                Modifier.fillMaxWidth().clickable { rename = a }.padding(horizontal = 20.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AccountDot(a.colorIndex, 10.dp)
                Column(Modifier.weight(1f).padding(start = 14.dp)) {
                    Text(a.displayName, style = MaterialTheme.typography.titleMedium)
                    Text(
                        a.email + " · " + if (a.authType == AuthType.GOOGLE_OAUTH) "Google sign-in" else a.imapHost,
                        style = MaterialTheme.typography.labelMedium, color = n.secondary,
                    )
                    errors[a.id]?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = DangerRed) }
                }
                IconButton(onClick = { confirmRemove = a }) { Icon(Icons.Outlined.Delete, "Remove", tint = n.tertiary) }
            }
            HorizontalDivider(color = n.divider, modifier = Modifier.padding(start = 20.dp))
        }

        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(
                onClick = { vm.startGoogleSignIn() },
                modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(8.dp),
            ) {
                Icon(Icons.Outlined.Mail, null)
                Text("  Add Gmail with Google sign-in")
            }
            OutlinedButton(
                onClick = onAddImap,
                modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(8.dp),
            ) {
                Icon(Icons.Outlined.Add, null)
                Text("  Add IMAP / SMTP account")
            }
            Text(
                "Tap an account to change its name or signature.",
                style = MaterialTheme.typography.labelMedium, color = n.tertiary,
            )
        }
    }

    confirmRemove?.let { a ->
        AlertDialog(
            onDismissRequest = { confirmRemove = null },
            title = { Text("Remove ${a.email}?") },
            text = { Text("Removes it from this app only. Nothing is deleted on the server.") },
            confirmButton = { TextButton(onClick = { vm.removeAccount(a); confirmRemove = null }) { Text("Remove", color = DangerRed) } },
            dismissButton = { TextButton(onClick = { confirmRemove = null }) { Text("Cancel") } },
        )
    }
    rename?.let { a ->
        var name by remember(a.id) { mutableStateOf(a.displayName) }
        var signature by remember(a.id) { mutableStateOf(a.signature) }
        AlertDialog(
            onDismissRequest = { rename = null },
            title = { Text(a.email) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedTextField(name, { name = it }, singleLine = true, label = { Text("Account name") })
                    OutlinedTextField(signature, { signature = it }, minLines = 3, label = { Text("Signature") },
                        placeholder = { Text("Your name\nSent from Maily") })
                }
            },
            confirmButton = { TextButton(onClick = { vm.updateAccount(a, name, signature); rename = null }) { Text("Save") } },
            dismissButton = { TextButton(onClick = { rename = null }) { Text("Cancel") } },
        )
    }
}

@Composable
fun AddImapScreen(vm: MailViewModel, onDone: () -> Unit) {
    val n = LocalNeutrals.current
    var preset by remember { mutableStateOf(ServerPresets.first()) }
    var email by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var imapHost by remember { mutableStateOf(preset.imapHost) }
    var imapPort by remember { mutableStateOf(preset.imapPort.toString()) }
    var smtpHost by remember { mutableStateOf(preset.smtpHost) }
    var smtpPort by remember { mutableStateOf(preset.smtpPort.toString()) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    Column(Modifier.fillMaxSize().imePadding()) {
        Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onDone) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back") }
            Text("IMAP / SMTP account", style = MaterialTheme.typography.titleLarge)
        }
        HorizontalDivider(color = n.divider)

        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                ServerPresets.forEach { p ->
                    FilterChip(
                        selected = p == preset,
                        onClick = {
                            preset = p
                            imapHost = p.imapHost; imapPort = p.imapPort.toString()
                            smtpHost = p.smtpHost; smtpPort = p.smtpPort.toString()
                        },
                        label = { Text(p.label) },
                        shape = RoundedCornerShape(6.dp),
                    )
                }
            }
            Text(
                preset.hint,
                style = MaterialTheme.typography.bodyMedium, color = n.secondary,
                modifier = Modifier.fillMaxWidth().border(1.dp, n.divider, RoundedCornerShape(8.dp)).padding(12.dp),
            )
            OutlinedTextField(email, { email = it }, label = { Text("Email address") }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email), modifier = Modifier.fillMaxWidth())
            OutlinedTextField(name, { name = it }, label = { Text("Account name (optional)") }, singleLine = true,
                modifier = Modifier.fillMaxWidth())
            OutlinedTextField(password, { password = it }, label = { Text("Password / app password") }, singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), modifier = Modifier.fillMaxWidth())
            OutlinedTextField(username, { username = it }, label = { Text("Username (if not the email)") }, singleLine = true,
                modifier = Modifier.fillMaxWidth())

            Text("Servers", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 8.dp))
            Row {
                OutlinedTextField(imapHost, { imapHost = it }, label = { Text("IMAP host") }, singleLine = true, modifier = Modifier.weight(1f))
                Spacer(Modifier.width(8.dp))
                OutlinedTextField(imapPort, { imapPort = it.filter(Char::isDigit) }, label = { Text("Port") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.width(90.dp))
            }
            Row {
                OutlinedTextField(smtpHost, { smtpHost = it }, label = { Text("SMTP host") }, singleLine = true, modifier = Modifier.weight(1f))
                Spacer(Modifier.width(8.dp))
                OutlinedTextField(smtpPort, { smtpPort = it.filter(Char::isDigit) }, label = { Text("Port") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.width(90.dp))
            }
            Text("IMAP 993 = SSL, 143 = STARTTLS. SMTP 465 = SSL, 587 = STARTTLS.",
                style = MaterialTheme.typography.labelMedium, color = n.tertiary)

            error?.let { Text(it, color = DangerRed, style = MaterialTheme.typography.bodyMedium) }
            Spacer(Modifier.height(4.dp))
            Button(
                onClick = {
                    error = null; busy = true
                    vm.addPasswordAccount(
                        email, name, username, password,
                        imapHost, imapPort.toIntOrNull() ?: 993, smtpHost, smtpPort.toIntOrNull() ?: 587,
                    ) { err ->
                        busy = false
                        if (err == null) onDone() else error = "Login failed: $err"
                    }
                },
                enabled = !busy && email.isNotBlank() && password.isNotBlank() && imapHost.isNotBlank() && smtpHost.isNotBlank(),
                modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(8.dp),
            ) {
                if (busy) CircularProgressIndicator(Modifier.width(18.dp).height(18.dp), strokeWidth = 2.dp)
                else Text("Test & save")
            }
        }
    }
}
