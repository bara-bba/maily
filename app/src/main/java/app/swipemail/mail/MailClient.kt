package app.swipemail.mail

import android.content.Context
import android.util.Base64
import app.swipemail.data.Account
import app.swipemail.data.AccountStore
import app.swipemail.data.AuthType
import com.sun.mail.imap.IMAPFolder
import com.sun.mail.imap.IMAPStore
import com.sun.mail.util.MailConnectException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.Date
import java.util.Properties
import java.util.concurrent.ConcurrentHashMap
import javax.activation.DataHandler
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
import javax.mail.URLName
import javax.mail.internet.InternetAddress
import javax.mail.internet.MimeBodyPart
import javax.mail.internet.MimeMessage
import javax.mail.internet.MimeMultipart
import javax.mail.internet.MimeUtility
import javax.mail.search.BodyTerm
import javax.mail.search.FromStringTerm
import javax.mail.search.OrTerm
import javax.mail.search.RecipientStringTerm
import javax.mail.search.SearchTerm
import javax.mail.search.SubjectTerm
import javax.mail.util.ByteArrayDataSource

/** True when the failure is "no network / server unreachable", not a real server error. */
fun Throwable.isOffline(): Boolean {
    var t: Throwable? = this
    while (t != null) {
        if (t is MailConnectException || t is java.net.UnknownHostException || t is java.net.SocketTimeoutException ||
            t is java.net.ConnectException || t is java.net.NoRouteToHostException || t is javax.net.ssl.SSLException ||
            t is javax.mail.StoreClosedException || t is javax.mail.FolderClosedException
        ) return true
        if (t is IOException && t !is javax.mail.internet.ParseException) return true
        if (t is IllegalStateException && t.message.orEmpty().contains("closed", ignoreCase = true)) return true
        // Server/connection drops that arrive as plain text (e.g. "* BYE … SocketException: …connection abort").
        val m = t.message.orEmpty()
        if (listOf("SocketException", "connection abort", "Connection reset", "Broken pipe", "timed out",
                "SocketTimeout", "Connection closed", "* BYE").any { m.contains(it, ignoreCase = true) }
        ) return true
        t = t.cause
    }
    return false
}

/**
 * IMAP + SMTP over Jakarta (Android) Mail. One cached, connected IMAPStore per account,
 * serialized with a mutex. OAuth accounts authenticate with XOAUTH2.
 */
class MailClient(private val context: Context, private val accounts: AccountStore) {

    private val stores = ConcurrentHashMap<String, IMAPStore>()
    private val connectLocks = ConcurrentHashMap<String, Mutex>()
    private val permits = ConcurrentHashMap<String, Semaphore>()
    private val folderCache = ConcurrentHashMap<String, List<MailFolder>>()

    private fun connectLock(a: Account) = connectLocks.getOrPut(a.id) { Mutex() }
    private fun permits(a: Account) = permits.getOrPut(a.id) { Semaphore(PARALLEL) }

    private suspend fun connectShared(a: Account): IMAPStore = connectLock(a).withLock { connect(a) }

    private suspend fun secret(a: Account): String = when (a.authType) {
        AuthType.PASSWORD -> accounts.password(a.id) ?: error("No password stored for ${a.email}")
        AuthType.GOOGLE_OAUTH -> GoogleAuth.token(context, a.email)
    }

    // --- Connection --------------------------------------------------------

    private fun imapSession(a: Account): Pair<Session, String> {
        val proto = if (a.imapPort == 143) "imap" else "imaps"
        val p = Properties()
        p["mail.store.protocol"] = proto
        p["mail.$proto.host"] = a.imapHost
        p["mail.$proto.port"] = a.imapPort.toString()
        p["mail.$proto.connectiontimeout"] = "20000"
        p["mail.$proto.timeout"] = "40000"
        p["mail.$proto.writetimeout"] = "40000"
        // Reading a body must not mark the message as read.
        p["mail.$proto.peek"] = "true"
        // Fetch each part in one request instead of 16 KB chunks (huge win on mobile latency).
        p["mail.$proto.partialfetch"] = "false"
        // Race IPv6/IPv4 addresses instead of trying only the first (broken IPv6 on mobile data).
        p["mail.$proto.socketFactory"] = racing
        p["mail.$proto.socketFactory.fallback"] = "false"
        // Pooled connections idle for 30 s are re-checked before reuse.
        p["mail.$proto.connectionpooltimeout"] = "30000"
        // Each open folder gets its own connection, so several requests can run at once.
        p["mail.$proto.connectionpoolsize"] = "$PARALLEL"
        if (proto == "imap") {
            p["mail.imap.starttls.enable"] = "true"
            p["mail.imap.starttls.required"] = "true"
        } else {
            p["mail.imaps.ssl.checkserveridentity"] = "true"
        }
        if (a.authType == AuthType.GOOGLE_OAUTH) p["mail.$proto.auth.mechanisms"] = "XOAUTH2"
        return Session.getInstance(p) to proto
    }

