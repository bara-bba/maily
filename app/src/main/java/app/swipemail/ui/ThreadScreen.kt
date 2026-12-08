package app.swipemail.ui

import android.annotation.SuppressLint
import android.view.ViewGroup
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import kotlinx.coroutines.launch
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.DriveFileMove
import androidx.compose.material.icons.automirrored.outlined.Forward
import androidx.compose.material.icons.automirrored.outlined.Reply
import androidx.compose.material.icons.automirrored.outlined.ReplyAll
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.MarkEmailUnread
import androidx.compose.material.icons.outlined.PictureAsPdf
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.swipemail.mail.Attachment
import app.swipemail.mail.FolderRole
import app.swipemail.mail.MailBody
import app.swipemail.mail.MailSummary

@Composable
fun ThreadScreen(
    vm: MailViewModel,
    key: String,
    onBack: () -> Unit,
    onCompose: () -> Unit,
) {
    val n = LocalNeutrals.current
    val lists by vm.lists.collectAsStateWithLifecycle()
    val convs by vm.conversations.collectAsStateWithLifecycle()
    val bodies by vm.bodies.collectAsStateWithLifecycle()
    val thread = remember(key, lists, convs) { vm.buildThread(key) }
    var moving by remember { mutableStateOf(false) }

    if (thread.isEmpty()) {
        LaunchedEffect(Unit) { onBack() }
        return
    }
    val latest = thread.last()
    val account = vm.account(latest.accountId)
    // Messages that live in the folder on screen (Sent copies are shown but not acted on).
    val here = thread.filter { it.folder == latest.folder || it.key == key }
    val flagged = here.any { it.flagged }
    val canArchive = vm.folderWithRole(latest.accountId, FolderRole.ARCHIVE) != null ||
        vm.folderWithRole(latest.accountId, FolderRole.ALL) != null
    val inArchive = vm.roleOf(latest.accountId, latest.folder).let { it == FolderRole.ARCHIVE || it == FolderRole.ALL }

    LaunchedEffect(key) {
        vm.ensureSent(latest.accountId)
        vm.setSeen(here.filter { !it.seen }, true)
    }

    Column(Modifier.fillMaxSize()) {
        // Top: only navigation + star. Actions live in the bottom bar, within thumb reach.
        Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back") }
            Spacer(Modifier.weight(1f))
            val starScale = remember { androidx.compose.animation.core.Animatable(1f) }
            val scope = androidx.compose.runtime.rememberCoroutineScope()
            IconButton(
                onClick = {
                    vm.setFlagged(if (flagged) here.filter { it.flagged } else listOf(here.last()), !flagged)
                    scope.launch {
                        starScale.animateTo(1.4f, androidx.compose.animation.core.tween(110))
                        starScale.animateTo(1f, androidx.compose.animation.core.spring(dampingRatio = androidx.compose.animation.core.Spring.DampingRatioMediumBouncy))
                    }
                },
                modifier = Modifier.graphicsLayer { scaleX = starScale.value; scaleY = starScale.value },
            ) {
                Icon(if (flagged) Icons.Outlined.Star else Icons.Outlined.StarOutline, if (flagged) "Unstar" else "Star",
                    tint = if (flagged) StarYellow else n.secondary)
            }
        }

        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            Text(latest.subject, style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
            Row(Modifier.padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                account?.let { AccountDot(it.colorIndex) }
                Text("  ${vm.folderName(app.swipemail.mail.FolderRef(latest.accountId, latest.folder))}" +
                    if (thread.size > 1) " · ${thread.size} messages" else "",
                    style = MaterialTheme.typography.labelMedium, color = n.tertiary)
            }
            Spacer(Modifier.height(8.dp))
            thread.forEachIndexed { i, m -> androidx.compose.runtime.key(m.key) {
                val isLast = i == thread.lastIndex
                var expanded by remember(m.key) { mutableStateOf(isLast || !m.seen) }
                LaunchedEffect(m.key, expanded) { if (expanded) vm.loadBody(m) }
                HorizontalDivider(color = n.divider)
                MessageItem(
                    vm = vm, m = m, body = bodies[m.key], expanded = expanded,
                    onToggle = { if (!isLast) expanded = !expanded },
                    onReply = { vm.replyDraft(m, all = false); onCompose() },
                    onReplyAll = { vm.replyDraft(m, all = true); onCompose() },
                    onForward = { vm.forwardDraft(m); onCompose() },
                )
            } }
            Spacer(Modifier.height(24.dp))
        }
        HorizontalDivider(color = n.divider)
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
        ) {
            if (canArchive && !inArchive) BarAction(Icons.Outlined.Archive, "Archive") { vm.archive(here); onBack() }
            BarAction(Icons.AutoMirrored.Outlined.DriveFileMove, "Move") { moving = true }
            BarAction(Icons.Outlined.MarkEmailUnread, "Unread") { vm.setSeen(listOf(here.last()), false); onBack() }
            BarAction(Icons.Outlined.Delete, "Delete", tint = DangerRed) { vm.delete(here); onBack() }
            BarAction(Icons.AutoMirrored.Outlined.Reply, "Reply") { vm.replyDraft(latest, all = false); onCompose() }
        }
    }
    if (moving) FolderSheet(vm, here, onDismiss = { moving = false }, onMoved = onBack)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MessageItem(
    vm: MailViewModel,
    m: MailSummary,
    body: MailBody?,
    expanded: Boolean,
    onToggle: () -> Unit,
    onReply: () -> Unit,
    onReplyAll: () -> Unit,
    onForward: () -> Unit,
) {
    val n = LocalNeutrals.current
    var showDetails by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().animateContentSize(androidx.compose.animation.core.tween(220))) {
        Column(
            Modifier.fillMaxWidth().clickable(onClick = onToggle).padding(horizontal = 20.dp, vertical = 12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(m.fromName, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f))
                if (m.hasAttachments) Icon(Icons.Outlined.AttachFile, null, tint = n.tertiary, modifier = Modifier.size(14.dp))
                Text(" " + shortDate(m.date), style = MaterialTheme.typography.labelMedium, color = n.tertiary)
            }
            if (expanded) {
                Text(
                    if (showDetails) "${m.fromAddress}\nTo: ${m.to.joinToString(", ")}" +
                        (if (m.cc.isNotEmpty()) "\nCc: ${m.cc.joinToString(", ")}" else "") + "\n${longDate(m.date)}"
                    else "to ${m.to.joinToString(", ") { it.substringBefore('<').trim().ifBlank { it } }.take(60)}  ▾",
                    style = MaterialTheme.typography.labelMedium, color = n.secondary,
                    modifier = Modifier.clickable { showDetails = !showDetails }.padding(top = 2.dp),
                )
            } else {
                Text(body?.preview ?: m.subject, style = MaterialTheme.typography.bodyMedium, color = n.secondary,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (expanded) {
            val targets = body?.unsubscribe ?: m.unsubscribe
            if (targets.isNotEmpty()) {
                UnsubscribeButton(m, targets, onMail = { vm.unsubscribeByMail(m, it) },
                    modifier = Modifier.padding(horizontal = 20.dp))
                Spacer(Modifier.height(8.dp))
            }
            if (body == null) {
                Box(Modifier.fillMaxWidth().height(120.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            } else {
                MailWebView(body)
                if (body.attachments.isNotEmpty()) Attachments(vm, m, body.attachments)
            }
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ActionButton(Icons.AutoMirrored.Outlined.Reply, "Reply", onReply)
                if (m.to.size + m.cc.size > 1) ActionButton(Icons.AutoMirrored.Outlined.ReplyAll, "Reply all", onReplyAll)
                ActionButton(Icons.AutoMirrored.Outlined.Forward, "Forward", onForward)
            }
        }
    }
}

/** Icon + label, as used in the bottom action bar. */
@Composable
private fun BarAction(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    tint: androidx.compose.ui.graphics.Color = LocalNeutrals.current.text,
    onClick: () -> Unit,
) {
    val n = LocalNeutrals.current
    Column(
        Modifier.clip(RoundedCornerShape(12.dp)).clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(icon, label, tint = tint, modifier = Modifier.size(22.dp))
        Text(label, style = MaterialTheme.typography.labelMedium, color = n.secondary)
    }
}

@Composable
private fun ActionButton(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit) {
    val n = LocalNeutrals.current
    OutlinedButton(
        onClick = onClick, shape = RoundedCornerShape(8.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, n.divider),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp, vertical = 6.dp),
    ) {
        Icon(icon, null, modifier = Modifier.size(16.dp), tint = n.text)
        Text(" $label", color = n.text, style = MaterialTheme.typography.bodyMedium)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Attachments(vm: MailViewModel, m: MailSummary, atts: List<Attachment>) {
    val n = LocalNeutrals.current
    val ctx = LocalContext.current
    var saving by remember { mutableStateOf<Attachment?>(null) }
    val saveLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { uri ->
        val att = saving
        if (uri != null && att != null) vm.saveAttachmentTo(m, att, uri)
        saving = null
    }
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        atts.forEach { att ->
            val shape = RoundedCornerShape(10.dp)
            Row(
                Modifier.border(1.dp, n.divider, shape)
                    .combinedClickable(
                        onClick = { vm.fetchAttachment(m, att) { file -> openFile(ctx, file, att.mime) } },
                        onLongClick = { saving = att; saveLauncher.launch(att.name) },
                    )
                    .padding(start = 10.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    when {
                        att.mime.startsWith("image/") -> Icons.Outlined.Image
                        att.mime == "application/pdf" -> Icons.Outlined.PictureAsPdf
                        else -> Icons.Outlined.Description
                    },
                    null, tint = n.secondary, modifier = Modifier.size(20.dp),
                )
                Column(Modifier.padding(start = 8.dp).width(130.dp)) {
                    Text(att.name, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(formatSize(att.size), style = MaterialTheme.typography.labelMedium, color = n.tertiary)
                }
                IconButton(onClick = { saving = att; saveLauncher.launch(att.name) }, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Outlined.Download, "Save ${att.name}", tint = n.secondary, modifier = Modifier.size(18.dp))
                }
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
        modifier = Modifier.fillMaxWidth(),
        factory = { c ->
            WebView(c).apply {
                layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                isVerticalScrollBarEnabled = false
                settings.javaScriptEnabled = false
                settings.loadWithOverviewMode = true
                settings.useWideViewPort = true
                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                        openInBrowser(ctx, request.url.toString())
                        return true
                    }

                    override fun onPageFinished(view: WebView, url: String?) {
                        view.requestLayout()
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

private val fixedWidthAttr = Regex("""(?i)\bwidth\s*=\s*["']?(\d{3,4})(?![\d%])""")
private val fixedWidthCss = Regex("""(?i)(?<![-\w])(?:min-)?width\s*:\s*(\d{3,4})px""")

/** Widest fixed layout width in a designed email (e.g. 600 for most newsletters), or null. */
private fun designWidth(html: String): Int? =
    (fixedWidthAttr.findAll(html) + fixedWidthCss.findAll(html))
        .mapNotNull { it.groupValues[1].toIntOrNull() }
        .filter { it in 420..1200 }
        .maxOrNull()

internal fun wrapHtml(b: MailBody): String {
    // Designed emails (fixed 600px tables etc.) get a viewport of that width, which the WebView
    // then zooms to fit the screen. Simple emails use the device width so text stays readable.
    val viewport = b.html?.let(::designWidth)?.let { "width=${it + 32}" } ?: "width=device-width, initial-scale=1"
    val content = b.html ?: ("<div class='plain'>" +
        urlRegex.replace(escape(b.text.orEmpty())) { "<a href=\"${it.value}\">${it.value}</a>" } + "</div>")
    return """
        <!DOCTYPE html><html><head>
        <meta name="viewport" content="$viewport">
        <style>
          html, body { margin: 0; padding: 0; background: #fff; }
          body { padding: 8px 16px; font-family: -apple-system, Roboto, sans-serif; color: #37352F;
                 word-wrap: break-word; overflow-wrap: anywhere; }
          img { max-width: 100% !important; height: auto !important; }
          table { max-width: 100% !important; }
          .plain { white-space: pre-wrap; font-size: 15px; line-height: 1.5; }
          a { color: #2383E2; }
          blockquote { margin: 0 0 0 8px; padding-left: 8px; border-left: 2px solid #ddd; color: #666; }
        </style></head><body>$content</body></html>
    """.trimIndent()
}

fun formatSize(bytes: Long): String = when {
    bytes <= 0 -> ""
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> "${bytes / 1024} KB"
    else -> String.format(java.util.Locale.US, "%.1f MB", bytes / 1048576.0)
}
