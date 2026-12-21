package app.swipemail.ui

import android.webkit.WebView
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.automirrored.outlined.DriveFileMove
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.swipemail.mail.MailSummary
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * One email at a time. Swipe left = delete, swipe right = skip.
 */
@Composable
fun TriageScreen(vm: MailViewModel, onBack: () -> Unit, onOpen: (MailSummary) -> Unit) {
    val deck by vm.deck.collectAsStateWithLifecycle()
    val bodies by vm.bodies.collectAsStateWithLifecycle()
    val accounts by vm.accounts.collectAsStateWithLifecycle()
    val skipped by vm.skippedCount.collectAsStateWithLifecycle()
    val n = LocalNeutrals.current
    val byId = accounts.associateBy { it.id }

    val top = deck.getOrNull(0)
    // Button presses play the same fly-out animation as a swipe.
    var fling by remember(top?.key) { mutableStateOf<Fling?>(null) }
    var moveTarget by remember { mutableStateOf<MailSummary?>(null) }
    moveTarget?.let { FolderSheet(vm, listOf(it), onDismiss = { moveTarget = null }) }
    val next = deck.getOrNull(1)

    // Prefetch bodies for the current and next card.
    // Download the current card and the next few ahead, so swiping never waits on the network.
    LaunchedEffect(top?.key) {
        top?.let { vm.loadBody(it) }
        deck.drop(1).take(3).forEach { vm.loadBody(it, prefetch = true) }
    }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back") }
            Text("Triage", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            val all by vm.triageAll.collectAsStateWithLifecycle()
            androidx.compose.material3.FilterChip(
                selected = !all,
                onClick = { vm.setTriageAll(!all) },
                label = { Text(if (all) "All" else "Unread") },
                shape = RoundedCornerShape(8.dp),
            )
            Text("  ${deck.size} left", style = MaterialTheme.typography.bodyMedium, color = n.secondary,
                modifier = Modifier.padding(end = 16.dp))
        }

        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
            val widthPx = with(LocalDensity.current) { maxWidth.toPx() }
            if (top == null) {
                Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("All caught up", style = MaterialTheme.typography.titleLarge)
                    val all by vm.triageAll.collectAsStateWithLifecycle()
                    if (!all) TextButton(onClick = { vm.setTriageAll(true) }) { Text("Include read emails") }
                    if (skipped > 0) {
                        TextButton(onClick = vm::resetSkipped) { Text("Review $skipped skipped") }
                    }
                    TextButton(onClick = onBack) { Text("Back to inbox") }
                }
            } else {
                if (next != null) {
                    MailCard(
                        s = next, body = bodies[next.key], colorIndex = byId[next.accountId]?.colorIndex ?: 0,
                        accountLabel = byId[next.accountId]?.displayName, vm = vm, interactive = false,
                        modifier = Modifier.fillMaxSize().graphicsLayer { scaleX = 0.95f; scaleY = 0.95f; translationY = 24f },
                    )
                }
                key(top.key) {
                    SwipeableCard(
                        widthPx = widthPx,
                        onDelete = { vm.delete(listOf(top)) },
                        onSkip = { vm.skip(top) },
                        onMove = { moveTarget = top },
                        fling = fling,
                        onFlingConsumed = { fling = null },
                    ) { fx, fy ->
                        Box(Modifier.fillMaxSize()) {
                            MailCard(
                                s = top, body = bodies[top.key], colorIndex = byId[top.accountId]?.colorIndex ?: 0,
                                accountLabel = byId[top.accountId]?.displayName, vm = vm, interactive = true,
                                onOpen = { onOpen(top) },
                                modifier = Modifier.fillMaxSize(),
                            )
                            val horizontal = abs(fx) >= abs(fy)
                            SwipeLabel("DELETE", DangerRed, Alignment.TopEnd, alpha = if (horizontal) (-fx * 3).coerceIn(0f, 1f) else 0f)
                            SwipeLabel("SKIP", SkipBlue, Alignment.TopStart, alpha = if (horizontal) (fx * 3).coerceIn(0f, 1f) else 0f)
                            SwipeLabel("MOVE", n.text, Alignment.BottomCenter, alpha = if (!horizontal) (-fy * 3).coerceIn(0f, 1f) else 0f)
                        }
                    }
                }
            }
        }

        // Buttons sit where the gestures go: ← delete, ↑ move, skip →. Tap the card to open it.
        if (top != null) {
            Row(
                Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, bottom = 20.dp, top = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Bottom,
            ) {
                RoundAction(Icons.Outlined.Delete, "Delete", DangerRed, size = 64.dp) { fling = Fling.LEFT }
                RoundAction(Icons.Outlined.ArrowUpward, "Move", n.text, size = 52.dp) { fling = Fling.UP }
                RoundAction(Icons.AutoMirrored.Outlined.ArrowForward, "Skip", SkipBlue, size = 64.dp) { fling = Fling.RIGHT }
            }
        }
    }
}

