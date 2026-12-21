package app.swipemail.ui

import android.app.Application
import android.app.PendingIntent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.swipemail.data.Account
import app.swipemail.data.AccountStore
import app.swipemail.data.AppSettings
import app.swipemail.data.AuthType
import app.swipemail.data.SettingsStore
import app.swipemail.mail.Attachment
import app.swipemail.mail.CachedList
import app.swipemail.mail.Conversation
import app.swipemail.mail.FolderRef
import app.swipemail.mail.FolderRole
import app.swipemail.mail.GoogleAuth
import app.swipemail.mail.GoogleConsentRequired
import app.swipemail.mail.MailBody
import app.swipemail.mail.MailCache
import app.swipemail.mail.MailClient
import app.swipemail.mail.MailFolder
import app.swipemail.mail.MailSummary
import app.swipemail.mail.OpType
import app.swipemail.mail.OutAttachment
import app.swipemail.mail.OutgoingMail
import app.swipemail.mail.PendingOp
import app.swipemail.mail.Threading
import app.swipemail.mail.UnsubscribeTarget
import app.swipemail.mail.htmlToText
import app.swipemail.mail.isOffline
import app.swipemail.mail.merged
import app.swipemail.sync.ArchiveWorker
import app.swipemail.sync.MailCheckWorker
import app.swipemail.mail.ArchiveDb
import com.google.android.gms.auth.api.identity.AuthorizationResult
import kotlinx.coroutines.Dispatchers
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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.UUID

data class ListState(
    val items: List<MailSummary> = emptyList(),
    val hasMore: Boolean = true,
    val loadingMore: Boolean = false,
    val uidValidity: Long = 0,
)

data class SearchState(
    val query: String,
    val results: List<MailSummary> = emptyList(),
    val loading: Boolean = false,
    /** True when results come from saved mail because the server was unreachable. */
    val local: Boolean = false,
    /** Results come from the offline archive (instant); false = Gmail/server search. */
    val fromArchive: Boolean = false,
)

data class RemotePart(val accountId: String, val folder: String, val uid: Long, val partPath: String)

data class DraftAttachment(
    val name: String,
    val mime: String,
    val size: Long,
    val uri: String? = null,
    val remote: RemotePart? = null,
)

data class Draft(
    val accountId: String? = null,
    val to: String = "",
    val cc: String = "",
    val bcc: String = "",
    val subject: String = "",
    val body: String = "",
    val inReplyTo: String? = null,
    val references: List<String> = emptyList(),
    val attachments: List<DraftAttachment> = emptyList(),
    val showCcBcc: Boolean = false,
    /** UID of the copy in the Drafts folder, replaced on every save. */
    val serverDraftUid: Long? = null,
    val dirty: Boolean = false,
    val title: String = "New message",
)

/** One .eml file waiting to be imported. */
data class EmlPreview(val uri: String, val subject: String, val from: String, val date: java.util.Date?, val error: String? = null)

data class UndoableAction(val items: List<MailSummary>, val label: String, val opIds: List<Long> = emptyList())

class MailViewModel(app: Application) : AndroidViewModel(app) {

    val store = AccountStore(app)
    private val settingsStore = SettingsStore(app)
    private val cache = MailCache(app)
    private val client = MailClient(app, store)

    val accounts: StateFlow<List<Account>> = store.accounts
    val settings: StateFlow<AppSettings> = settingsStore.settings

    private val _folders = MutableStateFlow<Map<String, List<MailFolder>>>(emptyMap())
    val folders: StateFlow<Map<String, List<MailFolder>>> = _folders.asStateFlow()

    private val _current = MutableStateFlow(FolderRef.AllInboxes)
    val current: StateFlow<FolderRef> = _current.asStateFlow()

    private val _lists = MutableStateFlow<Map<String, ListState>>(emptyMap())
    val lists: StateFlow<Map<String, ListState>> = _lists.asStateFlow()

    private val _hidden = MutableStateFlow<Set<String>>(emptySet())
    private val _skipped = MutableStateFlow<Set<String>>(emptySet())

    private val _selection = MutableStateFlow<Set<String>>(emptySet())
    val selection: StateFlow<Set<String>> = _selection.asStateFlow()

    private val _search = MutableStateFlow<SearchState?>(null)
    val search: StateFlow<SearchState?> = _search.asStateFlow()

    private val _refreshing = MutableStateFlow(false)
    val refreshing: StateFlow<Boolean> = _refreshing.asStateFlow()

    /** Accounts whose server could not be reached on the last try. */
    private val _offline = MutableStateFlow<Set<String>>(emptySet())
    val offline: StateFlow<Set<String>> = _offline.asStateFlow()

    /** Last network error per account, shown when the server can't be reached. */
    private val _offlineReason = MutableStateFlow<Map<String, String>>(emptyMap())
    val offlineReason: StateFlow<Map<String, String>> = _offlineReason.asStateFlow()

    /** Real errors (wrong password, server refusal), per account. */
    private val _errors = MutableStateFlow<Map<String, String>>(emptyMap())
    val errors: StateFlow<Map<String, String>> = _errors.asStateFlow()

    private val _bodies = MutableStateFlow<Map<String, MailBody>>(emptyMap())
    val bodies: StateFlow<Map<String, MailBody>> = _bodies.asStateFlow()

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val messages = _messages.asSharedFlow()

    private val _lastAction = MutableStateFlow<UndoableAction?>(null)
    val lastAction: StateFlow<UndoableAction?> = _lastAction.asStateFlow()
    private val pendingJobs = mutableMapOf<String, Job>()

    private val _authIntents = MutableSharedFlow<PendingIntent>(extraBufferCapacity = 2)
    val authIntents = _authIntents.asSharedFlow()
    private var addingGoogle = false

    val draft = MutableStateFlow(Draft())
    private val _sending = MutableStateFlow(false)
    val sending: StateFlow<Boolean> = _sending.asStateFlow()

