package app.swipemail.mail

import android.content.Context
import android.util.Base64
import app.swipemail.data.Account
import app.swipemail.data.AccountStore
import app.swipemail.data.AuthType
import com.sun.mail.imap.IMAPFolder
import com.sun.mail.imap.IMAPStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.Date
import java.util.Properties
import java.util.concurrent.ConcurrentHashMap
import javax.mail.AuthenticationFailedException
import javax.mail.FetchProfile
import javax.mail.Flags
import javax.mail.Folder
import javax.mail.Message
import javax.mail.MessagingException
import javax.mail.Multipart
import javax.mail.Part
import javax.mail.Session
import javax.mail.UIDFolder
import javax.mail.internet.InternetAddress
import javax.mail.internet.MimeMessage
import javax.mail.internet.MimeUtility

data class MailSummary(
    val accountId: String,
    val uid: Long,
    val fromName: String,
    val fromAddress: String,
    val subject: String,
    val date: Date?,
    val seen: Boolean,
    val messageId: String?,
    val unsubscribe: List<UnsubscribeTarget>,
) {
    val key: String get() = "$accountId:$uid"
}

data class MailFolder(
    /** IMAP name used for MOVE, e.g. "Work/Clients" or "[Gmail]/Spam". */
    val fullName: String,
    /** Last path segment for display. */
    val name: String,
    /** Parent path for display ("" for top level). */
    val path: String,
    /** "archive", "junk" or null. */
    val special: String?,
)

data class MailBody(
    val html: String?,
    val text: String?,
    val to: String,
    val cc: String,
    /** Header targets first, then links found in the body. */
    val unsubscribe: List<UnsubscribeTarget>,
) {
    val preview: String by lazy {
        val src = text ?: html?.let { htmlToText(it) } ?: ""
        src.replace(Regex("\\s+"), " ").trim().take(400)
    }
}

internal fun htmlToText(html: String): String = html
    .replace(Regex("(?is)<(style|script|head)[^>]*>.*?</\\1>"), " ")
    .replace(Regex("(?i)<br\\s*/?>|</p>|</div>|</tr>"), "\n")
    .replace(Regex("<[^>]+>"), " ")
    .replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
    .replace("&quot;", "\"").replace("&#39;", "'")

/**
 * IMAP + SMTP over Jakarta (Android) Mail. One cached, connected IMAPStore per account,
 * serialized with a mutex. OAuth accounts authenticate with XOAUTH2.
 */
class MailClient(private val context: Context, private val accounts: AccountStore) {

    private val stores = ConcurrentHashMap<String, IMAPStore>()
    private val locks = ConcurrentHashMap<String, Mutex>()
    private val trashNames = ConcurrentHashMap<String, String>()
    private val sentNames = ConcurrentHashMap<String, String>()

    private fun lock(a: Account) = locks.getOrPut(a.id) { Mutex() }

    private suspend fun secret(a: Account): String = when (a.authType) {
        AuthType.PASSWORD -> accounts.password(a.id) ?: error("No password stored for ${a.email}")
        AuthType.GOOGLE_OAUTH -> GoogleAuth.token(context, a.email)
    }

    // --- IMAP ---------------------------------------------------------------

    private fun imapSession(a: Account): Pair<Session, String> {
        val proto = if (a.imapPort == 143) "imap" else "imaps"
        val p = Properties()
        p["mail.store.protocol"] = proto
        p["mail.$proto.host"] = a.imapHost
        p["mail.$proto.port"] = a.imapPort.toString()
        p["mail.$proto.connectiontimeout"] = "15000"
        p["mail.$proto.timeout"] = "30000"
        p["mail.$proto.writetimeout"] = "30000"
        // Reading a body for preview must not mark the message as read.
        p["mail.$proto.peek"] = "true"
        if (proto == "imap") {
            p["mail.imap.starttls.enable"] = "true"
            p["mail.imap.starttls.required"] = "true"
        } else {
            p["mail.imaps.ssl.checkserveridentity"] = "true"
        }
        if (a.authType == AuthType.GOOGLE_OAUTH) {
            p["mail.$proto.auth.mechanisms"] = "XOAUTH2"
        }
        return Session.getInstance(p) to proto
    }

