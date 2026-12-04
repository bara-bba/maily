package app.swipemail.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.text.format.DateUtils
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Unsubscribe
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.swipemail.mail.MailSummary
import app.swipemail.mail.UnsubscribeTarget
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

@Composable
fun AccountDot(colorIndex: Int, size: Dp = 8.dp) {
    Box(Modifier.size(size).background(accountColor(colorIndex), CircleShape))
}

fun shortDate(d: Date?): String {
    if (d == null) return ""
    val now = Calendar.getInstance()
    val c = Calendar.getInstance().apply { time = d }
    return when {
        DateUtils.isToday(d.time) -> SimpleDateFormat("HH:mm", Locale.getDefault()).format(d)
        now.get(Calendar.YEAR) == c.get(Calendar.YEAR) -> SimpleDateFormat("d MMM", Locale.getDefault()).format(d)
        else -> SimpleDateFormat("d MMM yy", Locale.getDefault()).format(d)
    }
}

fun longDate(d: Date?): String =
    d?.let { SimpleDateFormat("EEE d MMM yyyy, HH:mm", Locale.getDefault()).format(it) } ?: ""

/** Open a downloaded file in whatever app handles its type. */
fun openFile(context: Context, file: java.io.File, mime: String) {
    val uri = androidx.core.content.FileProvider.getUriForFile(context, context.packageName + ".files", file)
    val intent = Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime.ifBlank { "*/*" })
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
    try {
        context.startActivity(Intent.createChooser(intent, file.name).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(context, "No app can open this file", Toast.LENGTH_SHORT).show()
    }
}

@Composable
fun EmptyState(title: String, subtitle: String, action: String?, onAction: (() -> Unit)?) {
    val n = LocalNeutrals.current
    androidx.compose.foundation.layout.Column(
        Modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = androidx.compose.foundation.layout.Arrangement.Center,
        horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally,
    ) {
        Text(title, style = androidx.compose.material3.MaterialTheme.typography.titleLarge)
        Text(subtitle, style = androidx.compose.material3.MaterialTheme.typography.bodyMedium, color = n.secondary,
            modifier = Modifier.padding(top = 6.dp))
        if (action != null && onAction != null) {
            TextButton(onClick = onAction, modifier = Modifier.padding(top = 12.dp)) { Text(action) }
        }
    }
}

fun openInBrowser(context: Context, url: String) {
    try {
        context.startActivity(
            Intent(Intent.ACTION_VIEW, Uri.parse(url))
                .addCategory(Intent.CATEGORY_BROWSABLE)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(context, "No browser found", Toast.LENGTH_SHORT).show()
    }
}

/**
 * One-tap unsubscribe. A web link opens straight in the browser.
 * If only a mailto: target exists, asks before sending the unsubscribe email.
 */
@Composable
fun UnsubscribeButton(
    summary: MailSummary,
    targets: List<UnsubscribeTarget>,
    onMail: (UnsubscribeTarget.Mail) -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    if (targets.isEmpty()) return
    val ctx = LocalContext.current
    var confirm by remember { mutableStateOf<UnsubscribeTarget.Mail?>(null) }
    OutlinedButton(
        onClick = {
            when (val t = targets.firstOrNull { it is UnsubscribeTarget.Web } ?: targets.first()) {
                is UnsubscribeTarget.Web -> openInBrowser(ctx, t.url)
                is UnsubscribeTarget.Mail -> { confirm = t }
            }
        },
        shape = RoundedCornerShape(8.dp),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = DangerRed),
        modifier = modifier,
        contentPadding = if (compact) androidx.compose.foundation.layout.PaddingValues(horizontal = 10.dp, vertical = 4.dp)
        else ButtonDefaults.ContentPadding,
        border = androidx.compose.foundation.BorderStroke(1.dp, DangerRed.copy(alpha = 0.5f)),
    ) {
        Icon(Icons.Outlined.Unsubscribe, contentDescription = null, modifier = Modifier.size(if (compact) 14.dp else 18.dp))
        Text(
            if (compact) " Unsubscribe" else "  Unsubscribe",
            style = if (compact) androidx.compose.material3.MaterialTheme.typography.labelMedium
            else androidx.compose.material3.MaterialTheme.typography.labelLarge,
        )
    }
    confirm?.let { t ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text("Unsubscribe by email?") },
            text = { Text("${summary.fromName} only offers email unsubscribe. Send \"${t.subject}\" to ${t.to}?") },
            confirmButton = { TextButton(onClick = { onMail(t); confirm = null }) { Text("Send") } },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancel") } },
        )
    }
}
