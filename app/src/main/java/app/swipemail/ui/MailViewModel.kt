package app.swipemail.ui

import android.app.Application
import android.app.PendingIntent
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.swipemail.data.Account
import app.swipemail.data.AccountStore
import app.swipemail.data.AuthType
import app.swipemail.mail.GoogleAuth
import app.swipemail.mail.GoogleConsentRequired
import app.swipemail.mail.MailBody
import app.swipemail.mail.MailClient
import app.swipemail.mail.MailFolder
import app.swipemail.mail.MailSummary
import app.swipemail.mail.UnsubscribeTarget
import com.google.android.gms.auth.api.identity.AuthorizationResult
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID

data class Draft(
    val accountId: String? = null,
    val to: String = "",
    val cc: String = "",
    val subject: String = "",
    val body: String = "",
    val inReplyTo: String? = null,
)

data class UndoableDelete(val summary: MailSummary, val label: String = "Deleted")

class MailViewModel(app: Application) : AndroidViewModel(app) {

    val store = AccountStore(app)
    private val client = MailClient(app, store)

    val accounts: StateFlow<List<Account>> = store.accounts

    private val _byAccount = MutableStateFlow<Map<String, List<MailSummary>>>(emptyMap())
    private val _filter = MutableStateFlow<String?>(null)
    val filter: StateFlow<String?> = _filter.asStateFlow()

    /** Hidden locally: pending deletes (undo window) and skipped-in-triage. */
    private val _hidden = MutableStateFlow<Set<String>>(emptySet())
    private val _skipped = MutableStateFlow<Set<String>>(emptySet())

