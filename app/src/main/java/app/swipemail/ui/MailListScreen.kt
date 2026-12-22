package app.swipemail.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.DriveFileMove
import androidx.compose.material.icons.automirrored.outlined.Label
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.AllInbox
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Drafts
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Inbox
import androidx.compose.material.icons.outlined.ManageAccounts
import androidx.compose.material.icons.outlined.MarkEmailRead
import androidx.compose.material.icons.outlined.MarkEmailUnread
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material.icons.outlined.Report
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.SelectAll
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material.icons.outlined.Style
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.NavigationDrawerItemDefaults
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.rememberDrawerState
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.swipemail.data.Account
import app.swipemail.mail.Conversation
import app.swipemail.mail.FolderRef
import app.swipemail.mail.FolderRole
import app.swipemail.mail.MailFolder
import app.swipemail.mail.MailSummary
import kotlinx.coroutines.launch

@Composable
fun MailListScreen(
    vm: MailViewModel,
    onOpen: (MailSummary) -> Unit,
    onTriage: () -> Unit,
    onCompose: () -> Unit,
    onAccounts: () -> Unit,
    onSettings: () -> Unit,
) {
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val selection by vm.selection.collectAsStateWithLifecycle()
    val search by vm.search.collectAsStateWithLifecycle()

    ModalNavigationDrawer(
        drawerState = drawer,
        gesturesEnabled = selection.isEmpty(),
        drawerContent = {
            ModalDrawerSheet(drawerContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh) {
                FolderDrawer(
                    vm,
                    onPick = { ref -> vm.openFolder(ref); scope.launch { drawer.close() } },
                    onSettings = { scope.launch { drawer.close() }; onSettings() },
                    onAccounts = { scope.launch { drawer.close() }; onAccounts() },
                )
            }
        },
    ) {
        val listState = rememberLazyListState()
        // Bottom bar slides away while scrolling down, back when scrolling up.
        var barVisible by remember { mutableStateOf(true) }
        val hideOnScroll = remember {
            object : NestedScrollConnection {
                override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                    if (available.y < -6f) barVisible = false
                    if (available.y > 6f) barVisible = true
                    return Offset.Zero
                }
            }
        }
        val accounts by vm.accounts.collectAsStateWithLifecycle()
        Column(Modifier.fillMaxSize()) {
            when {
                selection.isNotEmpty() -> SelectionBar(vm, selection.size)
                search != null -> SearchBar(vm, search!!.query)
                else -> NormalHeader(vm, onMenu = { scope.launch { drawer.open() } })
            }
            StatusNotes(vm)
            Box(Modifier.weight(1f).nestedScroll(hideOnScroll)) {
                MailList(vm, listState, onOpen, onAccounts)
            }
            AnimatedVisibility(
                visible = accounts.isNotEmpty() && selection.isEmpty() && search == null && barVisible,
                enter = slideInVertically { it } + fadeIn(),
                exit = slideOutVertically { it } + fadeOut(),
            ) {
                BottomBar(onTriage = onTriage, onCompose = onCompose)
            }
        }
    }
}

/** Thumb-reach actions under the list (never covers rows or stars). */
@Composable
private fun BottomBar(onTriage: () -> Unit, onCompose: () -> Unit) {
    val n = LocalNeutrals.current
    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background)) {
        HorizontalDivider(color = n.divider)
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PressableButton(
                onClick = onTriage,
                modifier = Modifier.weight(1f),
                container = n.hover, content = n.text,
            ) {
                Icon(Icons.Outlined.Style, null, modifier = Modifier.size(18.dp))
                Text("  Triage", style = MaterialTheme.typography.titleMedium)
            }
            PressableButton(
                onClick = onCompose,
                modifier = Modifier.weight(1f),
                container = MaterialTheme.colorScheme.primary, content = MaterialTheme.colorScheme.onPrimary,
            ) {
                Icon(Icons.Outlined.Edit, null, modifier = Modifier.size(18.dp))
                Text("  Write", style = MaterialTheme.typography.titleMedium)
            }
        }
    }
}

/** Pill button that shrinks slightly while pressed. */
@Composable
fun PressableButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    container: Color,
    content: Color,
    height: androidx.compose.ui.unit.Dp = 48.dp,
    body: @Composable RowScope.() -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.95f else 1f, spring(stiffness = Spring.StiffnessMediumLow), label = "press")
    Row(
        modifier
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .height(height)
            .clip(RoundedCornerShape(height / 2))
            .background(container)
            .clickable(interactionSource = interaction, indication = androidx.compose.material3.ripple(), onClick = onClick)
            .padding(horizontal = 18.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        androidx.compose.runtime.CompositionLocalProvider(androidx.compose.material3.LocalContentColor provides content) { body() }
    }
}

