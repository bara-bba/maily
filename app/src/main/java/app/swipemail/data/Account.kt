package app.swipemail.data

import org.json.JSONObject

enum class AuthType { PASSWORD, GOOGLE_OAUTH }

data class Account(
    val id: String,
    val email: String,
    val displayName: String,
    val authType: AuthType,
    val imapHost: String,
    val imapPort: Int,
    val smtpHost: String,
    val smtpPort: Int,
    /** IMAP/SMTP login. Usually the email address. */
    val username: String,
    /** Index into [AccountColors]. */
    val colorIndex: Int,
    /** Appended to new messages, replies and forwards. */
    val signature: String = "",
) {
    val isGmail: Boolean get() = imapHost.equals("imap.gmail.com", ignoreCase = true)

    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("email", email)
        .put("displayName", displayName)
        .put("authType", authType.name)
        .put("imapHost", imapHost)
        .put("imapPort", imapPort)
        .put("smtpHost", smtpHost)
        .put("smtpPort", smtpPort)
        .put("username", username)
        .put("colorIndex", colorIndex)
        .put("signature", signature)

    companion object {
        fun fromJson(o: JSONObject) = Account(
            id = o.getString("id"),
            email = o.getString("email"),
            displayName = o.optString("displayName", o.getString("email")),
            authType = AuthType.valueOf(o.getString("authType")),
            imapHost = o.getString("imapHost"),
            imapPort = o.getInt("imapPort"),
            smtpHost = o.getString("smtpHost"),
            smtpPort = o.getInt("smtpPort"),
            username = o.getString("username"),
            colorIndex = o.optInt("colorIndex", 0),
            signature = o.optString("signature", ""),
        )
    }
}

/** Notion-style accent colors (ARGB). */
val AccountColors = longArrayOf(
    0xFF2383E2, // blue
    0xFFE03E3E, // red
    0xFF0F7B6C, // green
    0xFFD9730D, // orange
    0xFF9065B0, // purple
    0xFFC14C8A, // pink
    0xFF64473A, // brown
    0xFFDFAB01, // yellow
)

/** Server presets for the IMAP/SMTP form. */
data class ServerPreset(
    val label: String,
    val imapHost: String,
    val imapPort: Int,
    val smtpHost: String,
    val smtpPort: Int,
    val hint: String,
)

val ServerPresets = listOf(
    ServerPreset("Gmail (app password)", "imap.gmail.com", 993, "smtp.gmail.com", 587,
        "Needs 2-Step Verification on and an app password from myaccount.google.com/apppasswords."),
    ServerPreset("Outlook / Hotmail", "outlook.office365.com", 993, "smtp-mail.outlook.com", 587,
        "Microsoft has disabled password logins for many accounts. If login fails, the account needs OAuth."),
    ServerPreset("iCloud", "imap.mail.me.com", 993, "smtp.mail.me.com", 587,
        "Use an app-specific password from appleid.apple.com. Username is your iCloud address."),
    ServerPreset("Yahoo", "imap.mail.yahoo.com", 993, "smtp.mail.yahoo.com", 587,
        "Generate an app password in Yahoo account security."),
    ServerPreset("Fastmail", "imap.fastmail.com", 993, "smtp.fastmail.com", 587,
        "Use an app password from Settings → Privacy & Security."),
    ServerPreset("Custom", "", 993, "", 587, "SSL on 993 for IMAP. STARTTLS on 587 or SSL on 465 for SMTP."),
)