    private suspend fun connect(a: Account): IMAPStore {
        stores[a.id]?.let { if (it.isConnected) return it }
        val (session, proto) = imapSession(a)
        var pass = secret(a)
        val store = session.getStore(proto) as IMAPStore
        try {
            store.connect(a.imapHost, a.imapPort, a.username, pass)
        } catch (e: AuthenticationFailedException) {
            if (a.authType != AuthType.GOOGLE_OAUTH) throw e
            // Cached token may have expired server-side; mint a fresh one once.
            GoogleAuth.invalidate(context, pass)
            pass = secret(a)
            store.connect(a.imapHost, a.imapPort, a.username, pass)
        }
        stores[a.id] = store
        return store
    }

    private suspend fun <T> withStore(a: Account, block: (IMAPStore) -> T): T =
        withContext(Dispatchers.IO) {
            lock(a).withLock {
                val store = connect(a)
                try {
                    block(store)
                } catch (e: MessagingException) {
                    // Dropped connection (sleep, network change): reconnect once and retry.
                    if (e is AuthenticationFailedException) throw e
                    runCatching { store.close() }
                    stores.remove(a.id)
                    block(connect(a))
                }
            }
        }

    /** Verify credentials without keeping anything. */
    suspend fun test(a: Account) {
        withStore(a) { it.getFolder("INBOX").exists() }
    }

    suspend fun fetchInbox(a: Account, limit: Int = 60): List<MailSummary> = withStore(a) { store ->
        val f = store.getFolder("INBOX") as IMAPFolder
        f.open(Folder.READ_ONLY)
        try {
            val count = f.messageCount
            if (count == 0) return@withStore emptyList()
            val msgs = f.getMessages(maxOf(1, count - limit + 1), count)
            val fp = FetchProfile().apply {
                add(FetchProfile.Item.ENVELOPE)
                add(FetchProfile.Item.FLAGS)
                add(UIDFolder.FetchProfileItem.UID)
                add("List-Unsubscribe")
            }
            f.fetch(msgs, fp)
            msgs.filterNot { it.isSet(Flags.Flag.DELETED) }.map { m ->
                val from = m.from?.firstOrNull() as? InternetAddress
                MailSummary(
                    accountId = a.id,
                    uid = f.getUID(m),
                    fromName = from?.personal?.takeIf { it.isNotBlank() } ?: from?.address ?: "(unknown)",
                    fromAddress = from?.address ?: "",
                    subject = m.subject?.takeIf { it.isNotBlank() } ?: "(no subject)",
                    date = m.receivedDate ?: m.sentDate,
                    seen = m.isSet(Flags.Flag.SEEN),
                    messageId = (m as? MimeMessage)?.messageID,
                    unsubscribe = Unsubscribe.fromHeaders(m.getHeader("List-Unsubscribe")?.toList().orEmpty()),
                )
            }.sortedByDescending { it.date }
        } finally {
            if (f.isOpen) f.close(false)
        }
    }

    suspend fun loadBody(a: Account, uid: Long): MailBody = withStore(a) { store ->
        val f = store.getFolder("INBOX") as IMAPFolder
        f.open(Folder.READ_ONLY)
        try {
            val m = f.getMessageByUID(uid) ?: error("Message no longer exists")
            val parts = Parts()
            walk(m, parts)
            var html = parts.html
            if (html != null && parts.inline.isNotEmpty()) {
                parts.inline.forEach { (cid, dataUri) -> html = html!!.replace("cid:$cid", dataUri) }
            }
            val header = Unsubscribe.fromHeaders(m.getHeader("List-Unsubscribe")?.toList().orEmpty())
            val fromBody = if (header.none { it is UnsubscribeTarget.Web } && html != null) Unsubscribe.fromHtml(html!!) else emptyList()
            MailBody(
                html = html,
                text = parts.text,
                to = m.getRecipients(Message.RecipientType.TO)?.joinToString { it.toString() }.orEmpty(),
                cc = m.getRecipients(Message.RecipientType.CC)?.joinToString { it.toString() }.orEmpty(),
                unsubscribe = (header + fromBody).distinct(),
            )
        } finally {
            if (f.isOpen) f.close(false)
        }
    }

    private class Parts {
        var html: String? = null
        var text: String? = null
        val inline = mutableMapOf<String, String>()
    }