    private suspend fun connect(a: Account): IMAPStore {
        stores[a.id]?.let { if (it.isConnected) return it }
        val (session, proto) = imapSession(a)
        // Gmail: a store that can also fetch X-GM-LABELS (label chips in the list). Built directly:
        // the mail.imaps.class property is ignored for classes without a registered Provider.
        val store = if (a.isGmail && proto == "imaps") GmailLabelStore(session, URLName(proto, null, -1, null, null, null))
        else session.getStore(proto) as IMAPStore
        var pass = secret(a)
        var attempt = 0
        while (true) {
            try {
                store.connect(a.imapHost, a.imapPort, a.username, pass)
                break
            } catch (e: AuthenticationFailedException) {
                if (a.authType != AuthType.GOOGLE_OAUTH || attempt > 0) throw e
                GoogleAuth.invalidate(context, pass) // cached token expired: mint a fresh one once
                pass = secret(a)
            } catch (e: MessagingException) {
                if (!e.isOffline() || attempt >= 1) throw e
                delay(1500) // flaky mobile network: one quick retry
            }
            attempt++
        }
        stores[a.id] = store
        return store
    }

    /** Up to [PARALLEL] requests per account at once, sharing one logged-in store. */
    private suspend fun <T> withStore(a: Account, block: (IMAPStore) -> T): T =
        withContext(Dispatchers.IO) {
            permits(a).withPermit {
                val store = connectShared(a)
                try {
                    block(store)
                } catch (e: Exception) {
                    // Only a dropped connection (sleep, network change) is worth one reconnect + retry.
                    // "Closed folder" arrives as IllegalStateException when the socket died mid-operation.
                    if (e !is MessagingException && e !is IllegalStateException) throw e
                    if (e is AuthenticationFailedException) throw e
                    if (e is MessagingException && store.isConnected && !e.isOffline()) throw e
                    connectLock(a).withLock {
                        if (stores[a.id] === store) {
                            stores.remove(a.id)
                            runCatching { store.close() }
                        }
                    }
                    block(connectShared(a))
                }
            }
        }

    private inline fun <T> IMAPStore.inFolder(name: String, mode: Int, block: (IMAPFolder) -> T): T {
        val f = getFolder(name) as IMAPFolder
        f.open(mode)
        try {
            return block(f)
        } finally {
            if (f.isOpen) runCatching { f.close(mode == Folder.READ_WRITE) }
        }
    }

    /** Verify credentials. */
    suspend fun test(a: Account) {
        withStore(a) { it.getFolder("INBOX").exists() }
    }

    fun disconnect(accountId: String) {
        stores.remove(accountId)?.let { runCatching { it.close() } }
        folderCache.remove(accountId)
    }

    /**
     * Throw away every open connection (they die silently when the phone changes network or
     * sleeps). The next request reconnects on the current network. Folder lists are kept.
     */
    fun dropConnections() {
        val old = stores.values.toList()
        stores.clear()
        Thread { old.forEach { runCatching { it.close() } } }.apply { isDaemon = true; start() }
    }

    /** Drop one account's connections (keeps its folder list). */
    fun dropConnection(accountId: String) {
        stores.remove(accountId)?.let { s -> Thread { runCatching { s.close() } }.apply { isDaemon = true; start() } }
    }

    // --- Folders -----------------------------------------------------------