// --- Headers ---------------------------------------------------------------

@Composable
private fun NormalHeader(vm: MailViewModel, onMenu: () -> Unit) {
    val n = LocalNeutrals.current
    val current by vm.current.collectAsStateWithLifecycle()
    val visible by vm.visible.collectAsStateWithLifecycle()
    val folders by vm.folders.collectAsStateWithLifecycle()
    val account = current.accountId?.let { vm.account(it) }
    @Suppress("UNUSED_VARIABLE") val f = folders // recompose title when folders load
    Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onMenu) { Icon(Icons.Outlined.Menu, "Folders") }
        Spacer(Modifier.weight(1f))
        IconButton(onClick = { vm.openSearch() }) { Icon(Icons.Outlined.Search, "Search", tint = n.secondary) }
    }
    Text(vm.folderName(current), style = MaterialTheme.typography.headlineLarge, modifier = Modifier.padding(horizontal = 20.dp))
    val unread = visible.count { !it.seen }
    Row(Modifier.padding(horizontal = 20.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        if (account != null) {
            AccountDot(account.colorIndex)
            Text("  ${account.email} · ", style = MaterialTheme.typography.bodyMedium, color = n.secondary)
        }
        Text(if (unread > 0) "$unread unread" else "All read", style = MaterialTheme.typography.bodyMedium, color = n.secondary)
    }
    Spacer(Modifier.height(6.dp))
}

@Composable
private fun SearchBar(vm: MailViewModel, initial: String) {
    val n = LocalNeutrals.current
    var q by remember { mutableStateOf(initial) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { if (initial.isEmpty()) runCatching { focus.requestFocus() } }
    Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = { vm.closeSearch() }) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Close search") }
        TextField(
            value = q, onValueChange = { q = it; vm.searchLocal(it) }, // instant, from the offline archive
            placeholder = { Text("Search all mail", color = n.tertiary) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { vm.search(q) }),
            colors = plainFieldColors(),
            modifier = Modifier.weight(1f).focusRequester(focus),
        )
        if (q.isNotEmpty()) IconButton(onClick = { q = ""; vm.search("") }) { Icon(Icons.Outlined.Close, "Clear", tint = n.secondary) }
    }
    val st by vm.search.collectAsStateWithLifecycle()
    val cur = st
    if (cur != null && cur.query.length >= 2 && !cur.loading) {
        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (cur.fromArchive) "${cur.results.size} found on the phone" else "${cur.results.size} found on the server",
                style = MaterialTheme.typography.labelMedium, color = n.tertiary, modifier = Modifier.weight(1f),
            )
            if (cur.fromArchive) TextButton(onClick = { vm.searchServer(q) }) { Text("Search on server") }
        }
    }
    HorizontalDivider(color = n.divider)
}