    private val opsMutex = Mutex()

    /** Android cuts sockets of background apps; only talk to servers while we're visible. */
    private var inForeground = true
    private var refreshWhenVisible = false

    private val _pendingCount = MutableStateFlow(cache.ops().size)
    /** Changes saved on the phone but not yet on the server. */
    val pendingCount: StateFlow<Int> = _pendingCount.asStateFlow()

    private val _syncError = MutableStateFlow<String?>(null)
    val syncError: StateFlow<String?> = _syncError.asStateFlow()

    // --- Derived views -----------------------------------------------------

    private fun lk(accountId: String, folder: String) = "$accountId|$folder"

    private fun scope(ref: FolderRef, accs: List<Account>): List<Pair<Account, String>> =
        if (ref.accountId == null) accs.map { it to "INBOX" }
        else accs.filter { it.id == ref.accountId }.map { it to ref.folder }

    /** Messages on screen: the current folder (or all inboxes), or search results. */
    val visible: StateFlow<List<MailSummary>> = combine(_current, _lists, _hidden, _search, accounts) { ref, lists, hidden, search, accs ->
        val base = search?.results ?: scope(ref, accs).flatMap { (a, f) -> lists[lk(a.id, f)]?.items.orEmpty() }
        base.filterNot { it.key in hidden }.sortedByDescending { it.date }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val conversations: StateFlow<List<Conversation>> = combine(visible, settings) { list, s ->
        if (s.conversations) Threading.group(list) else Threading.single(list)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** Triage deck: individual messages on screen, minus skipped this session. */
    /** Triage shows unread mail only unless switched to "all". */
    private val _triageAll = MutableStateFlow(false)
    val triageAll: StateFlow<Boolean> = _triageAll.asStateFlow()
    fun setTriageAll(all: Boolean) { _triageAll.value = all }

    val deck: StateFlow<List<MailSummary>> = combine(visible, _skipped, _triageAll) { list, skipped, all ->
        list.filterNot { it.key in skipped || (!all && it.seen) }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val skippedCount: StateFlow<Int> = combine(visible, _skipped) { list, s -> list.count { it.key in s } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, 0)

    /** Paging state of what's on screen. */
    val paging: StateFlow<Pair<Boolean, Boolean>> = combine(_current, _lists, accounts, _search) { ref, lists, accs, search ->
        if (search != null) return@combine false to false
        val states = scope(ref, accs).mapNotNull { (a, f) -> lists[lk(a.id, f)] }
        states.any { it.hasMore } to states.any { it.loadingMore }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, false to false)

    val selfAddresses: StateFlow<Set<String>> = combine(accounts, _current) { accs, _ ->
        accs.map { it.email.lowercase() }.toSet()
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptySet())

    // --- Network state -------------------------------------------------------

    private val connectivity = app.getSystemService(ConnectivityManager::class.java)

    private fun hasInternet(): Boolean {
        val caps = connectivity?.getNetworkCapabilities(connectivity.activeNetwork) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    /** Whether the phone itself has internet (as opposed to one mail server being unreachable). */
    private val _deviceOnline = MutableStateFlow(hasInternet())
    val deviceOnline: StateFlow<Boolean> = _deviceOnline.asStateFlow()

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            client.dropConnections() // sockets from the previous network are dead
            viewModelScope.launch {
                val wasOffline = !_deviceOnline.value || _offline.value.isNotEmpty()
                _deviceOnline.value = true
                if (wasOffline) { delay(1_000); refresh() } // back online: sync queued changes + reload
            }
        }

        override fun onLost(network: Network) {
            client.dropConnections()
            viewModelScope.launch { _deviceOnline.value = hasInternet() }
        }
    }

    init {
        runCatching { connectivity?.registerDefaultNetworkCallback(networkCallback) }
        accounts.value.forEach { a -> cache.loadFolders(a.id)?.let { f -> _folders.update { it + (a.id to f) } } }
        openFolder(FolderRef.AllInboxes)
        viewModelScope.launch {
            flushOps()
            accounts.value.forEach { a -> launch { loadFolders(a.id, force = true, quiet = true) } }
        }
        MailCheckWorker.schedule(app, settings.value)
        if (settings.value.archive) ArchiveWorker.schedule(app)
        // Self-heal: while the "can't reach" banner shows and the phone is online, retry every 30 s.
        viewModelScope.launch {
            while (true) {
                delay(30_000)
                if (inForeground && _deviceOnline.value && (_offline.value.isNotEmpty() || _errors.value.isNotEmpty()) &&
                    !_refreshing.value
                ) {
                    client.dropConnections()
                    refresh()
                }
            }
        }
    }

    fun account(id: String) = store.get(id)

    fun folderName(ref: FolderRef): String {
        if (ref.accountId == null) return "All inboxes"
        val f = _folders.value[ref.accountId]?.firstOrNull { it.fullName == ref.folder }
        return f?.displayName ?: if (ref.folder.equals("INBOX", true)) "Inbox" else ref.folder.substringAfterLast('/')
    }

    fun roleOf(accountId: String, folder: String): FolderRole =
        if (folder.equals("INBOX", true)) FolderRole.INBOX
        else _folders.value[accountId]?.firstOrNull { it.fullName == folder }?.role ?: FolderRole.NONE

    fun folderWithRole(accountId: String, role: FolderRole): MailFolder? =
        _folders.value[accountId]?.firstOrNull { it.role == role }

    /** Find a message anywhere we have it. */
    fun summary(key: String): MailSummary? =
        _lists.value.values.asSequence().flatMap { it.items.asSequence() }.firstOrNull { it.key == key }
            ?: _search.value?.results?.firstOrNull { it.key == key }

    // --- Loading -----------------------------------------------------------

    fun openFolder(ref: FolderRef) {
        _current.value = ref
        _selection.value = emptySet()
        _search.value = null
        _skipped.value = emptySet()
        scope(ref, accounts.value).forEach { (a, f) -> ensureCached(a.id, f) }
        refresh()
    }

    private fun ensureCached(accountId: String, folder: String) {
        val k = lk(accountId, folder)
        if (_lists.value.containsKey(k)) return
        val c = cache.loadList(accountId, folder) ?: return
        _lists.update { it + (k to ListState(pendingOverlay(c.items), c.hasMore, false, c.uidValidity)) }
    }

    private var lastRefresh = 0L

    private var pausedAt = 0L

    fun onPause() {
        pausedAt = System.currentTimeMillis()
        inForeground = false
    }

    /** App came back to the foreground. */
    fun onResume() {
        inForeground = true
        val away = if (pausedAt > 0) System.currentTimeMillis() - pausedAt else 0L
        // After a while in the background Android has usually cut our sockets: start fresh.
        if (away > 15_000) client.dropConnections()
        val troubled = _offline.value.isNotEmpty() || _errors.value.isNotEmpty()
        if (refreshWhenVisible || troubled || System.currentTimeMillis() - lastRefresh > 30_000) {
            refreshWhenVisible = false
            refresh()
        }
    }

    fun refresh() {
        val targets = scope(_current.value, accounts.value)
        if (targets.isEmpty()) return
        if (!inForeground) { refreshWhenVisible = true; return } // background: do it on resume
        lastRefresh = System.currentTimeMillis()
        viewModelScope.launch {
            _refreshing.value = true
            flushOps()
            targets.map { (a, f) -> launch { refreshList(a, f) } }.forEach { it.join() }
            _refreshing.value = false
        }
    }

    private fun pendingOverlay(items: List<MailSummary>): List<MailSummary> = cache.applyPending(items)

    private suspend fun refreshList(a: Account, folder: String, attempt: Int = 0) {
        val k = lk(a.id, folder)
        try {
            val old = _lists.value[k]
            // Fast path: we have this folder cached → only ask for what's new + flag changes.
            val synced = if (old != null && old.items.isNotEmpty() && old.uidValidity != 0L) {
                client.sync(a, folder, old.uidValidity, old.items.minOf { it.uid }, old.items.maxOf { it.uid })
                    ?.let { r -> CachedList(old.uidValidity, old.items, old.hasMore).merged(r) }
            } else null
            val merged = if (synced != null) {
                ListState(pendingOverlay(synced.items), old!!.hasMore, false, old.uidValidity)
            } else {
                val page = client.fetchPage(a, folder)
                ListState(pendingOverlay(page.items), page.hasMore, false, page.uidValidity)
            }
            _lists.update { it + (k to merged) }
            persist(a.id, folder)
            if (folder.equals("INBOX", true)) merged.items.maxOfOrNull { it.uid }?.let { settingsStore.setLastUid(a.id, it) }
            // Pre-download the newest emails so opening them is instant.
            merged.items.take(PREFETCH_COUNT).forEach { loadBody(it, prefetch = true) }
            reachable(a.id)
            _errors.update { it - a.id }
        } catch (e: GoogleConsentRequired) {
            _errors.update { it + (a.id to "Google needs you to sign in again") }
            _authIntents.tryEmit(e.pendingIntent)
        } catch (e: Exception) {
            if (!e.isOffline()) {
                _errors.update { it + (a.id to (e.message ?: e.javaClass.simpleName)) }
            } else if (deviceOnline.value && attempt < 2) {
                // Phone has internet: a dropped/stale connection, not real offline. Retry quietly.
                delay(2_000L * (attempt + 1))
                client.dropConnection(a.id) // retry on fresh connections, not the dead pooled ones
                refreshList(a, folder, attempt + 1)
            } else {
                _offline.update { it + a.id }
                _offlineReason.update { it + (a.id to MailClient.describe(e)) }
            }
        }
    }

    /** Any successful server call proves the account is reachable. */
    private fun reachable(accountId: String) = _offline.update { it - accountId }

    override fun onCleared() {
        runCatching { connectivity?.unregisterNetworkCallback(networkCallback) }
        super.onCleared()
    }

    private fun persist(accountId: String, folder: String) {
        val s = _lists.value[lk(accountId, folder)] ?: return
        viewModelScope.launch(Dispatchers.IO) {
            cache.saveList(accountId, folder, CachedList(s.uidValidity, s.items, s.hasMore))
        }
    }

    fun loadMore() {
        if (_search.value != null) return
        scope(_current.value, accounts.value).forEach { (a, f) ->
            val k = lk(a.id, f)
            val st = _lists.value[k] ?: return@forEach
            if (!st.hasMore || st.loadingMore || st.items.isEmpty()) return@forEach
            _lists.update { it + (k to st.copy(loadingMore = true)) }
            viewModelScope.launch {
                try {
                    val page = client.fetchPage(a, f, beforeUid = st.items.minOf { it.uid })
                    _lists.update { m ->
                        val cur = m[k] ?: st
                        val add = pendingOverlay(page.items).filterNot { n -> cur.items.any { it.key == n.key } }
                        m + (k to cur.copy(items = cur.items + add, hasMore = page.hasMore, loadingMore = false))
                    }
                    persist(a.id, f)
                } catch (e: Exception) {
                    _lists.update { m -> m + (k to (m[k] ?: st).copy(loadingMore = false)) }
                    if (!e.isOffline()) _messages.tryEmit("Couldn't load older mail: ${e.message}")
                }
            }
        }
    }

    /** Make sure the Sent folder is available for showing complete conversations. */
    fun ensureSent(accountId: String) {
        val a = store.get(accountId) ?: return
        val sent = folderWithRole(accountId, FolderRole.SENT) ?: return
        ensureCached(accountId, sent.fullName)
        if (_lists.value[lk(accountId, sent.fullName)] == null) viewModelScope.launch { refreshList(a, sent.fullName) }
    }

    /** All messages in the conversation that contains [key], oldest first, including your replies from Sent. */
    fun buildThread(key: String): List<MailSummary> {
        val conv = conversations.value.firstOrNull { c -> c.messages.any { it.key == key } }
        val base = conv?.messages ?: listOfNotNull(summary(key))
        if (base.isEmpty()) return base
        val accountId = base.first().accountId
        val sent = folderWithRole(accountId, FolderRole.SENT)?.let { _lists.value[lk(accountId, it.fullName)]?.items }.orEmpty()
        if (sent.isEmpty() || !settings.value.conversations) return base
        val ids = base.mapNotNull { it.messageId }.toSet() + base.flatMap { it.references + listOfNotNull(it.inReplyTo) }
        val extra = sent.filter { s ->
            s.messageId !in base.map { it.messageId } &&
                ((s.messageId != null && s.messageId in ids) || s.inReplyTo in ids || s.references.any { it in ids })
        }
        return (base + extra).distinctBy { it.messageId ?: it.key }.sortedBy { it.date }
    }

    private val bodyLoading = mutableSetOf<String>()
    /** Look-ahead downloads share 2 slots so the email you opened always goes first. */
    private val prefetchSlots = kotlinx.coroutines.sync.Semaphore(2)

    fun loadBody(s: MailSummary, prefetch: Boolean = false) {
        if (_bodies.value.containsKey(s.key) || s.key in bodyLoading) return
        val a = store.get(s.accountId) ?: return
        bodyLoading += s.key
        viewModelScope.launch {
            try {
                val cached = withContext(Dispatchers.IO) { cache.loadBody(s.key) }
                if (cached != null) {
                    _bodies.update { it + (s.key to cached) }
                    return@launch
                }
                val b = if (prefetch) prefetchSlots.withPermit { client.loadBody(a, s.folder, s.uid) }
                else client.loadBody(a, s.folder, s.uid)
                reachable(a.id)
                _bodies.update { it + (s.key to b) }
                withContext(Dispatchers.IO) { cache.saveBody(s.key, b) }
            } catch (e: Exception) {
                if (!prefetch) {
                    if (e.isOffline()) _messages.tryEmit("Offline: this message isn't saved on the phone yet")
                    else _messages.tryEmit("Couldn't load message: ${e.message}")
                }
            } finally {
                bodyLoading -= s.key
            }
        }
    }

    // --- Folders -----------------------------------------------------------

    fun loadFolders(accountId: String, force: Boolean = false, quiet: Boolean = false) {
        if (!force && _folders.value.containsKey(accountId)) return
        val a = store.get(accountId) ?: return
        viewModelScope.launch {
            try {
                val list = client.listFolders(a)
                reachable(accountId)
                _folders.update { it + (accountId to list) }
                withContext(Dispatchers.IO) { cache.saveFolders(accountId, list) }
            } catch (e: Exception) {
                if (!quiet && !e.isOffline()) _messages.tryEmit("Couldn't load folders: ${e.message}")
            }
        }
    }

    fun createFolderAndMove(items: List<MailSummary>, name: String) {
        val a = items.firstOrNull()?.let { store.get(it.accountId) } ?: return
        if (name.isBlank()) return
        viewModelScope.launch {
            try {
                val folder = client.createFolder(a, name)
                _folders.update { map -> map + (a.id to ((map[a.id] ?: emptyList()) + folder).distinctBy { it.fullName }) }
                moveTo(items, folder)
                loadFolders(a.id, force = true, quiet = true)
            } catch (e: Exception) {
                _messages.tryEmit("Couldn't create folder: ${e.message}")
            }
        }
    }

    // --- Changes (applied locally first, synced via the op queue) ----------

    private fun patch(keys: Set<String>, f: (MailSummary) -> MailSummary) {
        _lists.update { map -> map.mapValues { (_, st) -> st.copy(items = st.items.map { if (it.key in keys) f(it) else it }) } }
        _search.update { s -> s?.copy(results = s.results.map { if (it.key in keys) f(it) else it }) }
        keys.mapNotNull { summary(it) }.map { it.accountId to it.folder }.distinct().forEach { (a, f) -> persist(a, f) }
    }

    private fun remove(items: List<MailSummary>) {
        val keys = items.map { it.key }.toSet()
        _lists.update { map -> map.mapValues { (_, st) -> st.copy(items = st.items.filterNot { it.key in keys }) } }
        _search.update { s -> s?.copy(results = s.results.filterNot { it.key in keys }) }
        items.map { it.accountId to it.folder }.distinct().forEach { (a, f) -> persist(a, f) }
    }

    /** Persist server changes right away (survives the app being closed). Returns the op ids. */
    private fun enqueue(items: List<MailSummary>, type: OpType, target: String? = null, delayMs: Long = 0): List<Long> {
        val notBefore = if (delayMs > 0) System.currentTimeMillis() + delayMs else 0
        val ids = items.groupBy { it.accountId to it.folder }.map { (af, msgs) ->
            val op = PendingOp(System.nanoTime(), af.first, af.second, msgs.map { it.uid }, type, target, notBefore)
            cache.addOp(op)
            op.id
        }
        _pendingCount.value = cache.ops().size
        viewModelScope.launch {
            if (delayMs > 0) delay(delayMs + 300)
            flushOps()
        }
        return ids
    }

    /**
     * Push queued changes to the servers, oldest first. Network trouble: stop and retry later.
     * Server refusal: retry up to 3 times, then drop with a visible error.
     */
    suspend fun flushOps() = opsMutex.withLock {
        val now = System.currentTimeMillis()
        for (op in cache.ops()) {
            if (op.notBefore > now) continue // still inside its Undo window
            val a = store.get(op.accountId)
            if (a == null) { cache.removeOp(op.id); continue }
            try {
                client.apply(a, op)
                cache.removeOp(op.id)
                reachable(a.id)
                _syncError.value = null
            } catch (e: GoogleConsentRequired) {
                break
            } catch (e: Exception) {
                if (e.isOffline()) break // retried on the next refresh / when the network returns
                val msg = MailClient.describe(e)
                if (op.attempts + 1 >= 3) {
                    cache.removeOp(op.id)
                    _syncError.value = "Gave up on ${op.type.name.lowercase()} in ${op.folder}: $msg"
                    _messages.tryEmit("Couldn't sync a change: ${e.message}")
                } else {
                    cache.updateOp(op.copy(attempts = op.attempts + 1, lastError = msg))
                    _syncError.value = msg
                }
            }
        }
        _pendingCount.value = cache.ops().size
    }

    fun syncNow() {
        viewModelScope.launch {
            // Retry everything now, including changes still waiting for their next attempt.
            flushOps()
            refresh()
        }
    }

    fun setSeen(items: List<MailSummary>, seen: Boolean) {
        val target = items.filter { it.seen != seen }
        if (target.isEmpty()) return
        patch(target.map { it.key }.toSet()) { it.copy(seen = seen) }
        enqueue(target, if (seen) OpType.SEEN else OpType.UNSEEN)
        viewModelScope.launch(Dispatchers.IO) { target.forEach { m -> m.messageId?.let { archive.updateFlags(m.accountId, it, seen, null) } } }
    }

    fun setFlagged(items: List<MailSummary>, flagged: Boolean) {
        val target = items.filter { it.flagged != flagged }
        if (target.isEmpty()) return
        patch(target.map { it.key }.toSet()) { it.copy(flagged = flagged) }
        enqueue(target, if (flagged) OpType.FLAG else OpType.UNFLAG)
        viewModelScope.launch(Dispatchers.IO) { target.forEach { m -> m.messageId?.let { archive.updateFlags(m.accountId, it, null, flagged) } } }
    }

    fun delete(items: List<MailSummary>) {
        if (items.isEmpty()) return
        val label = if (items.size == 1) "Deleted" else "Deleted ${items.size}"
        commitNow(items, label, OpType.DELETE, null)
    }

    fun moveTo(items: List<MailSummary>, folder: MailFolder) {
        val target = items.filter { it.folder != folder.fullName }
        if (target.isEmpty()) return
        commitNow(target, "Moved to ${folder.displayName}", OpType.MOVE, folder.fullName)
    }

    fun archive(items: List<MailSummary>) {
        val byAccount = items.groupBy { it.accountId }
        val missing = byAccount.keys.filter { folderWithRole(it, FolderRole.ARCHIVE) == null && folderWithRole(it, FolderRole.ALL) == null }
        if (missing.isNotEmpty()) { _messages.tryEmit("No Archive folder on this account"); return }
        byAccount.forEach { (accountId, msgs) ->
            val target = folderWithRole(accountId, FolderRole.ARCHIVE) ?: folderWithRole(accountId, FolderRole.ALL)!!
            commitNow(msgs, "Archived", OpType.MOVE, target.fullName)
        }
    }

    /**
     * Remove from the list and save the server change on the phone immediately, sent after
     * the Undo window. Closing the app can't lose it; Undo deletes the queued change.
     */
    private fun commitNow(items: List<MailSummary>, label: String, type: OpType, target: String?) {
        if (type == OpType.DELETE) {
            viewModelScope.launch(Dispatchers.IO) {
                items.groupBy { it.accountId }.forEach { (acc, ms) -> archive.removeByMessageIds(acc, ms.mapNotNull { it.messageId }) }
            }
        }
        val keys = items.map { it.key }.toSet()
        _selection.update { it - keys }
        remove(items)
        val ids = enqueue(items, type, target, delayMs = UNDO_MS)
        _lastAction.value = UndoableAction(items, label, ids)
    }

    fun undo() {
        val action = _lastAction.value ?: return
        _lastAction.value = null
        // Only undo if the change hasn't been sent yet.
        val queued = cache.ops().map { it.id }.toSet()
        if (action.opIds.none { it in queued }) { _messages.tryEmit("Already synced, can't undo"); return }
        cache.removeOps(action.opIds)
        _pendingCount.value = cache.ops().size
        restore(action.items)
        _skipped.update { it - action.items.map { m -> m.key }.toSet() }
    }

    private fun restore(items: List<MailSummary>) {
        items.groupBy { lk(it.accountId, it.folder) }.forEach { (k, msgs) ->
            _lists.update { map ->
                val st = map[k] ?: return@update map
                val merged = (st.items + msgs).distinctBy { it.key }.sortedByDescending { it.date }
                map + (k to st.copy(items = merged))
            }
        }
        items.map { it.accountId to it.folder }.distinct().forEach { (a, f) -> persist(a, f) }
    }

    fun dismissUndo() {
        _lastAction.value = null
    }

    // --- Triage ------------------------------------------------------------

    fun skip(s: MailSummary) = _skipped.update { it + s.key }

    fun resetSkipped() {
        _skipped.value = emptySet()
    }

    // --- Selection ---------------------------------------------------------

    fun toggleSelect(keys: List<String>) {
        _selection.update { sel -> if (keys.all { it in sel }) sel - keys.toSet() else sel + keys }
    }

    fun selectAll() {
        _selection.value = visible.value.map { it.key }.toSet()
    }

    fun clearSelection() {
        _selection.value = emptySet()
    }

    fun selectedItems(): List<MailSummary> {
        val sel = _selection.value
        return visible.value.filter { it.key in sel }
    }

    // --- Search ------------------------------------------------------------

    fun openSearch() {
        if (_search.value == null) _search.value = SearchState("")
    }

    fun closeSearch() {
        _search.value = null
    }

    private val archive = ArchiveDb.get(app)
    private var searchJob: Job? = null

    /** As-you-type search in the offline archive (plus anything already in the lists). */
    fun searchLocal(query: String, debounceMs: Long = 180) {
        val q = query.trim()
        searchJob?.cancel()
        if (q.length < 2) { _search.value = SearchState(q); return }
        searchJob = viewModelScope.launch {
            delay(debounceMs)
            val account = _current.value.accountId
            val fromDb = withContext(Dispatchers.IO) { archive.search(q, account) }
            val fromLists = localSearch(q).filter { account == null || it.accountId == account }
            // Same email can be in the inbox list and in the archive (All Mail): keep one.
            val seen = HashSet<String>()
            val merged = (fromLists + fromDb).filter { m -> seen.add(m.messageId ?: m.key) }
            _search.value = SearchState(q, merged.sortedByDescending { it.date }, false, fromArchive = true)
        }
    }

    /** Keyboard "search": instant local results; server search only if there's no archive yet. */
    fun search(query: String) {
        val q = query.trim()
        if (q.isEmpty()) { _search.value = SearchState(""); return }
        viewModelScope.launch {
            val hasArchive = withContext(Dispatchers.IO) { archive.stats().headers } > 0
            if (hasArchive) searchLocal(q, debounceMs = 0) else searchServer(q)
        }
    }

    /** Ask Gmail / the IMAP server directly (slower, but covers mail not archived yet). */
    fun searchServer(query: String) {
        val q = query.trim()
        if (q.isEmpty()) return
        searchJob?.cancel()
        _search.value = SearchState(q, emptyList(), loading = true)
        val targets = scope(_current.value, accounts.value)
        searchJob = viewModelScope.launch {
            var anyOffline = false
            val results = targets.map { (a, folder) ->
                // Gmail: search All Mail so every label is covered.
                val where = folderWithRole(a.id, FolderRole.ALL)?.fullName ?: folder
                try {
                    client.search(a, where, q)
                } catch (e: Exception) {
                    if (e.isOffline()) anyOffline = true else _messages.tryEmit("Search failed: ${e.message}")
                    emptyList()
                }
            }.flatten()
            val final = if (anyOffline && results.isEmpty()) localSearch(q) else results
            if (_search.value?.query == q) {
                _search.value = SearchState(q, final.sortedByDescending { it.date }, false, local = anyOffline && results.isEmpty())
            }
        }
    }

    private fun localSearch(q: String): List<MailSummary> =
        _lists.value.values.flatMap { it.items }.filter {
            it.subject.contains(q, true) || it.fromName.contains(q, true) || it.fromAddress.contains(q, true) ||
                it.to.any { t -> t.contains(q, true) }
        }.distinctBy { it.key }

    // --- .eml import -----------------------------------------------------------

    private val _importQueue = MutableStateFlow<List<EmlPreview>>(emptyList())
    val importQueue: StateFlow<List<EmlPreview>> = _importQueue.asStateFlow()
    private val _importing = MutableStateFlow(false)
    val importing: StateFlow<Boolean> = _importing.asStateFlow()

    /** Read the chosen/shared .eml files and show what's in them before importing. */
    fun prepareImport(uris: List<Uri>) {
        viewModelScope.launch {
            _importQueue.value = withContext(Dispatchers.IO) {
                val cr = getApplication<Application>().contentResolver
                val session = javax.mail.Session.getInstance(java.util.Properties())
                uris.take(500).map { uri ->
                    runCatching {
                        cr.openInputStream(uri)!!.use { input ->
                            val m = javax.mail.internet.MimeMessage(session, input)
                            val from = (m.from?.firstOrNull() as? javax.mail.internet.InternetAddress)
                            EmlPreview(
                                uri.toString(),
                                m.subject?.ifBlank { null } ?: "(no subject)",
                                from?.personal ?: from?.address ?: "(unknown sender)",
                                m.sentDate,
                            )
                        }
                    }.getOrElse { EmlPreview(uri.toString(), uri.lastPathSegment ?: "file", "", null, error = "Not a readable email") }
                }
            }
        }
    }

    fun clearImport() { _importQueue.value = emptyList() }

    fun runImport(accountId: String, folder: String, onDone: () -> Unit) {
        val a = store.get(accountId) ?: return
        val items = _importQueue.value.filter { it.error == null }
        if (items.isEmpty()) return
        viewModelScope.launch {
            _importing.value = true
            try {
                val raws = withContext(Dispatchers.IO) {
                    val cr = getApplication<Application>().contentResolver
                    items.mapNotNull { e -> runCatching { cr.openInputStream(Uri.parse(e.uri))!!.use { it.readBytes() } }.getOrNull() }
                }
                val n = client.importEml(a, folder, raws)
                _messages.tryEmit("Imported $n email${if (n == 1) "" else "s"} to ${folderName(FolderRef(a.id, folder))}")
                _importQueue.value = emptyList()
                onDone()
                refresh()
            } catch (e: Exception) {
                _messages.tryEmit(if (e.isOffline()) "Offline: import not done" else "Import failed: ${e.message}")
            } finally {
                _importing.value = false
            }
        }
    }

    // --- Offline archive -----------------------------------------------------

    fun archiveStats(): app.swipemail.mail.ArchiveStats = archive.stats()

    fun archiveDownloadNow() {
        if (!settings.value.archive) updateSettings { it.copy(archive = true) }
        ArchiveWorker.startNow(getApplication())
        _messages.tryEmit("Downloading your mail archive in the background")
    }

    fun archiveDelete() {
        updateSettings { it.copy(archive = false) }
        ArchiveWorker.stop(getApplication())
        viewModelScope.launch(Dispatchers.IO) { archive.clearAll() }
        _messages.tryEmit("Offline archive deleted")
    }

    // --- Attachments -------------------------------------------------------

    fun attachmentFile(s: MailSummary, att: Attachment): File =
        File(cache.attachmentDir(s.key), att.name.replace(Regex("[\\\\/:*?\"<>|]"), "_"))

    /** Download (if needed) and hand the file to [onReady] on the main thread. */
    fun fetchAttachment(s: MailSummary, att: Attachment, onReady: (File) -> Unit) {
        val a = store.get(s.accountId) ?: return
        val dest = attachmentFile(s, att)
        viewModelScope.launch {
            try {
                if (!dest.exists() || dest.length() == 0L) {
                    _messages.tryEmit("Downloading ${att.name}…")
                    client.downloadAttachment(a, s.folder, s.uid, att.partPath, dest)
                }
                onReady(dest)
            } catch (e: Exception) {
                dest.delete()
                _messages.tryEmit(if (e.isOffline()) "Offline: can't download ${att.name}" else "Download failed: ${e.message}")
            }
        }
    }

    fun saveAttachmentTo(s: MailSummary, att: Attachment, target: Uri) {
        fetchAttachment(s, att) { file ->
            viewModelScope.launch(Dispatchers.IO) {
                runCatching {
                    getApplication<Application>().contentResolver.openOutputStream(target)?.use { out ->
                        file.inputStream().use { it.copyTo(out) }
                    }
                }.onSuccess { _messages.tryEmit("Saved ${att.name}") }
                    .onFailure { _messages.tryEmit("Save failed: ${it.message}") }
            }
        }
    }

    // --- Compose -----------------------------------------------------------

    private fun signatureFor(accountId: String?): String =
        accountId?.let(store::get)?.signature?.takeIf { it.isNotBlank() }?.let { "\n\n-- \n$it" } ?: ""

    fun newDraft(to: String = "") {
        val acc = _current.value.accountId ?: accounts.value.firstOrNull()?.id
        draft.value = Draft(accountId = acc, to = to, body = signatureFor(acc))
    }

    private fun quoteHeader(s: MailSummary): String {
        val d = s.date?.let { SimpleDateFormat("EEE d MMM yyyy, HH:mm", Locale.getDefault()).format(it) } ?: ""
        return "On $d, ${s.fromName} <${s.fromAddress}> wrote:"
    }

    private fun quotedText(s: MailSummary): String {
        val b = _bodies.value[s.key]
        return (b?.text ?: b?.html?.let { htmlToText(it) } ?: "").trim()
    }

    fun replyDraft(s: MailSummary, all: Boolean) {
        val self = store.get(s.accountId)?.email?.lowercase()
        val to = if (s.fromAddress.lowercase() == self) s.to.joinToString(", ") else s.fromAddress
        val cc = if (all) {
            (s.to + s.cc).filterNot { addr -> self != null && addr.lowercase().contains(self) || addr.contains(s.fromAddress, true) }
                .joinToString(", ")
        } else ""
        val quoted = quotedText(s).lines().take(80).joinToString("\n") { "> $it" }
        draft.value = Draft(
            accountId = s.accountId,
            to = to,
            cc = cc,
            showCcBcc = cc.isNotBlank(),
            subject = if (Regex("^(re|r)\\s*:", RegexOption.IGNORE_CASE).containsMatchIn(s.subject)) s.subject else "Re: ${s.subject}",
            body = signatureFor(s.accountId) + "\n\n" + quoteHeader(s) + "\n" + quoted,
            inReplyTo = s.messageId,
            references = s.references + listOfNotNull(s.messageId),
            title = if (all) "Reply all" else "Reply",
        )
    }

    fun forwardDraft(s: MailSummary) {
        val b = _bodies.value[s.key]
        val header = "---------- Forwarded message ----------\nFrom: ${s.fromName} <${s.fromAddress}>\n" +
            "Date: ${s.date ?: ""}\nSubject: ${s.subject}\nTo: ${s.to.joinToString(", ")}\n\n"
        draft.value = Draft(
            accountId = s.accountId,
            subject = if (s.subject.startsWith("Fwd:", true)) s.subject else "Fwd: ${s.subject}",
            body = signatureFor(s.accountId) + "\n\n" + header + quotedText(s),
            attachments = b?.attachments.orEmpty().map {
                DraftAttachment(it.name, it.mime, it.size, remote = RemotePart(s.accountId, s.folder, s.uid, it.partPath))
            },
            title = "Forward",
        )
    }

    /** Open a message from the Drafts folder for editing. */
    fun editDraft(s: MailSummary) {
        val b = _bodies.value[s.key]
        draft.value = Draft(
            accountId = s.accountId,
            to = s.to.joinToString(", "),
            cc = s.cc.joinToString(", "),
            showCcBcc = s.cc.isNotEmpty(),
            subject = s.subject.takeUnless { it == "(no subject)" } ?: "",
            body = b?.text ?: b?.html?.let { htmlToText(it) } ?: "",
            inReplyTo = s.inReplyTo,
            references = s.references,
            attachments = b?.attachments.orEmpty().map {
                DraftAttachment(it.name, it.mime, it.size, remote = RemotePart(s.accountId, s.folder, s.uid, it.partPath))
            },
            serverDraftUid = s.uid,
            title = "Draft",
        )
    }

    fun isDraftsFolder(s: MailSummary) = roleOf(s.accountId, s.folder) == FolderRole.DRAFTS

    fun updateDraft(f: (Draft) -> Draft) = draft.update { f(it).copy(dirty = true) }

    fun addAttachments(uris: List<Uri>) {
        val cr = getApplication<Application>().contentResolver
        val added = uris.map { uri ->
            var name = "attachment"; var size = 0L
            cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    c.getString(0)?.let { name = it }
                    if (!c.isNull(1)) size = c.getLong(1)
                }
            }
            DraftAttachment(name, cr.getType(uri) ?: "application/octet-stream", size, uri = uri.toString())
        }
        updateDraft { it.copy(attachments = it.attachments + added) }
    }