    suspend fun listFolders(a: Account): List<MailFolder> = withStore(a) { store ->
        val all = store.defaultFolder.list("*")
        val byName = mapOf(
            FolderRole.SENT to listOf("sent", "sent items", "sent messages", "sent mail", "inbox.sent", "posta inviata"),
            FolderRole.DRAFTS to listOf("drafts", "inbox.drafts", "bozze"),
            FolderRole.TRASH to listOf("trash", "deleted items", "deleted messages", "inbox.trash", "cestino"),
            FolderRole.JUNK to listOf("junk", "spam", "junk e-mail", "inbox.junk", "inbox.spam"),
            FolderRole.ARCHIVE to listOf("archive", "archives", "inbox.archive", "archivio"),
        )
        val found = mutableSetOf<FolderRole>()
        val list = all.mapNotNull { f ->
            val attrs = (f as? IMAPFolder)?.attributes.orEmpty().map { it.lowercase() }
            if ("\\noselect" in attrs || "\\nonexistent" in attrs) return@mapNotNull null
            if ((runCatching { f.type }.getOrDefault(0) and Folder.HOLDS_MESSAGES) == 0) return@mapNotNull null
            val role = when {
                f.fullName.equals("INBOX", true) -> FolderRole.INBOX
                "\\sent" in attrs -> FolderRole.SENT
                "\\drafts" in attrs -> FolderRole.DRAFTS
                "\\trash" in attrs -> FolderRole.TRASH
                "\\junk" in attrs -> FolderRole.JUNK
                "\\archive" in attrs -> FolderRole.ARCHIVE
                "\\all" in attrs -> FolderRole.ALL
                "\\flagged" in attrs -> FolderRole.FLAGGED
                "\\important" in attrs -> FolderRole.IMPORTANT
                else -> FolderRole.NONE
            }
            found += role
            val sep = runCatching { f.separator }.getOrDefault('/')
            MailFolder(
                fullName = f.fullName,
                name = f.fullName.substringAfterLast(sep).ifBlank { f.fullName },
                path = f.fullName.substringBeforeLast(sep, "").removePrefix("[Gmail]").removePrefix("[Google Mail]")
                    .removePrefix("INBOX").trim(sep),
                role = role,
            )
        }.map { mf ->
            // Servers without SPECIAL-USE: guess roles from common names.
            if (mf.role != FolderRole.NONE) mf else {
                val n = mf.fullName.lowercase()
                val guess = byName.entries.firstOrNull { (role, names) -> role !in found && n in names }?.key
                if (guess != null) { found += guess; mf.copy(role = guess) } else mf
            }
        }.sortedWith(compareBy({ it.role.ordinal }, { it.fullName.lowercase() }))
        folderCache[a.id] = list
        list
    }

    private suspend fun folders(a: Account): List<MailFolder> = folderCache[a.id] ?: listFolders(a)

    suspend fun folderFor(a: Account, role: FolderRole): MailFolder? = folders(a).firstOrNull { it.role == role }

    suspend fun createFolder(a: Account, name: String): MailFolder {
        val full = withStore(a) { store ->
            val f = store.getFolder(name.trim())
            if (!f.exists() && !f.create(Folder.HOLDS_MESSAGES)) {
                throw MessagingException("Server refused to create \"$name\"")
            }
            f.fullName
        }
        folderCache.remove(a.id)
        return MailFolder(full, name.trim(), "", FolderRole.NONE)
    }

    // --- Listing -----------------------------------------------------------

    private val headerNames = arrayOf("List-Unsubscribe", "References", "In-Reply-To")

    private fun fetchProfile() = FetchProfile().apply {
        add(FetchProfile.Item.ENVELOPE)
        add(FetchProfile.Item.FLAGS)
        add(FetchProfile.Item.CONTENT_INFO)
        add(UIDFolder.FetchProfileItem.UID)
        headerNames.forEach { add(it) }
    }

    private fun summarize(a: Account, folder: String, f: IMAPFolder, m: Message): MailSummary {
        val from = m.from?.firstOrNull() as? InternetAddress
        val refs = m.getHeader("References")?.joinToString(" ").orEmpty()
        return MailSummary(
            accountId = a.id,
            folder = folder,
            uid = f.getUID(m),
            fromName = from?.personal?.takeIf { it.isNotBlank() } ?: from?.address ?: "(unknown)",
            fromAddress = from?.address ?: "",
            to = m.getRecipients(Message.RecipientType.TO)?.map { it.toUnicodeString() }.orEmpty(),
            cc = m.getRecipients(Message.RecipientType.CC)?.map { it.toUnicodeString() }.orEmpty(),
            subject = m.subject?.takeIf { it.isNotBlank() } ?: "(no subject)",
            date = m.receivedDate ?: m.sentDate,
            seen = m.isSet(Flags.Flag.SEEN),
            flagged = m.isSet(Flags.Flag.FLAGGED),
            hasAttachments = runCatching { m.isMimeType("multipart/mixed") }.getOrDefault(false),
            messageId = (m as? MimeMessage)?.messageID?.trim(),
            inReplyTo = m.getHeader("In-Reply-To")?.firstOrNull()?.let { Regex("<[^>]+>").find(it)?.value },
            references = Regex("<[^>]+>").findAll(refs).map { it.value }.toList(),
            unsubscribe = Unsubscribe.fromHeaders(m.getHeader("List-Unsubscribe")?.toList().orEmpty()),
        )
    }

    /** Attach Gmail labels to [items] (no-op for other servers or if the fetch fails). */
    private fun withLabels(a: Account, f: IMAPFolder, items: List<MailSummary>): List<MailSummary> {
        if (!a.isGmail || items.isEmpty()) return items
        val lb = runCatching { f.gmailLabels(uidSet(items.map { it.uid })) }.getOrNull() ?: return items
        return items.map { m -> lb[m.uid]?.let { m.copy(labels = it) } ?: m }
    }

