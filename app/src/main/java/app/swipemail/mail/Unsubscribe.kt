package app.swipemail.mail

import java.net.URLDecoder

/** One way to unsubscribe from a sender. */
sealed class UnsubscribeTarget {
    data class Web(val url: String) : UnsubscribeTarget()
    data class Mail(val to: String, val subject: String, val body: String) : UnsubscribeTarget()

    fun encode(): String = when (this) {
        is Web -> "web\u0000$url"
        is Mail -> "mail\u0000$to\u0000$subject\u0000$body"
    }

    companion object {
        fun decode(s: String): UnsubscribeTarget? {
            val p = s.split('\u0000')
            return when {
                p.size == 2 && p[0] == "web" -> Web(p[1])
                p.size == 4 && p[0] == "mail" -> Mail(p[1], p[2], p[3])
                else -> null
            }
        }
    }
}

object Unsubscribe {
    private val angle = Regex("<([^>]+)>")

    /**
     * Parse RFC 2369 `List-Unsubscribe` header values, e.g.
     * `<mailto:leave@x.com?subject=unsubscribe>, <https://x.com/u?id=1>`.
     * Web targets are returned before mail targets.
     */
    fun fromHeaders(values: List<String>): List<UnsubscribeTarget> {
        val raw = values.joinToString(",").replace(Regex("\\s+"), "")
        val items = angle.findAll(raw).map { it.groupValues[1] }.toList()
            .ifEmpty { raw.split(',').filter { it.isNotBlank() } }
        val web = items.filter { it.startsWith("http://", true) || it.startsWith("https://", true) }
            .map { UnsubscribeTarget.Web(it) }
        val mail = items.filter { it.startsWith("mailto:", true) }.mapNotNull(::parseMailto)
        return web + mail
    }

    private fun parseMailto(uri: String): UnsubscribeTarget.Mail? {
        val rest = uri.substringAfter(':')
        val to = decode(rest.substringBefore('?')).trim()
        if (to.isEmpty()) return null
        val params = rest.substringAfter('?', "").split('&').filter { '=' in it }
            .associate { decode(it.substringBefore('=')).lowercase() to decode(it.substringAfter('=')) }
        return UnsubscribeTarget.Mail(
            to = to,
            subject = params["subject"] ?: "unsubscribe",
            body = params["body"] ?: "unsubscribe",
        )
    }

    private fun decode(s: String) = runCatching { URLDecoder.decode(s.replace("+", "%2B"), "UTF-8") }.getOrDefault(s)

    private val anchor = Regex("""<a\b[^>]*?href\s*=\s*["']([^"']+)["'][^>]*>(.*?)</a>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val keywords = Regex("unsubscribe|opt[- ]?out|disiscriv|cancella(?:re)? (?:l'|la )?iscrizione|abmelden|désabonner|desuscrib|darse de baja|manage (?:your )?(?:email )?preferences",
        RegexOption.IGNORE_CASE)

    /** Fallback when there's no header: look for an "unsubscribe" link in the HTML body. */
    fun fromHtml(html: String): List<UnsubscribeTarget> =
        anchor.findAll(html).mapNotNull { m ->
            val href = m.groupValues[1].replace("&amp;", "&").trim()
            val text = m.groupValues[2].replace(Regex("<[^>]+>"), " ")
            val web = href.startsWith("http", true)
            if (web && (keywords.containsMatchIn(text) || keywords.containsMatchIn(href))) {
                UnsubscribeTarget.Web(href)
            } else null
        }.distinct().take(3).toList()
}
