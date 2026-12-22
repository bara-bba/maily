package app.swipemail.mail

import org.json.JSONArray
import org.json.JSONObject
import java.util.Date

enum class FolderRole { INBOX, SENT, DRAFTS, TRASH, JUNK, ARCHIVE, ALL, FLAGGED, IMPORTANT, NONE }

data class MailFolder(
    /** IMAP name used on the server, e.g. "Work/Clients" or "[Gmail]/Sent Mail". */
    val fullName: String,
    /** Last path segment, for display. */
    val name: String,
    /** Parent path for display ("" for top level). */
    val path: String,
    val role: FolderRole,
) {
    val displayName: String
        get() = when (role) {
            FolderRole.INBOX -> "Inbox"
            FolderRole.SENT -> "Sent"
            FolderRole.DRAFTS -> "Drafts"
            FolderRole.TRASH -> "Trash"
            FolderRole.JUNK -> "Spam"
            FolderRole.ARCHIVE -> "Archive"
            FolderRole.ALL -> "All mail"
            FolderRole.FLAGGED -> "Starred"
            FolderRole.IMPORTANT -> "Important"
            FolderRole.NONE -> name
        }

    fun toJson(): JSONObject = JSONObject().put("f", fullName).put("n", name).put("p", path).put("r", role.name)

    companion object {
        fun fromJson(o: JSONObject) = MailFolder(
            o.getString("f"), o.getString("n"), o.optString("p"),
            runCatching { FolderRole.valueOf(o.getString("r")) }.getOrDefault(FolderRole.NONE),
        )
    }
}

/** Which list is on screen. accountId == null means "all inboxes". */
data class FolderRef(val accountId: String?, val folder: String) {
    companion object {
        val AllInboxes = FolderRef(null, "INBOX")
    }
}

data class MailSummary(
    val accountId: String,
    val folder: String,
    val uid: Long,
    val fromName: String,
    val fromAddress: String,
    /** Formatted "Name <addr>" strings. */
    val to: List<String>,
    val cc: List<String>,
    val subject: String,
    val date: Date?,
    val seen: Boolean,
    val flagged: Boolean,
    val hasAttachments: Boolean,
    val messageId: String?,
    val inReplyTo: String?,
    val references: List<String>,
    val unsubscribe: List<UnsubscribeTarget>,
    /** Gmail user labels ("2-areas/casa"), empty elsewhere. */
    val labels: List<String> = emptyList(),
) {
    val key: String get() = "$accountId|$folder|$uid"

    fun toJson(): JSONObject = JSONObject()
        .put("a", accountId).put("f", folder).put("u", uid)
        .put("fn", fromName).put("fa", fromAddress)
        .put("to", JSONArray(to)).put("cc", JSONArray(cc))
        .put("s", subject).put("d", date?.time ?: 0L)
        .put("seen", seen).put("flag", flagged).put("att", hasAttachments)
        .put("mid", messageId ?: "").put("irt", inReplyTo ?: "")
        .put("refs", JSONArray(references))
        .put("unsub", JSONArray(unsubscribe.map { it.encode() }))
        .put("lb", JSONArray(labels))

    companion object {
        fun fromJson(o: JSONObject) = MailSummary(
            accountId = o.getString("a"),
            folder = o.getString("f"),
            uid = o.getLong("u"),
            fromName = o.optString("fn"),
            fromAddress = o.optString("fa"),
            to = o.optJSONArray("to").strings(),
            cc = o.optJSONArray("cc").strings(),
            subject = o.optString("s"),
            date = o.optLong("d").takeIf { it > 0 }?.let { Date(it) },
            seen = o.optBoolean("seen"),
            flagged = o.optBoolean("flag"),
            hasAttachments = o.optBoolean("att"),
            messageId = o.optString("mid").ifBlank { null },
            inReplyTo = o.optString("irt").ifBlank { null },
            references = o.optJSONArray("refs").strings(),
            unsubscribe = o.optJSONArray("unsub").strings().mapNotNull { UnsubscribeTarget.decode(it) },
            labels = o.optJSONArray("lb").strings(),
        )
    }
}

data class Attachment(
    /** Path of indices into the MIME tree, e.g. "1.2". */
    val partPath: String,
    val name: String,
    val mime: String,
    val size: Long,
) {
    fun toJson(): JSONObject = JSONObject().put("p", partPath).put("n", name).put("m", mime).put("s", size)

    companion object {
        fun fromJson(o: JSONObject) = Attachment(o.getString("p"), o.getString("n"), o.optString("m"), o.optLong("s"))
    }
}