private enum class Fling { LEFT, RIGHT, UP }

/**
 * Card gestures: right = skip, left = delete, up = move to folder.
 * The dominant axis wins, so a diagonal drag never triggers two actions.
 */
@Composable
private fun SwipeableCard(
    widthPx: Float,
    onDelete: () -> Unit,
    onSkip: () -> Unit,
    onMove: () -> Unit,
    fling: Fling? = null,
    onFlingConsumed: () -> Unit = {},
    content: @Composable (fx: Float, fy: Float) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val x = remember { Animatable(0f) }
    val y = remember { Animatable(0f) }
    // New top card grows from the "next card" position into place.
    val enter = remember { Animatable(0f) }
    LaunchedEffect(Unit) { enter.animateTo(1f, spring(dampingRatio = 0.75f, stiffness = 500f)) }
    LaunchedEffect(fling) {
        when (fling) {
            Fling.LEFT -> { x.animateTo(-widthPx * 1.5f, tween(220)); onFlingConsumed(); onDelete() }
            Fling.RIGHT -> { x.animateTo(widthPx * 1.5f, tween(220)); onFlingConsumed(); onSkip() }
            Fling.UP -> {
                y.animateTo(-widthPx * 0.25f, tween(140))
                onFlingConsumed(); onMove()
                y.animateTo(0f, spring())
            }
            null -> Unit
        }
    }
    val threshold = widthPx * 0.3f
    val upThreshold = widthPx * 0.28f

    fun springBack() {
        scope.launch { x.animateTo(0f, spring()) }
        scope.launch { y.animateTo(0f, spring()) }
    }

    Box(
        Modifier
            .fillMaxSize()
            .offset { IntOffset(x.value.roundToInt(), y.value.roundToInt()) }
            .graphicsLayer {
                rotationZ = (x.value / widthPx) * 12f
                val sc = 0.95f + 0.05f * enter.value
                scaleX = sc; scaleY = sc
                translationY = 24f * (1f - enter.value)
            }
            .pointerInput(Unit) {
                detectDragGestures(
                    onDragEnd = {
                        val horizontal = abs(x.value) >= abs(y.value)
                        scope.launch {
                            when {
                                horizontal && x.value > threshold -> {
                                    x.animateTo(widthPx * 1.5f, tween(180)); onSkip()
                                }
                                horizontal && x.value < -threshold -> {
                                    x.animateTo(-widthPx * 1.5f, tween(180)); onDelete()
                                }
                                !horizontal && y.value < -upThreshold -> {
                                    onMove(); springBack()
                                }
                                else -> springBack()
                            }
                        }
                    },
                    onDragCancel = { springBack() },
                    onDrag = { change, drag ->
                        change.consume()
                        scope.launch {
                            x.snapTo(x.value + drag.x)
                            // Upward follows the finger; downward is resisted (no action there).
                            val dy = if (y.value + drag.y < 0f) drag.y else drag.y * 0.3f
                            y.snapTo(y.value + dy)
                        }
                    },
                )
            },
    ) {
        val w = if (widthPx > 0) widthPx else 1f
        content(x.value / w, y.value / w)
    }
}