    private fun javax.mail.Address.toUnicodeString(): String =
        (this as? InternetAddress)?.toUnicodeString() ?: toString()

    /**
     * Newest page of [folder], or the page just older than [beforeUid].
     */
    suspend fun fetchPage(a: Account, folder: String, beforeUid: Long? = null, pageSize: Int = 50): Page =
        withStore(a) { store ->
            store.inFolder(folder, Folder.READ_ONLY) { f ->
                val count = f.messageCount
                var end = count
                if (beforeUid != null) {
                    val anchor = f.getMessageByUID(beforeUid)
                    end = if (anchor != null) anchor.messageNumber - 1 else {
                        f.getMessagesByUID(1, beforeUid - 1).lastOrNull()?.messageNumber ?: 0
                    }
                }
                if (end <= 0) return@inFolder Page(f.uidValidity, emptyList(), false)
                val start = maxOf(1, end - pageSize + 1)
                val msgs = f.getMessages(start, end)
                f.fetch(msgs, fetchProfile())
                val items = msgs.filterNot { it.isExpunged || it.isSet(Flags.Flag.DELETED) }
                    .map { summarize(a, folder, f, it) }
                    .sortedByDescending { it.date }
                Page(f.uidValidity, withLabels(a, f, items), start > 1)
            }
        }

    /** Server-side search over sender, recipients, subject and body. Newest [limit] matches. */
    suspend fun search(a: Account, folder: String, query: String, limit: Int = 100): List<MailSummary> =
        withStore(a) { store ->
            store.inFolder(folder, Folder.READ_ONLY) { f ->
                val q = query.trim()
                val term: SearchTerm = OrTerm(
                    arrayOf(
                        FromStringTerm(q), SubjectTerm(q),
                        RecipientStringTerm(Message.RecipientType.TO, q), BodyTerm(q),
                    )
                )
                val hits = f.search(term).sortedBy { it.messageNumber }.takeLast(limit).toTypedArray()
                f.fetch(hits, fetchProfile())
                withLabels(a, f, hits.map { summarize(a, folder, f, it) }.sortedByDescending { it.date })
            }
        }

    /**
     * Incremental sync against what we already have (UIDs [knownMin]..[knownMax]):
     * full headers only for messages newer than [knownMax], and just FLAGS for the known range
     * (cheap; also reveals messages deleted elsewhere). Null = cache unusable, do a full page.
     */
    suspend fun sync(a: Account, folder: String, uidValidity: Long, knownMin: Long, knownMax: Long): SyncResult? =
        withStore(a) { store ->
            store.inFolder(folder, Folder.READ_ONLY) { f ->
                if (f.uidValidity != uidValidity) return@inFolder null
                val top = f.uidNext - 1
                val fresh = if (top > knownMax) {
                    val msgs = f.getMessagesByUID(knownMax + 1, UIDFolder.LASTUID).filter { f.getUID(it) > knownMax }
                    if (msgs.size > 200) return@inFolder null // far behind: a fresh page is cheaper
                    val arr = msgs.toTypedArray()
                    f.fetch(arr, fetchProfile())
                    withLabels(a, f, arr.filterNot { it.isSet(Flags.Flag.DELETED) }.map { summarize(a, folder, f, it) })
                } else emptyList()
                val known = f.getMessagesByUID(knownMin, knownMax)
                f.fetch(known, FetchProfile().apply { add(FetchProfile.Item.FLAGS); add(UIDFolder.FetchProfileItem.UID) })
                val flags = known.filterNot { it.isExpunged || it.isSet(Flags.Flag.DELETED) }
                    .associate { f.getUID(it) to (it.isSet(Flags.Flag.SEEN) to it.isSet(Flags.Flag.FLAGGED)) }
                // Labels can change on the web too: refresh them for the known range in one command.
                val labels = if (a.isGmail && flags.isNotEmpty())
                    runCatching { f.gmailLabels("$knownMin:$knownMax") }.getOrNull() else null
                SyncResult(fresh, flags, labels)
            }
        }

    // --- Offline archive ---------------------------------------------------------

    /** Folders that make up "all your mail": Gmail's All Mail, or every folder except Trash/Spam/Drafts. */
    suspend fun archiveFolders(a: Account): List<MailFolder> {
        val all = listFolders(a)
        all.firstOrNull { it.role == FolderRole.ALL }?.let { return listOf(it) }
        return all.filter { it.role !in setOf(FolderRole.TRASH, FolderRole.JUNK, FolderRole.DRAFTS, FolderRole.FLAGGED, FolderRole.IMPORTANT) }
    }