data class MailBody(
    val html: String?,
    val text: String?,
    /** Header targets first, then links found in the body. */
    val unsubscribe: List<UnsubscribeTarget>,
    val attachments: List<Attachment>,
) {
    /** Readable snippet: prefers the HTML version, hides tracking links and divider lines. */
    val preview: String by lazy {
        val src = html?.let { htmlToText(it) } ?: text ?: ""
        cleanPreview(src).take(600)
    }

    fun toJson(): JSONObject = JSONObject()
        .put("h", html ?: JSONObject.NULL).put("t", text ?: JSONObject.NULL)
        .put("unsub", JSONArray(unsubscribe.map { it.encode() }))
        .put("lb", JSONArray(labels))
        .put("att", JSONArray(attachments.map { it.toJson() }))

    companion object {
        fun fromJson(o: JSONObject) = MailBody(
            html = if (o.isNull("h")) null else o.getString("h"),
            text = if (o.isNull("t")) null else o.getString("t"),
            unsubscribe = o.optJSONArray("unsub").strings().mapNotNull { UnsubscribeTarget.decode(it) },
            attachments = o.optJSONArray("att")?.let { a -> (0 until a.length()).map { Attachment.fromJson(a.getJSONObject(it)) } }
                ?: emptyList(),
        )
    }
}

/** Result of an incremental sync: new messages + current flags of the ones we know (uid → seen, flagged). */
data class SyncResult(
    val newItems: List<MailSummary>,
    val flags: Map<Long, Pair<Boolean, Boolean>>,
    /** Fresh Gmail labels for known messages; null = not fetched (keep cached ones). */
    val labels: Map<Long, List<String>>? = null,
)

/** Apply a sync to a cached listing: add new, drop vanished, refresh read/star state. */
fun CachedList.merged(r: SyncResult): CachedList {
    val kept = items.mapNotNull { m ->
        val f = r.flags[m.uid] ?: return@mapNotNull null // deleted/moved elsewhere
        val lb = r.labels?.get(m.uid) ?: m.labels
        if (m.seen == f.first && m.flagged == f.second && m.labels == lb) m
        else m.copy(seen = f.first, flagged = f.second, labels = lb)
    }
    val all = (r.newItems + kept).distinctBy { it.uid }.sortedByDescending { it.date }
    return copy(items = all)
}

/** One page of a folder listing. */
data class Page(val uidValidity: Long, val items: List<MailSummary>, val hasMore: Boolean)

/** Attachment bytes ready to send. */
class OutAttachment(val name: String, val mime: String, val bytes: ByteArray)

data class OutgoingMail(
    val to: String,
    val cc: String,
    val bcc: String,
    val subject: String,
    val body: String,
    val inReplyTo: String?,
    val references: List<String>,
    val attachments: List<OutAttachment>,
)

internal fun JSONArray?.strings(): List<String> =
    if (this == null) emptyList() else (0 until length()).map { getString(it) }

private val urlInText = Regex("""https?://([^/\s<>"]+)[^\s<>"]*""")

/** Collapse whitespace, drop "=====" / "-----" rule lines, shorten URLs to their domain. */
internal fun cleanPreview(src: String): String = src
    .lines()
    .map { it.trim() }
    .filterNot { it.isEmpty() || it.all { c -> c in "=-_*~#.·•|" || c.isWhitespace() } }
    .joinToString(" ")
    .replace(urlInText) { m -> if (m.value.length > 40) "[" + m.groupValues[1].removePrefix("www.") + "]" else m.value }
    .replace(Regex("[=\\-_*]{4,}"), " ")
    .replace(Regex("\\s+"), " ")
    .trim()

/** HTML → readable text (entities decoded, styles/scripts dropped). */
internal fun htmlToText(html: String): String {
    val stripped = html
        .replace(Regex("(?is)<(style|script|head|title)[^>]*>.*?</\\1>"), " ")
        .replace(Regex("(?is)<!--.*?-->"), " ")
    return android.text.Html.fromHtml(stripped, android.text.Html.FROM_HTML_MODE_COMPACT).toString()
        .replace('\uFFFC', ' ') // image placeholders
}