    fun removeAttachment(att: DraftAttachment) = updateDraft { it.copy(attachments = it.attachments - att) }

    private suspend fun resolveAttachments(list: List<DraftAttachment>): List<OutAttachment> = withContext(Dispatchers.IO) {
        val cr = getApplication<Application>().contentResolver
        list.map { att ->
            val bytes = when {
                att.uri != null -> cr.openInputStream(Uri.parse(att.uri))?.use { it.readBytes() }
                    ?: error("Can't read ${att.name}")
                att.remote != null -> {
                    val r = att.remote!!
                    val a = store.get(r.accountId) ?: error("Account removed")
                    val tmp = File.createTempFile("fwd", null, getApplication<Application>().cacheDir)
                    try {
                        client.downloadAttachment(a, r.folder, r.uid, r.partPath, tmp); tmp.readBytes()
                    } finally { tmp.delete() }
                }
                else -> error("Attachment has no data")
            }
            OutAttachment(att.name, att.mime, bytes)
        }
    }

    private fun Draft.toOutgoing(atts: List<OutAttachment>) =
        OutgoingMail(to, cc, bcc, subject, body, inReplyTo, references, atts)

    fun send(onDone: () -> Unit) {
        val d = draft.value
        val a = d.accountId?.let(store::get) ?: run { _messages.tryEmit("Pick an account"); return }
        if (d.to.isBlank() && d.cc.isBlank() && d.bcc.isBlank()) { _messages.tryEmit("Add a recipient"); return }
        val total = d.attachments.sumOf { it.size }
        if (total > 25L * 1024 * 1024) { _messages.tryEmit("Attachments are over 25 MB"); return }
        viewModelScope.launch {
            _sending.value = true
            try {
                client.send(a, d.toOutgoing(resolveAttachments(d.attachments)))
                d.serverDraftUid?.let { uid -> runCatching { client.deleteDraft(a, uid) } }
                _messages.tryEmit("Sent")
                draft.value = Draft()
                onDone()
            } catch (e: GoogleConsentRequired) {
                _authIntents.tryEmit(e.pendingIntent)
            } catch (e: Exception) {
                _messages.tryEmit(if (e.isOffline()) "Offline: not sent. Your draft is still here." else "Send failed: ${e.message}")
            } finally {
                _sending.value = false
            }
        }
    }

