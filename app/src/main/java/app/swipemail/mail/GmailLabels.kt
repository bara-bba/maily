package app.swipemail.mail

import com.sun.mail.imap.IMAPFolder
import com.sun.mail.imap.IMAPStore
import com.sun.mail.imap.protocol.BASE64MailboxDecoder
import com.sun.mail.imap.protocol.FetchItem
import com.sun.mail.imap.protocol.FetchResponse
import com.sun.mail.imap.protocol.IMAPProtocol
import com.sun.mail.imap.protocol.UID
import com.sun.mail.util.MailLogger
import java.util.Properties
import javax.mail.FetchProfile
import javax.mail.Session
import javax.mail.URLName

/**
 * IMAPS store that understands Gmail's X-GM-LABELS fetch item (what the separate gimap
 * jar does, which android-mail doesn't ship). MailClient creates it directly for Gmail.
 */
class GmailLabelStore(session: Session, url: URLName?) : IMAPStore(session, url, "imaps", true) {
    override fun newIMAPProtocol(host: String, port: Int): IMAPProtocol =
        LabelProtocol(name, host, port, session.properties, isSSL, logger)
}

class LabelProtocol(
    name: String, host: String, port: Int, props: Properties, ssl: Boolean, logger: MailLogger,
) : IMAPProtocol(name, host, port, props, ssl, logger) {
    override fun getFetchItems(): Array<FetchItem> = ITEMS

    companion object {
        const val LABELS = "X-GM-LABELS"
        private val ITEMS: Array<FetchItem> = arrayOf(object : FetchItem(LABELS, LabelsProfileItem) {
            override fun parseItem(r: FetchResponse): Any =
                (r.readAtomStringList() ?: emptyArray()).map { BASE64MailboxDecoder.decode(it) }
        })
    }
}

object LabelsProfileItem : FetchProfile.Item(LabelProtocol.LABELS)

/** "1:5,7,9:12" for a set of UIDs. */
fun uidSet(uids: Collection<Long>): String {
    val sorted = uids.toSortedSet().toList()
    val sb = StringBuilder()
    var i = 0
    while (i < sorted.size) {
        var j = i
        while (j + 1 < sorted.size && sorted[j + 1] == sorted[j] + 1) j++
        if (sb.isNotEmpty()) sb.append(',')
        sb.append(sorted[i])
        if (j > i) sb.append(':').append(sorted[j])
        i = j + 1
    }
    return sb.toString()
}

/**
 * Gmail user labels per UID for [set] (an IMAP UID set). System labels (\Inbox, \Important…)
 * are dropped. Throws if the server or store doesn't support it; callers treat that as "no labels".
 */
fun IMAPFolder.gmailLabels(set: String): Map<Long, List<String>> {
    if (set.isBlank()) return emptyMap()
    val res = doCommand { p ->
        val rs = p.command("UID FETCH $set (UID ${LabelProtocol.LABELS})", null)
        val out = HashMap<Long, List<String>>()
        for (r in rs) {
            val fr = r as? FetchResponse ?: continue
            val uid = fr.getItem(UID::class.java)?.uid ?: continue
            val labels = fr.extensionItems?.get(LabelProtocol.LABELS) as? List<*> ?: continue
            out[uid] = labels.filterIsInstance<String>().filterNot { it.startsWith("\\") || it.isBlank() }
        }
        p.notifyResponseHandlers(rs.filter { it !is FetchResponse }.toTypedArray())
        p.handleResult(rs.last())
        out
    }
    @Suppress("UNCHECKED_CAST")
    return res as Map<Long, List<String>>
}