    /** (UIDVALIDITY, every UID in the folder). One cheap command, even for 50k messages. */
    suspend fun uidList(a: Account, folder: String): Pair<Long, List<Long>> = withStore(a) { store ->
        store.inFolder(folder, Folder.READ_ONLY) { f ->
            if (f.messageCount == 0) return@inFolder f.uidValidity to emptyList()
            val msgs = f.getMessagesByUID(1, UIDFolder.LASTUID)
            f.uidValidity to msgs.map { f.getUID(it) }
        }
    }

    /** Envelope + flags for the given UIDs (no bodies). */
    suspend fun archiveHeaders(a: Account, folder: String, uids: List<Long>): List<ArchiveHeader> = withStore(a) { store ->
        store.inFolder(folder, Folder.READ_ONLY) { f ->
            val msgs = f.getMessagesByUID(uids.toLongArray()).filterNotNull().toTypedArray()
            f.fetch(msgs, FetchProfile().apply {
                add(FetchProfile.Item.ENVELOPE); add(FetchProfile.Item.FLAGS); add(UIDFolder.FetchProfileItem.UID)
            })
            msgs.filterNot { it.isExpunged }.map { m ->
                val from = m.from?.firstOrNull() as? InternetAddress
                val rcpt: List<javax.mail.Address> = (m.getRecipients(Message.RecipientType.TO)?.toList() ?: emptyList()) +
                    (m.getRecipients(Message.RecipientType.CC)?.toList() ?: emptyList())
                ArchiveHeader(
                    uid = f.getUID(m),
                    messageId = (m as? MimeMessage)?.messageID?.trim(),
                    fromName = from?.personal?.takeIf { it.isNotBlank() } ?: from?.address ?: "",
                    fromAddress = from?.address ?: "",
                    recipients = rcpt.joinToString(", ") { addr -> addr.toUnicodeString() },
                    subject = m.subject.orEmpty(),
                    date = (m.receivedDate ?: m.sentDate)?.time ?: 0L,
                    seen = m.isSet(Flags.Flag.SEEN),
                    flagged = m.isSet(Flags.Flag.FLAGGED),
                )
            }
        }
    }

    /**
     * Plain text of each message for the search index: only the text part is downloaded
     * (never attachments or images). Missing/deleted messages map to "".
     */
    suspend fun archiveText(a: Account, folder: String, uids: List<Long>): Map<Long, String> = withStore(a) { store ->
        store.inFolder(folder, Folder.READ_ONLY) { f ->
            val msgs = f.getMessagesByUID(uids.toLongArray())
            val present = msgs.filterNotNull().toTypedArray()
            f.fetch(present, FetchProfile().apply { add(FetchProfile.Item.CONTENT_INFO); add(UIDFolder.FetchProfileItem.UID) })
            val out = HashMap<Long, String>()
            uids.forEach { out[it] = "" }
            present.forEach { m ->
                val text = runCatching { textOf(m) }.getOrNull().orEmpty()
                out[f.getUID(m)] = cleanPreview(text).take(ARCHIVE_TEXT_CHARS)
            }
            out
        }
    }

    /** First text/plain part, else the HTML converted to text. Skips attachments. */
    private fun textOf(p: Part): String? {
        if (Part.ATTACHMENT.equals(p.disposition, ignoreCase = true)) return null
        if (p.isMimeType("text/plain")) return p.content as? String
        if (p.isMimeType("multipart/*")) {
            val mp = p.content as Multipart
            val parts = (0 until mp.count).map { mp.getBodyPart(it) }
            parts.firstOrNull { it.isMimeType("text/plain") && !Part.ATTACHMENT.equals(it.disposition, true) }
                ?.let { return it.content as? String }
            for (bp in parts) textOf(bp)?.let { return it }
            return null
        }
        if (p.isMimeType("text/html")) return (p.content as? String)?.let { htmlToText(it) }
        return null
    }

    /** New INBOX mail since [sinceUid]. Returns (highest UID seen, new messages). */
    suspend fun newSince(a: Account, sinceUid: Long?): Pair<Long, List<MailSummary>> =
        withStore(a) { store ->
            store.inFolder("INBOX", Folder.READ_ONLY) { f ->
                val top = f.uidNext - 1
                if (sinceUid == null || top <= sinceUid) return@inFolder (maxOf(top, sinceUid ?: 0L)) to emptyList()
                val msgs = f.getMessagesByUID(sinceUid + 1, UIDFolder.LASTUID)
                    .filter { f.getUID(it) > sinceUid }.toTypedArray()
                f.fetch(msgs, fetchProfile())
                top to msgs.map { summarize(a, "INBOX", f, it) }.filterNot { it.seen }
            }
        }

    // --- Bodies & attachments ---------------------------------------------