    /** Save to the server's Drafts folder (when there's something worth keeping) and close. */
    fun closeDraft(save: Boolean) {
        val d = draft.value
        draft.value = Draft()
        val a = d.accountId?.let(store::get) ?: return
        val empty = d.to.isBlank() && d.subject.isBlank() && d.body.trim() == signatureFor(a.id).trim() && d.attachments.isEmpty()
        if (!save) {
            d.serverDraftUid?.let { uid -> viewModelScope.launch { runCatching { client.deleteDraft(a, uid) } } }
            return
        }
        if (!d.dirty || empty) return
        viewModelScope.launch {
            try {
                client.saveDraft(a, d.toOutgoing(resolveAttachments(d.attachments)))
                d.serverDraftUid?.let { uid -> runCatching { client.deleteDraft(a, uid) } }
                _messages.tryEmit("Draft saved")
            } catch (e: Exception) {
                _messages.tryEmit(if (e.isOffline()) "Offline: draft not saved" else "Couldn't save draft: ${e.message}")
            }
        }
    }

    // --- Unsubscribe -------------------------------------------------------

    fun unsubscribeByMail(s: MailSummary, t: UnsubscribeTarget.Mail) {
        val a = store.get(s.accountId) ?: return
        viewModelScope.launch {
            runCatching { client.send(a, OutgoingMail(t.to, "", "", t.subject, t.body, null, emptyList(), emptyList())) }
                .onSuccess { _messages.tryEmit("Unsubscribe email sent to ${t.to}") }
                .onFailure { _messages.tryEmit("Couldn't send unsubscribe email: ${it.message}") }
        }
    }

