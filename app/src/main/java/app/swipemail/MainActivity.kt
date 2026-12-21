package app.swipemail

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import app.swipemail.mail.GoogleAuth
import app.swipemail.mail.MailSummary
import app.swipemail.sync.Notifier
import app.swipemail.ui.AccountsScreen
import app.swipemail.ui.AddImapScreen
import app.swipemail.ui.ComposeScreen
import app.swipemail.ui.ImportScreen
import app.swipemail.ui.MailListScreen
import app.swipemail.ui.MailViewModel
import app.swipemail.ui.MailyTheme
import app.swipemail.ui.SettingsScreen
import app.swipemail.ui.ThreadScreen
import app.swipemail.ui.TriageScreen
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

class MainActivity : ComponentActivity() {
    /** Message key from a tapped notification, consumed by the UI. */
    private val openKey = mutableStateOf<String?>(null)
    /** .eml files opened or shared into the app. */
    private val emlUris = mutableStateOf<List<Uri>>(emptyList())

    private fun readEml(intent: Intent?) {
        intent ?: return
        val uris: List<Uri> = when (intent.action) {
            Intent.ACTION_VIEW -> listOfNotNull(intent.data)
            Intent.ACTION_SEND -> listOfNotNull(
                if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                else @Suppress("DEPRECATION") intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
            )
            Intent.ACTION_SEND_MULTIPLE ->
                (if (Build.VERSION.SDK_INT >= 33) intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
                else @Suppress("DEPRECATION") intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)).orEmpty()
            else -> emptyList()
        }
        if (uris.isNotEmpty()) emlUris.value = uris
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        Notifier.ensureChannel(this)
        openKey.value = intent?.getStringExtra(Notifier.EXTRA_KEY)
        readEml(intent)
        setContent {
            MailyTheme {
                App(openKey.value, onOpenKeyHandled = { openKey.value = null },
                    emlUris = emlUris.value, onEmlHandled = { emlUris.value = emptyList() })
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.getStringExtra(Notifier.EXTRA_KEY)?.let { openKey.value = it }
        readEml(intent)
    }
}

/** Pop only if [route] is on top, so double "back" calls can't close the inbox too. */
private fun NavHostController.popIf(routePrefix: String) {
    if (currentBackStackEntry?.destination?.route?.startsWith(routePrefix) == true) popBackStack()
}

@Composable
private fun App(
    openKey: String?,
    onOpenKeyHandled: () -> Unit,
    emlUris: List<Uri> = emptyList(),
    onEmlHandled: () -> Unit = {},
    vm: MailViewModel = viewModel(),
) {
    val nav = rememberNavController()
    val ctx = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    val lastAction by vm.lastAction.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()

    fun openMessage(s: MailSummary) {
        if (vm.isDraftsFolder(s)) nav.navigate("editdraft/" + Uri.encode(s.key))
        else nav.navigate("thread/" + Uri.encode(s.key))
    }

    // Google consent screens (adding an account, or re-auth when a grant expires).
    val authLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { res ->
        if (res.resultCode == Activity.RESULT_OK) {
            vm.onGoogleAuthResult(runCatching { GoogleAuth.resultFromIntent(ctx, res.data) }.getOrNull())
        } else {
            vm.onAuthCancelled()
        }
    }
    LaunchedEffect(Unit) {
        vm.authIntents.collect { pi -> authLauncher.launch(IntentSenderRequest.Builder(pi.intentSender).build()) }
    }

    // Ask once for notification permission (Android 13+).
    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    LaunchedEffect(settings.notifications) {
        val prefs = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)
        if (settings.notifications && Build.VERSION.SDK_INT >= 33 && !Notifier.canNotify(ctx) &&
            !prefs.getBoolean("askedNotif", false)
        ) {
            prefs.edit().putBoolean("askedNotif", true).apply()
            notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    // Tapped a notification: open that message once it's loaded.
    LaunchedEffect(openKey) {
        val key = openKey ?: return@LaunchedEffect
        val s = withTimeoutOrNull(8_000) {
            vm.lists.first { vm.summary(key) != null }
            vm.summary(key)
        }
        onOpenKeyHandled()
        if (s != null) openMessage(s)
    }

    // Back from background: Gmail may have dropped the connection and new mail may be waiting.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { vm.onResume() }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { vm.onPause() }

    // .eml opened/shared from a file manager → import screen.
    LaunchedEffect(emlUris) {
        if (emlUris.isNotEmpty()) {
            vm.prepareImport(emlUris)
            onEmlHandled()
            nav.navigate("import")
        }
    }

    LaunchedEffect(Unit) {
        vm.messages.collect { snackbar.showSnackbar(it, duration = SnackbarDuration.Short) }
    }
    LaunchedEffect(lastAction) {
        val d = lastAction ?: return@LaunchedEffect
        val r = snackbar.showSnackbar(
            if (d.items.size == 1) "${d.label}: “${d.items.first().subject.take(36)}”" else d.label,
            actionLabel = "Undo",
            duration = SnackbarDuration.Short,
        )
        if (r == SnackbarResult.ActionPerformed) vm.undo() else vm.dismissUndo()
    }

    // Surface sets LocalContentColor, so default Text/Icon colors follow light/dark theme.
    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
        contentColor = MaterialTheme.colorScheme.onBackground,
    ) {
        Box(Modifier.fillMaxSize().safeDrawingPadding()) {
            NavHost(
                navController = nav,
                startDestination = "list",
                // Screens slide in from the right and fade; back reverses it.
                enterTransition = { slideInHorizontally(tween(260)) { it / 4 } + fadeIn(tween(220)) },
                exitTransition = { slideOutHorizontally(tween(260)) { -it / 8 } + fadeOut(tween(180)) },
                popEnterTransition = { slideInHorizontally(tween(260)) { -it / 8 } + fadeIn(tween(220)) },
                popExitTransition = { slideOutHorizontally(tween(260)) { it / 4 } + fadeOut(tween(180)) },
            ) {
                composable("list") {
                    MailListScreen(
                        vm = vm,
                        onOpen = { openMessage(it) },
                        onTriage = { nav.navigate("triage") },
                        onCompose = { vm.newDraft(); nav.navigate("compose") },
                        onAccounts = { nav.navigate("accounts") },
                        onSettings = { nav.navigate("settings") },
                    )
                }
                composable("triage") {
                    TriageScreen(vm, onBack = { nav.popIf("triage") }, onOpen = { openMessage(it) })
                }
                composable("thread/{key}") { entry ->
                    val key = Uri.decode(entry.arguments?.getString("key").orEmpty())
                    ThreadScreen(vm, key, onBack = { nav.popIf("thread") }, onCompose = { nav.navigate("compose") })
                }
                composable("editdraft/{key}") { entry ->
                    val key = Uri.decode(entry.arguments?.getString("key").orEmpty())
                    LaunchedEffect(key) {
                        val s = vm.summary(key)
                        if (s == null) { nav.popIf("editdraft"); return@LaunchedEffect }
                        vm.loadBody(s)
                        withTimeoutOrNull(10_000) { vm.bodies.first { it.containsKey(key) } }
                        vm.editDraft(s)
                        nav.navigate("compose") { popUpTo("list") }
                    }
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                }
                composable("compose") { ComposeScreen(vm, onClose = { nav.popIf("compose") }) }
                composable("accounts") {
                    AccountsScreen(vm, onBack = { nav.popIf("accounts") }, onAddImap = { nav.navigate("add-imap") })
                }
                composable("add-imap") { AddImapScreen(vm, onDone = { nav.popIf("add-imap") }) }
                composable("settings") {
                    SettingsScreen(vm, onBack = { nav.popIf("settings") }, onImport = { nav.navigate("import") })
                }
                composable("import") { ImportScreen(vm, onBack = { nav.popIf("import") }) }
            }
            SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(bottom = 84.dp))
        }
    }
}