    suspend fun loadBody(a: Account, folder: String, uid: Long): MailBody = withStore(a) { store ->
        store.inFolder(folder, Folder.READ_ONLY) { f ->
            val remote = f.getMessageByUID(uid) ?: throw MessagingException("Message no longer exists")
            // Normal-size mail: download it in ONE request and parse on the phone, instead of
            // a round trip per part (HTML, text, every inline image). Huge mail: per part.
            val m: Message = if (remote.size in 0..WHOLE_FETCH_LIMIT) {
                val raw = ByteArrayOutputStream(maxOf(remote.size, 1024))
                remote.writeTo(raw)
                MimeMessage(Session.getInstance(Properties()), ByteArrayInputStream(raw.toByteArray()))
            } else remote
            val parts = Parts()
            walk(m, "", parts)
            var html = parts.html
            if (html != null) parts.inline.forEach { (cid, dataUri) -> html = html!!.replace("cid:$cid", dataUri) }
            val header = Unsubscribe.fromHeaders(m.getHeader("List-Unsubscribe")?.toList().orEmpty())
            val fromBody = if (header.none { it is UnsubscribeTarget.Web } && html != null) Unsubscribe.fromHtml(html!!) else emptyList()
            MailBody(html, parts.text, (header + fromBody).distinct(), parts.attachments)
        }
    }

    private class Parts {
        var html: String? = null
        var text: String? = null
        val inline = mutableMapOf<String, String>()
        val attachments = mutableListOf<Attachment>()
    }

    private fun child(path: String, i: Int) = if (path.isEmpty()) "${i + 1}" else "$path.${i + 1}"

    private fun walk(p: Part, path: String, out: Parts) {
        val fileName = runCatching { p.fileName?.let { MimeUtility.decodeText(it) } }.getOrNull()
        val isAttachment = Part.ATTACHMENT.equals(p.disposition, ignoreCase = true) ||
            (fileName != null && !p.isMimeType("text/*") &&
                !(p.isMimeType("image/*") && (p as? MimeBodyPart)?.contentID != null))
        when {
            p.isMimeType("multipart/*") -> {
                val mp = p.content as Multipart
                for (i in 0 until mp.count) walk(mp.getBodyPart(i), child(path, i), out)
            }
            isAttachment || p.isMimeType("message/rfc822") -> {
                out.attachments += Attachment(
                    partPath = path.ifEmpty { "1" },
                    name = fileName ?: if (p.isMimeType("message/rfc822")) "message.eml" else "attachment",
                    mime = p.contentType.substringBefore(';').trim().lowercase(),
                    size = p.size.toLong().coerceAtLeast(0) * 3 / 4, // base64 → bytes, approx
                )
            }
            p.isMimeType("text/html") && out.html == null -> { out.html = p.content as? String }
            p.isMimeType("text/plain") && out.text == null -> { out.text = p.content as? String }
            p.isMimeType("image/*") -> {
                val cid = (p as? MimeBodyPart)?.contentID?.trim('<', '>') ?: return
                if (p.size > 1_500_000) return
                val bytes = p.inputStream.use { it.readBytes() }
                val type = p.contentType.substringBefore(';').trim()
                out.inline[cid] = "data:$type;base64," + Base64.encodeToString(bytes, Base64.NO_WRAP)
            }
        }
    }

    private fun partAt(m: Message, path: String): Part {
        var p: Part = m
        if (!p.isMimeType("multipart/*")) return p
        for (idx in path.split('.')) {
            val mp = p.content as? Multipart ?: break
            p = mp.getBodyPart(idx.toInt() - 1)
        }
        return p
    }

    /** Download one attachment to [dest]. */
    suspend fun downloadAttachment(a: Account, folder: String, uid: Long, partPath: String, dest: File) {
        withStore(a) { store ->
            store.inFolder(folder, Folder.READ_ONLY) { f ->
                val m = f.getMessageByUID(uid) ?: throw MessagingException("Message no longer exists")
                val part = partAt(m, partPath)
                dest.parentFile?.mkdirs()
                part.inputStream.use { input -> dest.outputStream().use { input.copyTo(it) } }
            }
        }
    }

    // --- Changes -----------------------------------------------------------

    suspend fun setFlag(a: Account, folder: String, uids: List<Long>, flag: Flags.Flag, value: Boolean) {
        if (uids.isEmpty()) return
        withStore(a) { store ->
            store.inFolder(folder, Folder.READ_WRITE) { f ->
                val msgs = f.getMessagesByUID(uids.toLongArray()).filterNotNull().toTypedArray()
                if (msgs.isNotEmpty()) f.setFlags(msgs, Flags(flag), value)
            }
        }
    }

