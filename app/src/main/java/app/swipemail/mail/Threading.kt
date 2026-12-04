package app.swipemail.mail

/** Messages that belong together, oldest first. */
data class Conversation(val key: String, val messages: List<MailSummary>) {
    val latest: MailSummary get() = messages.last()
    val unread: Boolean get() = messages.any { !it.seen }
    val flagged: Boolean get() = messages.any { it.flagged }
    val hasAttachments: Boolean get() = messages.any { it.hasAttachments }
    val size: Int get() = messages.size
    val subject: String get() = messages.first().subject
    val keys: List<String> get() = messages.map { it.key }

    /** "Anna, Marco (3)"-style sender line. */
    fun senders(selfAddresses: Set<String>): String {
        val names = messages.map { m ->
            if (m.fromAddress.lowercase() in selfAddresses) "me" else m.fromName.substringBefore(' ').ifBlank { m.fromName }
        }.distinct()
        return when {
            names.size == 1 -> messages.last().let { if (it.fromAddress.lowercase() in selfAddresses) "me" else it.fromName }
            names.size <= 3 -> names.joinToString(", ")
            else -> names.take(2).joinToString(", ") + " … " + names.last()
        }
    }
}

object Threading {
    private val prefix = Regex("^\\s*((re|fw|fwd|r|i|aw|wg|sv|vs|tr|rif)\\s*(\\[\\d+])?\\s*:\\s*)+", RegexOption.IGNORE_CASE)

    fun normalizeSubject(s: String): String = s.replace(prefix, "").trim().lowercase()

    private fun isReply(s: String) = prefix.containsMatchIn(s)

    /**
     * Group by Message-ID / In-Reply-To / References (union-find), then merge replies
     * that lost their headers by normalized subject within the same account.
     */
    fun group(list: List<MailSummary>): List<Conversation> {
        val parent = HashMap<String, String>()
        fun find(x: String): String {
            var r = x
            while (true) { val p = parent[r] ?: break; if (p == r) break; r = p }
            var c = x
            while (c != r) { val n = parent[c]!!; parent[c] = r; c = n }
            return r
        }
        fun union(a: String, b: String) {
            parent.putIfAbsent(a, a); parent.putIfAbsent(b, b)
            val ra = find(a); val rb = find(b)
            if (ra != rb) parent[ra] = rb
        }

        fun idOf(m: MailSummary) = m.accountId + "#" + (m.messageId ?: m.key)
        list.forEach { m ->
            val id = idOf(m)
            parent.putIfAbsent(id, id)
            (listOfNotNull(m.inReplyTo) + m.references).forEach { ref -> union(id, m.accountId + "#" + ref) }
        }
        // Subject fallback: a "Re:" message joins the thread of the same normalized subject.
        val bySubject = HashMap<String, String>()
        list.sortedBy { it.date }.forEach { m ->
            val ns = normalizeSubject(m.subject)
            if (ns.length < 4) return@forEach
            val sk = m.accountId + "§" + ns
            val existing = bySubject[sk]
            if (existing != null && isReply(m.subject)) union(idOf(m), existing)
            if (existing == null) bySubject[sk] = idOf(m)
        }

        return list.groupBy { find(idOf(it)) }
            .map { (root, msgs) -> Conversation(root, msgs.distinctBy { it.key }.sortedBy { it.date }) }
            .sortedByDescending { it.latest.date }
    }

    fun single(list: List<MailSummary>): List<Conversation> =
        list.map { Conversation(it.key, listOf(it)) }
}
