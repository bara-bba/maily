package app.swipemail.mail

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.google.android.gms.auth.GoogleAuthUtil
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Thrown when Google needs the user to (re)consent. Carry the intent to the UI. */
class GoogleConsentRequired(val pendingIntent: PendingIntent) : Exception("Google sign-in needs confirmation")

/**
 * Gets OAuth access tokens for Gmail via Google Play services' AuthorizationClient.
 * The token is used as the XOAUTH2 password for IMAP and SMTP.
 *
 * Requires an *Android* OAuth client in Google Cloud registered with this app's
 * package name + signing SHA-1, and the Gmail API enabled. No client secret.
 */
object GoogleAuth {
    private val GMAIL_SCOPE = Scope("https://mail.google.com/")

    private fun request(email: String?): AuthorizationRequest {
        val b = AuthorizationRequest.Builder().setRequestedScopes(listOf(GMAIL_SCOPE))
        if (email != null) b.setAccount(android.accounts.Account(email, "com.google"))
        return b.build()
    }

    /** First step of adding an account. Either returns a token or a consent intent to launch. */
    suspend fun begin(context: Context): AuthorizationResult =
        Identity.getAuthorizationClient(context).authorize(request(null)).await()

    fun resultFromIntent(context: Context, data: Intent?): AuthorizationResult =
        Identity.getAuthorizationClient(context).getAuthorizationResultFromIntent(data)

    /** Silent token fetch for a known account. Throws [GoogleConsentRequired] if UI is needed. */
    suspend fun token(context: Context, email: String): String {
        val result = Identity.getAuthorizationClient(context).authorize(request(email)).await()
        if (result.hasResolution()) {
            throw GoogleConsentRequired(result.pendingIntent!!)
        }
        return result.accessToken ?: error("Google returned no access token")
    }

    /** Drop a cached token that the server rejected so the next fetch mints a new one. */
    suspend fun invalidate(context: Context, token: String) = withContext(Dispatchers.IO) {
        runCatching { GoogleAuthUtil.clearToken(context, token) }
    }

    /** Ask Gmail which address the token belongs to. */
    suspend fun emailForToken(token: String): String = withContext(Dispatchers.IO) {
        val conn = URL("https://gmail.googleapis.com/gmail/v1/users/me/profile").openConnection() as HttpURLConnection
        conn.setRequestProperty("Authorization", "Bearer $token")
        conn.connectTimeout = 15_000
        conn.readTimeout = 15_000
        try {
            if (conn.responseCode != 200) {
                val err = conn.errorStream?.bufferedReader()?.readText().orEmpty()
                error("Gmail profile lookup failed (${conn.responseCode}). Is the Gmail API enabled? $err")
            }
            JSONObject(conn.inputStream.bufferedReader().readText()).getString("emailAddress")
        } finally {
            conn.disconnect()
        }
    }
}