    suspend fun move(a: Account, folder: String, uids: List<Long>, target: String) {
        if (uids.isEmpty() || folder == target) return
        withStore(a) { store ->
            val dest = store.getFolder(target)
            if (!dest.exists()) throw MessagingException("Folder \"$target\" no longer exists")
            store.inFolder(folder, Folder.READ_WRITE) { f ->
                val msgs = f.getMessagesByUID(uids.toLongArray()).filterNotNull().toTypedArray()
                if (msgs.isEmpty()) return@inFolder
                try {
                    f.moveMessages(msgs, dest)
                } catch (_: MessagingException) {
                    f.copyMessages(msgs, dest)
                    f.setFlags(msgs, Flags(Flags.Flag.DELETED), true)
                }
            }
        }
    }

    /** Move to Trash; when already in Trash (or there is none), delete permanently. */
    suspend fun delete(a: Account, folder: String, uids: List<Long>) {
        val trash = folderFor(a, FolderRole.TRASH)
        if (trash != null && trash.fullName != folder) {
            move(a, folder, uids, trash.fullName)
            return
        }
        withStore(a) { store ->
            store.inFolder(folder, Folder.READ_WRITE) { f ->
                val msgs = f.getMessagesByUID(uids.toLongArray()).filterNotNull().toTypedArray()
                if (msgs.isNotEmpty()) f.setFlags(msgs, Flags(Flags.Flag.DELETED), true)
            }
        }
    }

    /** Apply one queued offline change. */
    suspend fun apply(a: Account, op: PendingOp) {
        when (op.type) {
            OpType.DELETE -> delete(a, op.folder, op.uids)
            OpType.MOVE -> move(a, op.folder, op.uids, op.target ?: return)
            OpType.SEEN -> setFlag(a, op.folder, op.uids, Flags.Flag.SEEN, true)
            OpType.UNSEEN -> setFlag(a, op.folder, op.uids, Flags.Flag.SEEN, false)
            OpType.FLAG -> setFlag(a, op.folder, op.uids, Flags.Flag.FLAGGED, true)
            OpType.UNFLAG -> setFlag(a, op.folder, op.uids, Flags.Flag.FLAGGED, false)
        }
    }

    // --- Sending & drafts --------------------------------------------------

    private fun buildMessage(session: Session, a: Account, out: OutgoingMail): MimeMessage =
        MimeMessage(session).apply {
            setFrom(InternetAddress(a.email, a.displayName.takeIf { it != a.email }, "UTF-8"))
            if (out.to.isNotBlank()) setRecipients(Message.RecipientType.TO, InternetAddress.parse(out.to, false))
            if (out.cc.isNotBlank()) setRecipients(Message.RecipientType.CC, InternetAddress.parse(out.cc, false))
            if (out.bcc.isNotBlank()) setRecipients(Message.RecipientType.BCC, InternetAddress.parse(out.bcc, false))
            setSubject(out.subject, "UTF-8")
            sentDate = Date()
            if (out.inReplyTo != null) setHeader("In-Reply-To", out.inReplyTo)
            val refs = (out.references + listOfNotNull(out.inReplyTo)).distinct()
            if (refs.isNotEmpty()) setHeader("References", refs.joinToString(" "))
            if (out.attachments.isEmpty()) {
                setText(out.body, "UTF-8")
            } else {
                val mp = MimeMultipart("mixed")
                mp.addBodyPart(MimeBodyPart().apply { setText(out.body, "UTF-8") })
                out.attachments.forEach { att ->
                    mp.addBodyPart(MimeBodyPart().apply {
                        dataHandler = DataHandler(ByteArrayDataSource(att.bytes, att.mime.ifBlank { "application/octet-stream" }))
                        fileName = MimeUtility.encodeText(att.name, "UTF-8", null)
                        disposition = Part.ATTACHMENT
                    })
                }
                setContent(mp)
            }
            saveChanges()
        }

    private fun smtpSession(a: Account): Session {
        val p = Properties()
        p["mail.smtp.host"] = a.smtpHost
        p["mail.smtp.port"] = a.smtpPort.toString()
        p["mail.smtp.auth"] = "true"
        p["mail.smtp.connectiontimeout"] = "20000"
        p["mail.smtp.timeout"] = "60000"
        p["mail.smtp.writetimeout"] = "60000"
        if (a.smtpPort == 465) {
            p["mail.smtp.ssl.enable"] = "true"
        } else {
            p["mail.smtp.starttls.enable"] = "true"
            p["mail.smtp.starttls.required"] = "true"
        }
        if (a.authType == AuthType.GOOGLE_OAUTH) p["mail.smtp.auth.mechanisms"] = "XOAUTH2"
        p["mail.smtp.socketFactory"] = racing
        p["mail.smtp.socketFactory.fallback"] = "false"
        return Session.getInstance(p)
    }