    private fun walk(p: Part, out: Parts) {
        when {
            p.isMimeType("multipart/*") -> {
                val mp = p.content as Multipart
                for (i in 0 until mp.count) walk(mp.getBodyPart(i), out)
            }
            p.isMimeType("message/rfc822") -> Unit
            Part.ATTACHMENT.equals(p.disposition, ignoreCase = true) -> Unit
            p.isMimeType("text/html") && out.html == null -> { out.html = p.content as? String }
            p.isMimeType("text/plain") && out.text == null -> { out.text = p.content as? String }
            p.isMimeType("image/*") -> {
                val cid = (p as? javax.mail.internet.MimeBodyPart)?.contentID?.trim('<', '>') ?: return
                if (p.size > 1_500_000) return
                val bytes = p.inputStream.use { it.readBytes() }
                val type = p.contentType.substringBefore(';').trim()
                out.inline[cid] = "data:$type;base64," + Base64.encodeToString(bytes, Base64.NO_WRAP)
            }
        }
    }

    suspend fun markSeen(a: Account, uid: Long, seen: Boolean = true) {
        withStore(a) { store ->
            val f = store.getFolder("INBOX") as IMAPFolder
            f.open(Folder.READ_WRITE)
            try {
                f.getMessageByUID(uid)?.setFlag(Flags.Flag.SEEN, seen)
            } finally {
                if (f.isOpen) f.close(false)
            }
        }
    }

    /** Move to the account's Trash (found via SPECIAL-USE), or flag+expunge if there is none. */
    suspend fun delete(a: Account, uid: Long) {
        withStore(a) { store ->
            val f = store.getFolder("INBOX") as IMAPFolder
            f.open(Folder.READ_WRITE)
            try {
                val m = f.getMessageByUID(uid) ?: return@withStore
                val trash = specialFolder(store, a, "\\Trash", trashNames,
                    listOf("[Gmail]/Trash", "[Google Mail]/Trash", "Trash", "Deleted Items", "Deleted Messages", "INBOX.Trash"))
                if (trash != null) {
                    try {
                        f.moveMessages(arrayOf(m), trash)
                    } catch (_: MessagingException) {
                        f.copyMessages(arrayOf(m), trash)
                        m.setFlag(Flags.Flag.DELETED, true)
                    }
                } else {
                    m.setFlag(Flags.Flag.DELETED, true)
                }
            } finally {
                if (f.isOpen) f.close(true) // expunge
            }
        }
    }

    /**
     * Folders a message can be filed into: everything selectable except INBOX and the
     * system folders (Trash, Sent, Drafts, All Mail, Starred, Important). Archive and Junk stay.
     */
    suspend fun listFolders(a: Account): List<MailFolder> = withStore(a) { store ->
        val hidden = setOf("\\trash", "\\sent", "\\drafts", "\\all", "\\flagged", "\\important", "\\noselect", "\\nonexistent")
        store.defaultFolder.list("*").mapNotNull { f ->
            val attrs = (f as? IMAPFolder)?.attributes.orEmpty().map { it.lowercase() }
            if (f.fullName.equals("INBOX", true)) return@mapNotNull null
            if (attrs.any { it in hidden }) return@mapNotNull null
            if ((runCatching { f.type }.getOrDefault(0) and Folder.HOLDS_MESSAGES) == 0) return@mapNotNull null
            val sep = runCatching { f.separator }.getOrDefault('/')
            MailFolder(
                fullName = f.fullName,
                name = f.fullName.substringAfterLast(sep).removePrefix("[Gmail]").ifBlank { f.fullName },
                path = f.fullName.substringBeforeLast(sep, "").removePrefix("[Gmail]").removePrefix("INBOX").trim(sep),
                special = when {
                    "\\archive" in attrs -> "archive"
                    "\\junk" in attrs -> "junk"
                    else -> null
                },
            )
        }.sortedWith(compareBy({ it.special == null }, { it.fullName.lowercase() }))
    }

    /** Move a message from INBOX into [folderName]. */
    suspend fun moveTo(a: Account, uid: Long, folderName: String) {
        withStore(a) { store ->
            val f = store.getFolder("INBOX") as IMAPFolder
            f.open(Folder.READ_WRITE)
            try {
                val m = f.getMessageByUID(uid) ?: return@withStore
                val target = store.getFolder(folderName)
                if (!target.exists()) throw MessagingException("Folder \"$folderName\" no longer exists")
                try {
                    f.moveMessages(arrayOf(m), target)
                } catch (_: MessagingException) {
                    f.copyMessages(arrayOf(m), target)
                    m.setFlag(Flags.Flag.DELETED, true)
                }
            } finally {
                if (f.isOpen) f.close(true)
            }
        }
    }