    // --- Settings ----------------------------------------------------------

    fun updateSettings(f: (AppSettings) -> AppSettings) {
        settingsStore.update(f)
        MailCheckWorker.schedule(getApplication(), settings.value)
    }

    fun checkNow() = MailCheckWorker.runOnce(getApplication())

    fun diagnose(accountId: String, onResult: (String) -> Unit) {
        val a = store.get(accountId) ?: return
        viewModelScope.launch {
            val report = runCatching { client.diagnose(a) }.getOrElse { "Test failed: ${MailClient.describe(it)}" }
            onResult("Phone internet: ${if (hasInternet()) "yes" else "no"}\n\n$report")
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
                accountAdded(a)
            } catch (e: Exception) {
                store.remove(a.id)
                client.disconnect(a.id)
                onResult(e.message ?: e.javaClass.simpleName)
            }
        }
    }

    private fun accountAdded(a: Account) {
        loadFolders(a.id, force = true, quiet = true)
        if (_current.value.accountId == null) openFolder(FolderRef.AllInboxes)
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
                accountAdded(a)
            } catch (e: Exception) {
                _messages.tryEmit(e.message ?: "Google sign-in failed")
            }
        }
    }

    fun onAuthCancelled() {
        if (addingGoogle) _messages.tryEmit("Google sign-in cancelled")
        addingGoogle = false
    }

    fun updateAccount(a: Account, name: String, signature: String) =
        store.upsert(a.copy(displayName = name.ifBlank { a.email }, signature = signature.trimEnd()))

    fun removeAccount(a: Account) {
        client.disconnect(a.id)
        store.remove(a.id)
        cache.clearAccount(a.id)
        viewModelScope.launch(Dispatchers.IO) { archive.clearAccount(a.id) }
        settingsStore.clearAccount(a.id)
        _lists.update { m -> m.filterKeys { !it.startsWith(a.id + "|") } }
        _folders.update { it - a.id }
        _errors.update { it - a.id }
        _offline.update { it - a.id }
        if (_current.value.accountId == a.id) openFolder(FolderRef.AllInboxes)
    }

    companion object {
        const val UNDO_MS = 4_000L
        const val PREFETCH_COUNT = 15
    }
}
