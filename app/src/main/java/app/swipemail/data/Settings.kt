package app.swipemail.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class AppSettings(
    val notifications: Boolean = true,
    /** Minutes between background checks (WorkManager minimum is 15). */
    val checkMinutes: Int = 15,
    val conversations: Boolean = true,
)

class SettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    private val _settings = MutableStateFlow(read())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    private fun read() = AppSettings(
        notifications = prefs.getBoolean("notifications", true),
        checkMinutes = prefs.getInt("checkMinutes", 15),
        conversations = prefs.getBoolean("conversations", true),
    )

    fun update(f: (AppSettings) -> AppSettings) {
        val s = f(_settings.value)
        prefs.edit()
            .putBoolean("notifications", s.notifications)
            .putInt("checkMinutes", s.checkMinutes)
            .putBoolean("conversations", s.conversations)
            .apply()
        _settings.value = s
    }

    /** Highest INBOX UID already seen per account, so notifications only fire for new mail. */
    fun lastUid(accountId: String): Long? =
        prefs.getLong("lastUid_$accountId", -1L).takeIf { it >= 0 }

    fun setLastUid(accountId: String, uid: Long) {
        if (uid > (lastUid(accountId) ?: -1L)) prefs.edit().putLong("lastUid_$accountId", uid).apply()
    }

    fun clearAccount(accountId: String) = prefs.edit().remove("lastUid_$accountId").apply()
}