@Composable
private fun SelectionBar(vm: MailViewModel, count: Int) {
    val n = LocalNeutrals.current
    var moving by remember { mutableStateOf<List<MailSummary>?>(null) }
    val items = vm.selectedItems()
    val anyUnread = items.any { !it.seen }
    val anyUnstarred = items.any { !it.flagged }
    val oneAccount = items.map { it.accountId }.distinct().size == 1
    Row(
        Modifier.fillMaxWidth().background(n.hover).padding(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = { vm.clearSelection() }) { Icon(Icons.Outlined.Close, "Cancel selection") }
        Text("$count", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
        IconButton(onClick = { vm.setSeen(items, anyUnread); vm.clearSelection() }) {
            Icon(if (anyUnread) Icons.Outlined.MarkEmailRead else Icons.Outlined.MarkEmailUnread, if (anyUnread) "Mark read" else "Mark unread")
        }
        IconButton(onClick = { vm.setFlagged(items, anyUnstarred); vm.clearSelection() }) {
            Icon(if (anyUnstarred) Icons.Outlined.StarOutline else Icons.Outlined.Star, if (anyUnstarred) "Star" else "Unstar")
        }
        IconButton(onClick = { moving = items }, enabled = oneAccount) {
            Icon(Icons.AutoMirrored.Outlined.DriveFileMove, "Move")
        }
        IconButton(onClick = { vm.delete(items) }) { Icon(Icons.Outlined.Delete, "Delete", tint = DangerRed) }
        IconButton(onClick = { vm.selectAll() }) { Icon(Icons.Outlined.SelectAll, "Select all") }
    }
    moving?.let { FolderSheet(vm, it, onDismiss = { moving = null }) }
}

@Composable
private fun StatusNotes(vm: MailViewModel) {
    val n = LocalNeutrals.current
    val offline by vm.offline.collectAsStateWithLifecycle()
    val deviceOnline by vm.deviceOnline.collectAsStateWithLifecycle()
    val reasons by vm.offlineReason.collectAsStateWithLifecycle()
    var showReason by remember { mutableStateOf(false) }
    val errors by vm.errors.collectAsStateWithLifecycle()
    val search by vm.search.collectAsStateWithLifecycle()
    if (offline.isNotEmpty()) {
        Row(Modifier.padding(horizontal = 20.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.CloudOff, null, tint = n.tertiary, modifier = Modifier.size(14.dp))
            Text(
                if (!deviceOnline) "  Offline · showing saved mail. Changes sync when you're back online."
                else "  Can't reach the mail server · showing saved mail.",
                style = MaterialTheme.typography.labelMedium, color = n.tertiary, modifier = Modifier.weight(1f),
            )
            if (deviceOnline) {
                TextButton(onClick = { showReason = true }) { Text("Why?") }
                TextButton(onClick = { vm.refresh() }) { Text("Retry") }
            }
        }
    }
    if (showReason) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { showReason = false },
            title = { Text("Can't reach the mail server") },
            text = {
                androidx.compose.foundation.text.selection.SelectionContainer {
                    Text(
                        offline.joinToString("\n\n") { id -> "${vm.account(id)?.email ?: id}:\n${reasons[id] ?: "unknown error"}" } +
                            "\n\nSettings → Connection test checks each server address.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            },
            confirmButton = { TextButton(onClick = { showReason = false }) { Text("OK") } },
        )
    }
    if (search?.local == true) {
        Text("Server unreachable · searching saved mail only", style = MaterialTheme.typography.labelMedium,
            color = n.tertiary, modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp))
    }
    errors.forEach { (id, msg) ->
        val a = vm.account(id) ?: return@forEach
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
                .background(DangerRed.copy(alpha = 0.10f), RoundedCornerShape(8.dp))
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AccountDot(a.colorIndex)
            Text("  ${a.email}: $msg", style = MaterialTheme.typography.labelMedium, color = DangerRed,
                modifier = Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
            TextButton(onClick = { vm.refresh() }) { Text("Retry") }
        }
    }
    HorizontalDivider(color = n.divider)
}

// --- List ------------------------------------------------------------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MailList(vm: MailViewModel, listState: LazyListState, onOpen: (MailSummary) -> Unit, onAccounts: () -> Unit) {
    val n = LocalNeutrals.current
    val accounts by vm.accounts.collectAsStateWithLifecycle()
    val conversations by vm.conversations.collectAsStateWithLifecycle()
    val refreshing by vm.refreshing.collectAsStateWithLifecycle()
    val selection by vm.selection.collectAsStateWithLifecycle()
    val paging by vm.paging.collectAsStateWithLifecycle()
    val current by vm.current.collectAsStateWithLifecycle()
    val search by vm.search.collectAsStateWithLifecycle()
    val self by vm.selfAddresses.collectAsStateWithLifecycle()
    val byId = accounts.associateBy { it.id }
    val (hasMore, loadingMore) = paging

    PullToRefreshBox(
        isRefreshing = refreshing,
        onRefresh = { if (search != null) search?.query?.let { vm.search(it) } else vm.refresh() },
        modifier = Modifier.fillMaxSize(),
    ) {
        when {
            accounts.isEmpty() ->
                EmptyState("No accounts yet", "Add a Gmail or IMAP account to get started.", "Add account", onAccounts)
            search != null && search!!.query.isBlank() ->
                EmptyState("Search", "Sender, recipient, subject or text. Results appear as you type.", null, null)
            search?.loading == true ->
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            conversations.isEmpty() && !refreshing ->
                EmptyState(if (search != null) "No results" else "Nothing here", if (search != null) "Try other words." else "Pull down to refresh.", null, null)
            else -> LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = PaddingValues(bottom = 24.dp)) {
                items(conversations, key = { it.key }) { c ->
                    // Rows slide/fade when they appear, move or are deleted.
                    Column(Modifier.animateItem()) {
                    val acc = byId[c.latest.accountId]
                    ConversationRow(
                        c = c,
                        account = acc,
                        chips = remember(c, current, acc?.isGmail) { rowChips(vm, c, acc, current) },
                        onChip = { full -> vm.openFolder(FolderRef(c.latest.accountId, full)) },
                        showAccount = accounts.size > 1 && (current.accountId == null || search != null),
                        selfAddresses = self,
                        selectionMode = selection.isNotEmpty(),
                        selected = c.keys.all { it in selection },
                        onClick = {
                            if (selection.isNotEmpty()) vm.toggleSelect(c.keys) else onOpen(c.latest)
                        },
                        onLongClick = { vm.toggleSelect(c.keys) },
                        onStar = { vm.setFlagged(if (c.flagged) c.messages.filter { it.flagged } else listOf(c.latest), !c.flagged) },
                        onDelete = { vm.delete(c.messages) },
                        onToggleRead = { vm.setSeen(c.messages, c.unread) },
                    )
                    HorizontalDivider(color = n.divider, modifier = Modifier.padding(start = 20.dp))
                    }
                }
                if (hasMore && search == null) {
                    item(key = "more") {
                        LaunchedEffect(conversations.size) { vm.loadMore() }
                        Box(Modifier.fillMaxWidth().padding(20.dp), contentAlignment = Alignment.Center) {
                            if (loadingMore) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                            else TextButton(onClick = { vm.loadMore() }) { Text("Load older mail") }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
private fun ConversationRow(
    c: Conversation,
    account: Account?,
    showAccount: Boolean,
    selfAddresses: Set<String>,
    selectionMode: Boolean,
    selected: Boolean,
    chips: List<RowChip> = emptyList(),
    onChip: (String) -> Unit = {},
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onStar: () -> Unit,
    onDelete: () -> Unit,
    onToggleRead: () -> Unit,
) {
    val n = LocalNeutrals.current
    val unread = c.unread
    val state = rememberSwipeToDismissBoxState(
        confirmValueChange = { v ->
            when (v) {
                SwipeToDismissBoxValue.EndToStart -> { onDelete(); true }
                SwipeToDismissBoxValue.StartToEnd -> { onToggleRead(); false }
                SwipeToDismissBoxValue.Settled -> true
            }
        },
        positionalThreshold = { it * 0.35f },
    )
    SwipeToDismissBox(
        state = state,
        enableDismissFromStartToEnd = !selectionMode,
        enableDismissFromEndToStart = !selectionMode,
        backgroundContent = {
            val dir = state.dismissDirection
            val color by animateColorAsState(
                when (dir) {
                    SwipeToDismissBoxValue.EndToStart -> DangerRed
                    SwipeToDismissBoxValue.StartToEnd -> SkipBlue
                    else -> Color.Transparent
                }, label = "swipe-bg",
            )
            Box(
                Modifier.fillMaxSize().background(color).padding(horizontal = 24.dp),
                contentAlignment = if (dir == SwipeToDismissBoxValue.StartToEnd) Alignment.CenterStart else Alignment.CenterEnd,
            ) {
                when (dir) {
                    SwipeToDismissBoxValue.EndToStart -> Icon(Icons.Outlined.Delete, "Delete", tint = Color.White)
                    SwipeToDismissBoxValue.StartToEnd -> Icon(
                        if (unread) Icons.Outlined.MarkEmailRead else Icons.Outlined.MarkEmailUnread, "Toggle read", tint = Color.White,
                    )
                    else -> Unit
                }
            }
        },
    ) {
        Row(
            Modifier.fillMaxWidth()
                .background(if (selected) n.hover else MaterialTheme.colorScheme.background)
                .combinedClickable(onClick = onClick, onLongClick = onLongClick)
                .padding(start = 8.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Box(Modifier.width(28.dp).padding(top = 2.dp), contentAlignment = Alignment.Center) {
                if (selectionMode) {
                    Icon(
                        if (selected) Icons.Outlined.CheckCircle else Icons.Outlined.RadioButtonUnchecked,
                        if (selected) "Selected" else "Not selected",
                        tint = if (selected) SkipBlue else n.tertiary, modifier = Modifier.size(20.dp),
                    )
                } else if (unread) {
                    Box(Modifier.padding(top = 5.dp).size(8.dp).background(SkipBlue, CircleShape))
                }
            }
            Column(Modifier.weight(1f).padding(start = 4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (showAccount && account != null) {
                        AccountDot(account.colorIndex, 7.dp)
                        Spacer(Modifier.width(6.dp))
                    }
                    Text(
                        c.senders(selfAddresses),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = if (unread) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (unread) n.text else n.secondary,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                        // Takes all free space, so the date always sits at the right edge.
                        modifier = Modifier.weight(1f),
                    )
                    if (c.size > 1) {
                        Text(" ${c.size}", style = MaterialTheme.typography.labelMedium, color = n.tertiary)
                    }
                    if (c.hasAttachments) {
                        Icon(Icons.Outlined.AttachFile, "Has attachments", tint = n.tertiary,
                            modifier = Modifier.padding(start = 6.dp).size(14.dp))
                    }
                    Text(shortDate(c.latest.date), style = MaterialTheme.typography.labelMedium, color = n.tertiary,
                        maxLines = 1, modifier = Modifier.padding(start = 8.dp))
                }
                Text(
                    c.latest.subject,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (unread) n.text else n.secondary,
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
                if (chips.isNotEmpty()) {
                    LabelChips(chips, enabled = !selectionMode, onChip = onChip)
                } else if (c.latest.unsubscribe.isNotEmpty()) {
                    Text("Newsletter", style = MaterialTheme.typography.labelMedium, color = n.tertiary, modifier = Modifier.padding(top = 2.dp))
                }
            }
            val starScale = remember { androidx.compose.animation.core.Animatable(1f) }
            var lastFlag by remember { mutableStateOf(c.flagged) }
            LaunchedEffect(c.flagged) {
                if (c.flagged != lastFlag) {
                    lastFlag = c.flagged
                    starScale.animateTo(1.45f, tween(110))
                    starScale.animateTo(1f, spring(dampingRatio = Spring.DampingRatioMediumBouncy))
                }
            }
            IconButton(onClick = onStar, modifier = Modifier.size(36.dp).graphicsLayer { scaleX = starScale.value; scaleY = starScale.value }) {
                Icon(
                    if (c.flagged) Icons.Outlined.Star else Icons.Outlined.StarOutline,
                    if (c.flagged) "Unstar" else "Star",
                    tint = if (c.flagged) StarYellow else n.tertiary,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

// --- Drawer ------------------------------------------------------------------

fun roleIcon(role: FolderRole): ImageVector = when (role) {
    FolderRole.INBOX -> Icons.Outlined.Inbox
    FolderRole.SENT -> Icons.AutoMirrored.Outlined.Send
    FolderRole.DRAFTS -> Icons.Outlined.Drafts
    FolderRole.TRASH -> Icons.Outlined.Delete
    FolderRole.JUNK -> Icons.Outlined.Report
    FolderRole.ARCHIVE, FolderRole.ALL -> Icons.Outlined.Archive
    FolderRole.FLAGGED -> Icons.Outlined.Star
    else -> Icons.AutoMirrored.Outlined.Label
}

@Composable
private fun FolderDrawer(vm: MailViewModel, onPick: (FolderRef) -> Unit, onSettings: () -> Unit, onAccounts: () -> Unit) {
    val n = LocalNeutrals.current
    val accounts by vm.accounts.collectAsStateWithLifecycle()
    val folders by vm.folders.collectAsStateWithLifecycle()
    val current by vm.current.collectAsStateWithLifecycle()
    val lists by vm.lists.collectAsStateWithLifecycle()
    val colors = NavigationDrawerItemDefaults.colors(
        selectedContainerColor = n.hover,
        unselectedContainerColor = Color.Transparent,
        selectedTextColor = n.text, unselectedTextColor = n.text,
        selectedIconColor = n.text, unselectedIconColor = n.secondary,
    )
    fun unread(accountId: String, folder: String) = lists["$accountId|$folder"]?.items?.count { !it.seen } ?: 0

    LaunchedEffect(accounts) { accounts.forEach { vm.loadFolders(it.id, quiet = true) } }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 16.dp)) {
        Text("Maily", style = MaterialTheme.typography.headlineLarge, modifier = Modifier.padding(start = 16.dp, bottom = 12.dp))
        if (accounts.size > 1) {
            val total = accounts.sumOf { unread(it.id, "INBOX") }
            NavigationDrawerItem(
                label = { Text("All inboxes") },
                icon = { Icon(Icons.Outlined.AllInbox, null) },
                badge = { if (total > 0) Text("$total", color = n.secondary) },
                selected = current == FolderRef.AllInboxes,
                onClick = { onPick(FolderRef.AllInboxes) },
                colors = colors,
            )
        }
        accounts.forEach { a ->
            Spacer(Modifier.height(12.dp))
            Row(Modifier.padding(start = 16.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                AccountDot(a.colorIndex)
                Text("  ${a.displayName}", style = MaterialTheme.typography.labelMedium, color = n.secondary,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            val list = folders[a.id] ?: listOf(MailFolder("INBOX", "INBOX", "", FolderRole.INBOX))
            val system = list.filter { it.role != FolderRole.NONE && it.role != FolderRole.IMPORTANT }
            val custom = list.filter { it.role == FolderRole.NONE }
            system.forEach { f ->
                val ref = FolderRef(a.id, f.fullName)
                val count = if (f.role == FolderRole.INBOX) unread(a.id, f.fullName) else 0
                NavigationDrawerItem(
                    label = { Text(f.displayName) },
                    icon = { Icon(roleIcon(f.role), null) },
                    badge = { if (count > 0) Text("$count", color = n.secondary) },
                    selected = current == ref,
                    onClick = { onPick(ref) },
                    colors = colors,
                    modifier = Modifier.height(44.dp),
                )
            }
            custom.forEach { f ->
                val ref = FolderRef(a.id, f.fullName)
                val depth = if (f.path.isBlank()) 0 else f.path.count { it == '/' || it == '.' } + 1
                NavigationDrawerItem(
                    label = { Text(f.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    icon = { Box(Modifier.padding(start = (depth * 12).dp).size(10.dp).background(folderColor(f), CircleShape)) },
                    selected = current == ref,
                    onClick = { onPick(ref) },
                    colors = colors,
                    modifier = Modifier.height(44.dp),
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        HorizontalDivider(color = n.divider)
        Spacer(Modifier.height(8.dp))
        NavigationDrawerItem(label = { Text("Settings") }, icon = { Icon(Icons.Outlined.Settings, null) },
            selected = false, onClick = onSettings, colors = colors)
        NavigationDrawerItem(label = { Text("Accounts") }, icon = { Icon(Icons.Outlined.ManageAccounts, null) },
            selected = false, onClick = onAccounts, colors = colors)
    }
}


/** A folder/label tag on a list row: [full] is the IMAP folder to open, [label] what's shown. */
data class RowChip(val full: String, val label: String, val color: Color)

private const val MAX_CHIPS = 2

/**
 * Where each conversation lives. Gmail: its user labels (minus the folder being viewed).
 * Other servers: the message's folder when it differs from the one on screen (search results).
 */
private fun rowChips(vm: MailViewModel, c: Conversation, acc: Account?, current: FolderRef): List<RowChip> {
    val accountId = c.latest.accountId
    val names: List<String> = if (acc?.isGmail == true) {
        c.messages.flatMap { it.labels }.distinct()
    } else {
        c.messages.map { it.folder }.distinct().filter { f ->
            vm.roleOf(accountId, f) !in setOf(FolderRole.INBOX, FolderRole.ALL)
        }
    }
    return names.filter { it != current.folder }.map { full ->
        val top = full.substringBefore('/')
        RowChip(
            full = full,
            label = vm.folderName(FolderRef(accountId, full)),
            // Same color for a whole branch (all "2-areas/…" labels match).
            color = Color(app.swipemail.data.AccountColors[(top.lowercase().hashCode() and 0x7fffffff) % app.swipemail.data.AccountColors.size]),
        )
    }
}

@Composable
private fun LabelChips(chips: List<RowChip>, enabled: Boolean, onChip: (String) -> Unit) {
    val n = LocalNeutrals.current
    Row(Modifier.padding(top = 5.dp), verticalAlignment = Alignment.CenterVertically) {
        chips.take(MAX_CHIPS).forEach { chip ->
            Row(
                Modifier.padding(end = 6.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(n.hover)
                    .clickable(enabled = enabled) { onChip(chip.full) }
                    .padding(horizontal = 7.dp, vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(6.dp).background(chip.color, CircleShape))
                Spacer(Modifier.width(5.dp))
                Text(
                    chip.label, style = MaterialTheme.typography.labelSmall, color = n.secondary,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 140.dp),
                )
            }
        }
        if (chips.size > MAX_CHIPS) {
            Text("+${chips.size - MAX_CHIPS}", style = MaterialTheme.typography.labelSmall, color = n.tertiary)
        }
    }
}
