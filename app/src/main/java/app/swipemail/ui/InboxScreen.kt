package app.swipemail.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.ManageAccounts
import androidx.compose.material.icons.outlined.MarkEmailRead
import androidx.compose.material.icons.outlined.MarkEmailUnread
import androidx.compose.material.icons.outlined.Style
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.swipemail.data.Account
import app.swipemail.mail.MailSummary

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InboxScreen(
    vm: MailViewModel,
    onOpen: (MailSummary) -> Unit,
    onTriage: () -> Unit,
    onCompose: () -> Unit,
    onAccounts: () -> Unit,
) {
    val accounts by vm.accounts.collectAsStateWithLifecycle()
    val inbox by vm.inbox.collectAsStateWithLifecycle()
    val filter by vm.filter.collectAsStateWithLifecycle()
    val loading by vm.loading.collectAsStateWithLifecycle()
    val errors by vm.errors.collectAsStateWithLifecycle()
    val n = LocalNeutrals.current
    val byId = accounts.associateBy { it.id }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            // Header
            Row(
                Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Inbox", style = MaterialTheme.typography.headlineLarge, modifier = Modifier.weight(1f))
                IconButton(onClick = onAccounts) { Icon(Icons.Outlined.ManageAccounts, "Accounts", tint = n.secondary) }
            }
            Text(
                if (inbox.isEmpty()) "Nothing here" else "${inbox.count { !it.seen }} unread · ${inbox.size} total",
                style = MaterialTheme.typography.bodyMedium, color = n.secondary,
                modifier = Modifier.padding(horizontal = 20.dp),
            )

            if (accounts.size > 1) {
                Row(
                    Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    NotionChip("All", selected = filter == null, dotIndex = null) { vm.setFilter(null) }
                    accounts.forEach { a ->
                        NotionChip(a.displayName, selected = filter == a.id, dotIndex = a.colorIndex) { vm.setFilter(a.id) }
                    }
                }
            } else {
                Spacer(Modifier.height(8.dp))
            }

            errors.forEach { (id, msg) ->
                val a = byId[id] ?: return@forEach
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
                        .background(DangerRed.copy(alpha = 0.08f), RoundedCornerShape(8.dp))
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AccountDot(a.colorIndex)
                    Text("  ${a.email}: $msg", style = MaterialTheme.typography.bodyMedium, color = DangerRed,
                        modifier = Modifier.weight(1f), maxLines = 3, overflow = TextOverflow.Ellipsis)
                    TextButton(onClick = { vm.refresh() }) { Text("Retry") }
                }
            }

            HorizontalDivider(color = n.divider)

            PullToRefreshBox(isRefreshing = loading, onRefresh = { vm.refresh() }, modifier = Modifier.weight(1f)) {
                if (accounts.isEmpty()) {
                    EmptyState("No accounts yet", "Add a Gmail or IMAP account to get started.", "Add account", onAccounts)
                } else if (inbox.isEmpty() && !loading) {
                    EmptyState("Inbox zero", "Nothing left. Pull down to refresh.", null, null)
                } else {
                    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 120.dp)) {
                        items(inbox, key = { it.key }) { s ->
                            SwipeRow(
                                s = s,
                                account = byId[s.accountId],
                                showAccount = accounts.size > 1 && filter == null,
                                onOpen = { onOpen(s) },
                                onDelete = { vm.delete(s) },
                                onToggleRead = { vm.markSeen(s, !s.seen) },
                            )
                            HorizontalDivider(color = n.divider, modifier = Modifier.padding(start = 20.dp))
                        }
                    }
                }
            }
        }

        if (accounts.isNotEmpty()) {
            Column(
                Modifier.align(Alignment.BottomEnd).padding(20.dp),
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                SmallFloatingActionButton(
                    onClick = onCompose,
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    contentColor = n.text,
                ) { Icon(Icons.Outlined.Edit, "Compose") }
                ExtendedFloatingActionButton(
                    onClick = onTriage,
                    icon = { Icon(Icons.Outlined.Style, null) },
                    text = { Text("Triage") },
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                    shape = RoundedCornerShape(14.dp),
                )
            }
        }
    }
}

@Composable
private fun NotionChip(label: String, selected: Boolean, dotIndex: Int?, onClick: () -> Unit) {
    val n = LocalNeutrals.current
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        leadingIcon = if (dotIndex != null) {
            { AccountDot(dotIndex) }
        } else null,
        shape = RoundedCornerShape(6.dp),
        colors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = n.hover,
            selectedLabelColor = n.text,
            labelColor = n.secondary,
        ),
        border = FilterChipDefaults.filterChipBorder(
            enabled = true, selected = selected,
            borderColor = n.divider, selectedBorderColor = n.divider,
        ),
    )
}

/** List row: swipe left to delete, swipe right to toggle read. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SwipeRow(
    s: MailSummary,
    account: Account?,
    showAccount: Boolean,
    onOpen: () -> Unit,
    onDelete: () -> Unit,
    onToggleRead: () -> Unit,
) {
    val n = LocalNeutrals.current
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
                        if (s.seen) Icons.Outlined.MarkEmailUnread else Icons.Outlined.MarkEmailRead,
                        "Toggle read", tint = Color.White,
                    )
                    else -> Unit
                }
            }
        },
    ) {
        Row(
            Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background)
                .clickable(onClick = onOpen).padding(horizontal = 20.dp, vertical = 12.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Box(Modifier.width(14.dp).padding(top = 7.dp)) {
                if (!s.seen) Box(Modifier.size(7.dp).background(SkipBlue, CircleShape))
            }
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (showAccount && account != null) {
                        AccountDot(account.colorIndex, 7.dp)
                        Spacer(Modifier.width(6.dp))
                    }
                    Text(
                        s.fromName,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = if (s.seen) FontWeight.Normal else FontWeight.SemiBold,
                        color = if (s.seen) n.secondary else n.text,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Text(shortDate(s.date), style = MaterialTheme.typography.labelMedium, color = n.tertiary)
                }
                Text(
                    s.subject,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (s.seen) n.secondary else n.text,
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
                if (s.unsubscribe.isNotEmpty()) {
                    Text("Newsletter", style = MaterialTheme.typography.labelMedium, color = n.tertiary,
                        modifier = Modifier.padding(top = 2.dp))
                }
            }
        }
    }
}

@Composable
fun EmptyState(title: String, subtitle: String, action: String?, onAction: (() -> Unit)?) {
    val n = LocalNeutrals.current
    Column(
        Modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(title, style = MaterialTheme.typography.titleLarge)
        Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = n.secondary, modifier = Modifier.padding(top = 6.dp))
        if (action != null && onAction != null) {
            TextButton(onClick = onAction, modifier = Modifier.padding(top = 12.dp)) { Text(action) }
        }
    }
}
