package app.swipemail.ui

import android.annotation.SuppressLint
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Reply
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.DriveFileMove
import androidx.compose.material.icons.outlined.MarkEmailUnread
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.swipemail.mail.MailBody

@Composable
fun ReaderScreen(
    vm: MailViewModel,
    key: String,
    onBack: () -> Unit,
    onReply: () -> Unit,
) {
    val s = remember(key) { vm.summary(key) }
    val bodies by vm.bodies.collectAsStateWithLifecycle()
    val n = LocalNeutrals.current
    if (s == null) {
        LaunchedEffect(Unit) { onBack() }
        return
    }
    val account = vm.account(s.accountId)
    val body = bodies[s.key]

    var showFolders by remember { mutableStateOf(false) }
    if (showFolders) FolderSheet(vm, s, onDismiss = { showFolders = false }, onMoved = onBack)

    LaunchedEffect(s.key) {
        vm.loadBody(s)
        if (!s.seen) vm.markSeen(s)
    }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back") }
            Spacer(Modifier.weight(1f))
            IconButton(onClick = { vm.markSeen(s, false); onBack() }) {
                Icon(Icons.Outlined.MarkEmailUnread, "Mark unread", tint = n.secondary)
            }
            IconButton(onClick = { vm.replyDraft(s); onReply() }) {
                Icon(Icons.AutoMirrored.Outlined.Reply, "Reply", tint = n.secondary)
            }
            IconButton(onClick = { showFolders = true }) {
                Icon(Icons.Outlined.DriveFileMove, "Move to folder", tint = n.secondary)
            }
            IconButton(onClick = { vm.delete(s); onBack() }) {
                Icon(Icons.Outlined.Delete, "Delete", tint = DangerRed)
            }
        }

        Column(Modifier.padding(horizontal = 20.dp)) {
            Text(s.subject, style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                account?.let { AccountDot(it.colorIndex) }
                Text("  ${s.fromName}", style = MaterialTheme.typography.titleMedium)
            }
            Text(s.fromAddress, style = MaterialTheme.typography.labelMedium, color = n.secondary)
            body?.to?.takeIf { it.isNotBlank() }?.let {
                Text("To: $it", style = MaterialTheme.typography.labelMedium, color = n.tertiary, maxLines = 2)
            }
            Text(longDate(s.date), style = MaterialTheme.typography.labelMedium, color = n.tertiary)
            val targets = body?.unsubscribe ?: s.unsubscribe
            if (targets.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                UnsubscribeButton(s, targets, onMail = { vm.unsubscribeByMail(s, it) })
            }
            Spacer(Modifier.height(12.dp))
        }
        HorizontalDivider(color = n.divider)

        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (body == null) {
                CircularProgressIndicator(Modifier.align(Alignment.Center))
            } else {
                MailWebView(body)
            }
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun MailWebView(body: MailBody) {
    val ctx = LocalContext.current
    val html = remember(body) { wrapHtml(body) }
    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { c ->
            WebView(c).apply {
                settings.javaScriptEnabled = false
                settings.loadWithOverviewMode = true
                settings.useWideViewPort = true
                settings.builtInZoomControls = true
                settings.displayZoomControls = false
                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                        openInBrowser(ctx, request.url.toString())
                        return true
                    }
                }
            }
        },
        update = { wv ->
            if (wv.tag != html) {
                wv.tag = html
                wv.loadDataWithBaseURL(null, html, "text/html", "utf-8", null)
            }
        },
    )
}

private fun escape(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

private val urlRegex = Regex("""https?://[^\s<>"]+""")

private fun wrapHtml(b: MailBody): String {
    val content = b.html ?: ("<div class='plain'>" +
        urlRegex.replace(escape(b.text.orEmpty())) { "<a href=\"${it.value}\">${it.value}</a>" } + "</div>")
    return """
        <!DOCTYPE html><html><head>
        <meta name="viewport" content="width=device-width, initial-scale=1">
        <style>
          html, body { margin: 0; padding: 0; background: #fff; }
          body { padding: 12px 16px; font-family: -apple-system, Roboto, sans-serif; color: #37352F;
                 word-wrap: break-word; overflow-wrap: anywhere; }
          img { max-width: 100% !important; height: auto !important; }
          table { max-width: 100% !important; }
          .plain { white-space: pre-wrap; font-size: 15px; line-height: 1.5; }
          a { color: #2383E2; }
        </style></head><body>$content</body></html>
    """.trimIndent()
}