    suspend fun send(a: Account, out: OutgoingMail) = withContext(Dispatchers.IO) {
        val session = smtpSession(a)
        val msg = buildMessage(session, a, out)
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
        if (!a.isGmail) runCatching {
            val sent = folderFor(a, FolderRole.SENT) ?: return@runCatching
            msg.setFlag(Flags.Flag.SEEN, true)
            withStore(a) { store -> store.getFolder(sent.fullName).appendMessages(arrayOf(msg)) }
        }
    }

    /** Save a draft in the Drafts folder. Returns its UID, or null if the server doesn't say. */
    suspend fun saveDraft(a: Account, out: OutgoingMail): Long? {
        val drafts = folderFor(a, FolderRole.DRAFTS) ?: throw MessagingException("This account has no Drafts folder")
        val msg = buildMessage(Session.getInstance(Properties()), a, out)
        msg.setFlags(Flags().apply { add(Flags.Flag.DRAFT); add(Flags.Flag.SEEN) }, true)
        return withStore(a) { store ->
            val f = store.getFolder(drafts.fullName) as IMAPFolder
            runCatching { f.appendUIDMessages(arrayOf(msg)).firstOrNull()?.uid }.getOrElse {
                f.appendMessages(arrayOf(msg)); null
            }
        }
    }

    private val racing = RacingSocketFactory()

    /** Step-by-step connection report for Settings → Connection test. */
    suspend fun diagnose(a: Account): String = withContext(Dispatchers.IO) {
        buildString {
            append(probeReport(a.imapHost, a.imapPort))
            append(probeReport(a.smtpHost, a.smtpPort))
            val t0 = System.currentTimeMillis()
            disconnect(a.id)
            val r = runCatching { test(a) }
            val ms = System.currentTimeMillis() - t0
            append(if (r.isSuccess) "IMAP login: OK (${ms} ms)\n" else "IMAP login: FAILED after ${ms} ms – ${r.exceptionOrNull()?.let { describe(it) }}\n")
            if (r.isSuccess && a.isGmail) {
                val l = runCatching {
                    withStore(a) { store ->
                        store.inFolder("INBOX", Folder.READ_ONLY) { f ->
                            val n = f.messageCount
                            if (n == 0) emptyMap() else {
                                val msgs = f.getMessages(maxOf(1, n - 49), n)
                                f.gmailLabels(uidSet(msgs.map { f.getUID(it) }))
                            }
                        }
                    }
                }
                append(l.fold(
                    { m -> "Gmail labels: read ${m.size} emails, ${m.count { it.value.isNotEmpty() }} with labels\n" },
                    { "Gmail labels: FAILED – ${describe(it)}\n" },
                ))
            }
        }
    }

    companion object {
        /** Exception plus its causes, for diagnostics. */
        fun describe(e: Throwable): String {
            val parts = mutableListOf<String>()
            var t: Throwable? = e
            while (t != null && parts.size < 4) {
                parts += "${t.javaClass.simpleName}: ${t.message}"
                t = t.cause
            }
            return parts.joinToString(" ← ")
        }

        /** Characters of text kept per message in the search index. */
        const val ARCHIVE_TEXT_CHARS = 12_000

        /** Parallel IMAP connections per account. */
        const val PARALLEL = 4
        /** Messages up to this size are downloaded whole for display. */
        const val WHOLE_FETCH_LIMIT = 2_000_000
    }

    /**
     * Upload .eml files into [folder] (IMAP APPEND). The server keeps each email's own date,
     * so imported mail sorts correctly. Marked as read. Returns how many were imported.
     */
    suspend fun importEml(a: Account, folder: String, raws: List<ByteArray>): Int {
        val session = Session.getInstance(Properties())
        val msgs = raws.mapNotNull { bytes ->
            runCatching {
                MimeMessage(session, ByteArrayInputStream(bytes)).apply { setFlag(Flags.Flag.SEEN, true) }
            }.getOrNull()
        }
        if (msgs.isEmpty()) return 0
        withStore(a) { store ->
            val f = store.getFolder(folder)
            msgs.chunked(20).forEach { batch -> f.appendMessages(batch.toTypedArray()) }
        }
        return msgs.size
    }

    /** Permanently remove an old copy of a draft. */
    suspend fun deleteDraft(a: Account, uid: Long) {
        val drafts = folderFor(a, FolderRole.DRAFTS) ?: return
        withStore(a) { store ->
            store.inFolder(drafts.fullName, Folder.READ_WRITE) { f ->
                f.getMessageByUID(uid)?.setFlag(Flags.Flag.DELETED, true)
            }
        }
    }
}