    /** Create a top-level folder (a label on Gmail). Returns its full name. */
    suspend fun createFolder(a: Account, name: String): String = withStore(a) { store ->
        val f = store.getFolder(name.trim())
        if (!f.exists() && !f.create(Folder.HOLDS_MESSAGES)) {
            throw MessagingException("Server refused to create \"$name\"")
        }
        f.fullName
    }

    private fun specialFolder(
        store: IMAPStore, a: Account, attr: String,
        cache: MutableMap<String, String>, fallbacks: List<String>,
    ): Folder? {
        cache[a.id]?.let { return store.getFolder(it) }
        val all = store.defaultFolder.list("*")
        val found = all.firstOrNull { (it as? IMAPFolder)?.attributes?.any { at -> at.equals(attr, true) } == true }
            ?: fallbacks.firstNotNullOfOrNull { name -> all.firstOrNull { it.fullName.equals(name, true) } }
        found?.let { cache[a.id] = it.fullName }
        return found
    }

    // --- SMTP ---------------------------------------------------------------

    suspend fun send(
        a: Account,
        to: String,
        cc: String,
        subject: String,
        body: String,
        inReplyTo: String? = null,
    ) = withContext(Dispatchers.IO) {
        val p = Properties()
        p["mail.smtp.host"] = a.smtpHost
        p["mail.smtp.port"] = a.smtpPort.toString()
        p["mail.smtp.auth"] = "true"
        p["mail.smtp.connectiontimeout"] = "15000"
        p["mail.smtp.timeout"] = "30000"
        if (a.smtpPort == 465) {
            p["mail.smtp.ssl.enable"] = "true"
        } else {
            p["mail.smtp.starttls.enable"] = "true"
            p["mail.smtp.starttls.required"] = "true"
        }
        if (a.authType == AuthType.GOOGLE_OAUTH) {
            p["mail.smtp.auth.mechanisms"] = "XOAUTH2"
        }
        val session = Session.getInstance(p)
        val msg = MimeMessage(session).apply {
            setFrom(InternetAddress(a.email, a.displayName.takeIf { it != a.email }, "UTF-8"))
            setRecipients(Message.RecipientType.TO, InternetAddress.parse(to, false))
            if (cc.isNotBlank()) setRecipients(Message.RecipientType.CC, InternetAddress.parse(cc, false))
            setSubject(subject, "UTF-8")
            setText(body, "UTF-8")
            sentDate = Date()
            if (inReplyTo != null) {
                setHeader("In-Reply-To", inReplyTo)
                setHeader("References", inReplyTo)
            }
            saveChanges()
        }
        var pass = secret(a)
        val t = session.getTransport("smtp")
        try {
            try {
                t.connect(a.smtpHost, a.smtpPort, a.username, pass)
            } catch (e: AuthenticationFailedException) {
                if (a.authType != AuthType.GOOGLE_OAUTH) throw e
                GoogleAuth.invalidate(context, pass)
                pass = secret(a)
                t.connect(a.smtpHost, a.smtpPort, a.username, pass)
            }
            t.sendMessage(msg, msg.allRecipients)
        } finally {
            runCatching { t.close() }
        }
        // Gmail stores sent mail itself. Other servers need an explicit copy in Sent.
        if (!a.isGmail) runCatching { appendToSent(a, msg) }
    }

    private suspend fun appendToSent(a: Account, msg: MimeMessage) {
        withStore(a) { store ->
            val sent = specialFolder(store, a, "\\Sent", sentNames,
                listOf("Sent", "Sent Items", "Sent Messages", "INBOX.Sent")) ?: return@withStore
            msg.setFlag(Flags.Flag.SEEN, true)
            sent.appendMessages(arrayOf(msg))
        }
    }

    fun disconnect(accountId: String) {
        stores.remove(accountId)?.let { runCatching { it.close() } }
        trashNames.remove(accountId)
        sentNames.remove(accountId)
    }

    companion object {
        fun decodeHeader(s: String): String = runCatching { MimeUtility.decodeText(s) }.getOrDefault(s)
    }
}