    val inbox: StateFlow<List<MailSummary>> = combine(_byAccount, _filter, _hidden) { by, f, hidden ->
        by.filterKeys { f == null || it == f }.values.flatten()
            .filterNot { it.key in hidden }
            .sortedByDescending { it.date }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** Triage deck = inbox minus what was skipped this session. */
    val deck: StateFlow<List<MailSummary>> = combine(inbox, _skipped) { list, skipped ->
        list.filterNot { it.key in skipped }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val skippedCount: StateFlow<Int> = combine(inbox, _skipped) { list, s -> list.count { it.key in s } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, 0)

    private val _bodies = MutableStateFlow<Map<String, MailBody>>(emptyMap())
    val bodies: StateFlow<Map<String, MailBody>> = _bodies.asStateFlow()

    private val _loading = MutableStateFlow(false)
    val loading: StateFlow<Boolean> = _loading.asStateFlow()

    private val _errors = MutableStateFlow<Map<String, String>>(emptyMap())
    val errors: StateFlow<Map<String, String>> = _errors.asStateFlow()

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val messages = _messages.asSharedFlow()

    private val _lastDelete = MutableStateFlow<UndoableDelete?>(null)
    val lastDelete: StateFlow<UndoableDelete?> = _lastDelete.asStateFlow()
    private val deleteJobs = mutableMapOf<String, Job>()

    /** Google consent screens the Activity must launch. */
    private val _authIntents = MutableSharedFlow<PendingIntent>(extraBufferCapacity = 2)
    val authIntents = _authIntents.asSharedFlow()
    private var addingGoogle = false

    val draft = MutableStateFlow(Draft())

    init {
        refresh()
    }

    fun account(id: String) = store.get(id)

    fun summary(key: String): MailSummary? =
        _byAccount.value.values.asSequence().flatten().firstOrNull { it.key == key }

    fun setFilter(accountId: String?) {
        _filter.value = accountId
    }

    // --- Loading -----------------------------------------------------------

    fun refresh() {
        val list = accounts.value
        if (list.isEmpty()) return
        viewModelScope.launch {
            _loading.value = true
            list.map { a -> launch { refreshAccount(a) } }.forEach { it.join() }
            _loading.value = false
        }
    }

    private suspend fun refreshAccount(a: Account) {
        try {
            val msgs = client.fetchInbox(a)
            _byAccount.update { it + (a.id to msgs) }
            _errors.update { it - a.id }
        } catch (e: GoogleConsentRequired) {
            _errors.update { it + (a.id to "Google needs you to sign in again") }
            _authIntents.tryEmit(e.pendingIntent)
        } catch (e: Exception) {
            _errors.update { it + (a.id to (e.message ?: e.javaClass.simpleName)) }
        }
    }

    fun loadBody(s: MailSummary) {
        if (_bodies.value.containsKey(s.key)) return
        val a = store.get(s.accountId) ?: return
        viewModelScope.launch {
            runCatching { client.loadBody(a, s.uid) }
                .onSuccess { b -> _bodies.update { it + (s.key to b) } }
                .onFailure { _messages.tryEmit("Couldn't load message: ${it.message}") }
        }
    }

    fun markSeen(s: MailSummary, seen: Boolean = true) {
        val a = store.get(s.accountId) ?: return
        patch(s) { it.copy(seen = seen) }
        viewModelScope.launch {
            runCatching { client.markSeen(a, s.uid, seen) }
                .onFailure { _messages.tryEmit("Couldn't update: ${it.message}") }
        }
    }

    private fun patch(s: MailSummary, f: (MailSummary) -> MailSummary) {
        _byAccount.update { map ->
            map + (s.accountId to (map[s.accountId] ?: emptyList()).map { if (it.key == s.key) f(it) else it })
        }
    }

    // --- Triage ------------------------------------------------------------

    fun skip(s: MailSummary) {
        _skipped.update { it + s.key }
    }

    fun resetSkipped() {
        _skipped.value = emptySet()
    }

    /** Hide now, delete on the server after a short undo window. */
    fun delete(s: MailSummary) =
        deferred(s, "Deleted", "Delete failed") { a -> client.delete(a, s.uid) }

    /** Hide now, move to [folder] after a short undo window. */
    fun moveTo(s: MailSummary, folder: MailFolder) =
        deferred(s, "Moved to ${folder.name}", "Move failed") { a -> client.moveTo(a, s.uid, folder.fullName) }

    private fun deferred(
        s: MailSummary,
        label: String,
        failure: String,
        action: suspend (Account) -> Unit,
    ) {
        val a = store.get(s.accountId) ?: return
        _hidden.update { it + s.key }
        _lastDelete.value = UndoableDelete(s, label)
        deleteJobs[s.key] = viewModelScope.launch {
            delay(UNDO_MS) // cancelled by undoDelete()
            try {
                action(a)
                _byAccount.update { map -> map + (a.id to (map[a.id] ?: emptyList()).filterNot { it.key == s.key }) }
            } catch (e: Exception) {
                _messages.tryEmit("$failure: ${e.message}")
            } finally {
                _hidden.update { it - s.key }
                deleteJobs.remove(s.key)
                if (_lastDelete.value?.summary?.key == s.key) _lastDelete.value = null
            }
        }
    }

    // --- Folders -----------------------------------------------------------

    private val _folders = MutableStateFlow<Map<String, List<MailFolder>>>(emptyMap())
    val folders: StateFlow<Map<String, List<MailFolder>>> = _folders.asStateFlow()

    fun loadFolders(accountId: String, force: Boolean = false) {
        if (!force && _folders.value.containsKey(accountId)) return
        val a = store.get(accountId) ?: return
        viewModelScope.launch {
            runCatching { client.listFolders(a) }
                .onSuccess { list -> _folders.update { it + (accountId to list) } }
                .onFailure { _messages.tryEmit("Couldn't load folders: ${it.message}") }
        }
    }

    /** Create a folder and file the message into it. */
    fun createFolderAndMove(s: MailSummary, name: String) {
        val a = store.get(s.accountId) ?: return
        if (name.isBlank()) return
        viewModelScope.launch {
            try {
                val full = client.createFolder(a, name)
                val folder = MailFolder(full, name.trim(), "", null)
                _folders.update { map -> map + (a.id to ((map[a.id] ?: emptyList()) + folder).distinctBy { it.fullName }) }
                moveTo(s, folder)
            } catch (e: Exception) {
                _messages.tryEmit("Couldn't create folder: ${e.message}")
            }
        }
    }

    fun undoDelete() {
        val s = _lastDelete.value?.summary ?: return
        deleteJobs.remove(s.key)?.cancel()
        _hidden.update { it - s.key }
        _skipped.update { it - s.key }
        _lastDelete.value = null
    }

    fun dismissUndo() {
        _lastDelete.value = null
    }

    // --- Unsubscribe -------------------------------------------------------

    fun unsubscribeByMail(s: MailSummary, t: UnsubscribeTarget.Mail) {
        val a = store.get(s.accountId) ?: return
        viewModelScope.launch {
            runCatching { client.send(a, t.to, "", t.subject, t.body) }
                .onSuccess { _messages.tryEmit("Unsubscribe email sent to ${t.to}") }
                .onFailure { _messages.tryEmit("Couldn't send unsubscribe email: ${it.message}") }
        }
    }

    // --- Compose -----------------------------------------------------------

    fun newDraft(d: Draft = Draft()) {
        draft.value = d.copy(accountId = d.accountId ?: _filter.value ?: accounts.value.firstOrNull()?.id)
    }

    fun replyDraft(s: MailSummary) {
        val b = _bodies.value[s.key]
        val quoted = b?.text ?: b?.html?.let { app.swipemail.mail.htmlToText(it) } ?: ""
        val header = "\n\nOn ${s.date ?: ""}, ${s.fromName} <${s.fromAddress}> wrote:\n"
        newDraft(
            Draft(
                accountId = s.accountId,
                to = s.fromAddress,
                subject = if (s.subject.startsWith("Re:", true)) s.subject else "Re: ${s.subject}",
                body = header + quoted.lines().take(60).joinToString("\n") { "> $it" },
                inReplyTo = s.messageId,
            )
        )
    }

    fun updateDraft(f: (Draft) -> Draft) = draft.update(f)

    fun send(onDone: () -> Unit) {
        val d = draft.value
        val a = d.accountId?.let(store::get) ?: run { _messages.tryEmit("Pick an account"); return }
        if (d.to.isBlank()) { _messages.tryEmit("Add a recipient"); return }
        viewModelScope.launch {
            _loading.value = true
            runCatching { client.send(a, d.to, d.cc, d.subject, d.body, d.inReplyTo) }
                .onSuccess { _messages.tryEmit("Sent"); draft.value = Draft(); onDone() }
                .onFailure { e ->
                    if (e is GoogleConsentRequired) _authIntents.tryEmit(e.pendingIntent)
                    _messages.tryEmit("Send failed: ${e.message}")
                }
            _loading.value = false
        }
    }

    // --- Accounts ----------------------------------------------------------

    fun addPasswordAccount(
        email: String, name: String, username: String, password: String,
        imapHost: String, imapPort: Int, smtpHost: String, smtpPort: Int,
        onResult: (String?) -> Unit,
    ) {
        val a = Account(
            id = UUID.randomUUID().toString(),
            email = email.trim(),
            displayName = name.trim().ifBlank { email.trim() },
            authType = AuthType.PASSWORD,
            imapHost = imapHost.trim(), imapPort = imapPort,
            smtpHost = smtpHost.trim(), smtpPort = smtpPort,
            username = username.trim().ifBlank { email.trim() },
            colorIndex = store.nextColorIndex(),
        )
        viewModelScope.launch {
            store.upsert(a, password)
            try {
                client.test(a)
                onResult(null)
                refreshOne(a)
            } catch (e: Exception) {
                store.remove(a.id)
                client.disconnect(a.id)
                onResult(e.message ?: e.javaClass.simpleName)
            }
        }
    }

    fun startGoogleSignIn() {
        addingGoogle = true
        viewModelScope.launch {
            try {
                val r = GoogleAuth.begin(getApplication())
                if (r.hasResolution()) _authIntents.emit(r.pendingIntent!!) else onGoogleAuthResult(r)
            } catch (e: Exception) {
                addingGoogle = false
                _messages.tryEmit("Google sign-in failed: ${e.message}")
            }
        }
    }

    /** Called by the Activity after a consent screen returns. */
    fun onGoogleAuthResult(r: AuthorizationResult?) {
        if (!addingGoogle) { refresh(); return }
        addingGoogle = false
        val token = r?.accessToken ?: run { _messages.tryEmit("Google sign-in cancelled"); return }
        viewModelScope.launch {
            try {
                val email = GoogleAuth.emailForToken(token)
                val existing = accounts.value.firstOrNull { it.email.equals(email, true) && it.authType == AuthType.GOOGLE_OAUTH }
                val a = existing ?: Account(
                    id = UUID.randomUUID().toString(),
                    email = email, displayName = email,
                    authType = AuthType.GOOGLE_OAUTH,
                    imapHost = "imap.gmail.com", imapPort = 993,
                    smtpHost = "smtp.gmail.com", smtpPort = 587,
                    username = email,
                    colorIndex = store.nextColorIndex(),
                )
                store.upsert(a)
                _messages.tryEmit("Added $email")
                refreshOne(a)
            } catch (e: Exception) {
                _messages.tryEmit(e.message ?: "Google sign-in failed")
            }
        }
    }

    fun onAuthCancelled() {
        if (addingGoogle) _messages.tryEmit("Google sign-in cancelled")
        addingGoogle = false
    }

    private fun refreshOne(a: Account) {
        viewModelScope.launch { refreshAccount(a) }
    }

    fun renameAccount(a: Account, name: String) = store.upsert(a.copy(displayName = name.ifBlank { a.email }))

    fun removeAccount(a: Account) {
        client.disconnect(a.id)
        store.remove(a.id)
        _byAccount.update { it - a.id }
        _errors.update { it - a.id }
        _folders.update { it - a.id }
        if (_filter.value == a.id) _filter.value = null
    }

    companion object {
        const val UNDO_MS = 4_000L
    }
}