@Composable
private fun MailCard(
    s: MailSummary,
    body: app.swipemail.mail.MailBody?,
    colorIndex: Int,
    accountLabel: String?,
    vm: MailViewModel,
    interactive: Boolean,
    modifier: Modifier = Modifier,
    onOpen: () -> Unit = {},
) {
    val n = LocalNeutrals.current
    val shape = RoundedCornerShape(16.dp)
    Column(
        modifier
            .shadow(if (interactive) 8.dp else 2.dp, shape)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh, shape)
            .border(1.dp, n.divider, shape)
            .clickable(enabled = interactive, onClick = onOpen)
            .padding(20.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            AccountDot(colorIndex)
            Text("  ${accountLabel ?: ""}", style = MaterialTheme.typography.labelMedium, color = n.tertiary,
                modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(shortDate(s.date), style = MaterialTheme.typography.labelMedium, color = n.tertiary)
        }
        Spacer(Modifier.height(14.dp))
        val targets = body?.unsubscribe ?: s.unsubscribe
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(s.fromName, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(s.fromAddress, style = MaterialTheme.typography.labelMedium, color = n.secondary, maxLines = 1,
                    overflow = TextOverflow.Ellipsis)
            }
            // Top of the card, far from the Undo snackbar at the bottom of the screen.
            if (interactive && targets.isNotEmpty()) {
                UnsubscribeButton(s, targets, onMail = { vm.unsubscribeByMail(s, it) }, compact = true,
                    modifier = Modifier.padding(start = 8.dp))
            }
        }
        Spacer(Modifier.height(12.dp))
        Text(s.subject, style = MaterialTheme.typography.titleLarge, maxLines = 4, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(12.dp))
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (interactive && body?.html != null) {
                // The real email, scaled to the card. Drags/taps go to the card, not the page.
                CardWebPreview(body)
            } else {
                Text(
                    body?.preview ?: "Loading…",
                    style = MaterialTheme.typography.bodyLarge,
                    color = n.secondary,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun CardWebPreview(body: app.swipemail.mail.MailBody) {
    val html = remember(body) { wrapHtml(body) }
    val shape = RoundedCornerShape(10.dp)
    Box(Modifier.fillMaxSize().clip(shape).background(Color.White, shape)) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { c ->
                WebView(c).apply {
                    isVerticalScrollBarEnabled = false
                    isHorizontalScrollBarEnabled = false
                    settings.javaScriptEnabled = false
                    settings.loadWithOverviewMode = true
                    settings.useWideViewPort = true
                    setBackgroundColor(android.graphics.Color.WHITE)
                }
            },
            update = { wv ->
                if (wv.tag != html) {
                    wv.tag = html
                    wv.loadDataWithBaseURL(null, html, "text/html", "utf-8", null)
                }
            },
        )
        // Fade at the bottom: there's more if you open it.
        Box(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(56.dp)
                .background(Brush.verticalGradient(listOf(Color.White.copy(alpha = 0f), Color.White))),
        )
        // Transparent layer on top: takes the touches so the WebView never scrolls or opens links,
        // and the card's swipe/tap handlers get them instead.
        Box(
            Modifier.matchParentSize().pointerInput(Unit) {
                awaitPointerEventScope { while (true) awaitPointerEvent() }
            },
        )
    }
}

@Composable
private fun androidx.compose.foundation.layout.BoxScope.SwipeLabel(
    text: String, color: Color, align: Alignment, alpha: Float,
) {
    if (alpha <= 0f) return
    Text(
        text,
        color = color,
        fontWeight = FontWeight.Bold,
        style = MaterialTheme.typography.titleMedium,
        modifier = Modifier
            .align(align)
            .padding(24.dp)
            .alpha(alpha)
            .border(2.dp, color, RoundedCornerShape(6.dp))
            .padding(horizontal = 10.dp, vertical = 4.dp),
    )
}

@Composable
private fun RoundAction(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    tint: Color,
    size: androidx.compose.ui.unit.Dp = 56.dp,
    onClick: () -> Unit,
) {
    val interaction = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by androidx.compose.animation.core.animateFloatAsState(if (pressed) 0.88f else 1f, spring(), label = "press")
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        FilledTonalIconButton(
            onClick = onClick,
            interactionSource = interaction,
            modifier = Modifier.size(size).graphicsLayer { scaleX = scale; scaleY = scale },
            shape = CircleShape,
            colors = IconButtonDefaults.filledTonalIconButtonColors(
                containerColor = tint.copy(alpha = 0.12f), contentColor = tint,
            ),
        ) { Icon(icon, label) }
        Text(label, style = MaterialTheme.typography.labelMedium, color = LocalNeutrals.current.secondary,
            modifier = Modifier.padding(top = 4.dp).width(64.dp), maxLines = 1,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center)
    }
}
