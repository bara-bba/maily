package app.swipemail

import android.app.Activity
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import app.swipemail.mail.GoogleAuth
import app.swipemail.ui.AccountsScreen
import app.swipemail.ui.AddImapScreen
import app.swipemail.ui.ComposeScreen
import app.swipemail.ui.InboxScreen
import app.swipemail.ui.MailViewModel
import app.swipemail.ui.ReaderScreen
import app.swipemail.ui.SwipeMailTheme
import app.swipemail.ui.TriageScreen

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            SwipeMailTheme { App() }
        }
    }
}

@Composable
private fun App(vm: MailViewModel = viewModel()) {
    val nav = rememberNavController()
    val ctx = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    val lastDelete by vm.lastDelete.collectAsStateWithLifecycle()

    // Google consent screens (adding an account, or re-auth when a grant expires).
    val authLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { res ->
        if (res.resultCode == Activity.RESULT_OK) {
            val result = runCatching { GoogleAuth.resultFromIntent(ctx, res.data) }.getOrNull()
            vm.onGoogleAuthResult(result)
        } else {
            vm.onAuthCancelled()
        }
    }
    LaunchedEffect(Unit) {
        vm.authIntents.collect { pi ->
            authLauncher.launch(IntentSenderRequest.Builder(pi.intentSender).build())
        }
    }
    LaunchedEffect(Unit) {
        vm.messages.collect { snackbar.showSnackbar(it, duration = SnackbarDuration.Short) }
    }
    LaunchedEffect(lastDelete) {
        val d = lastDelete ?: return@LaunchedEffect
        val r = snackbar.showSnackbar(
            "Deleted “${d.summary.subject.take(40)}”",
            actionLabel = "Undo",
            duration = SnackbarDuration.Short,
        )
        if (r == SnackbarResult.ActionPerformed) vm.undoDelete() else vm.dismissUndo()
    }

    // Surface sets LocalContentColor, so default Text/Icon colors follow light/dark theme.
    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
        contentColor = MaterialTheme.colorScheme.onBackground,
    ) {
    Box(Modifier.fillMaxSize().safeDrawingPadding()) {
        NavHost(navController = nav, startDestination = "inbox") {
            composable("inbox") {
                InboxScreen(
                    vm = vm,
                    onOpen = { nav.navigate("reader/" + Uri.encode(it.key)) },
                    onTriage = { nav.navigate("triage") },
                    onCompose = { vm.newDraft(); nav.navigate("compose") },
                    onAccounts = { nav.navigate("accounts") },
                )
            }
            composable("triage") {
                TriageScreen(vm, onBack = { nav.popBackStack() }, onOpen = { nav.navigate("reader/" + Uri.encode(it.key)) })
            }
            composable("reader/{key}") { entry ->
                val key = Uri.decode(entry.arguments?.getString("key").orEmpty())
                ReaderScreen(vm, key, onBack = { nav.popBackStack() }, onReply = { nav.navigate("compose") })
            }
            composable("compose") { ComposeScreen(vm, onClose = { nav.popBackStack() }) }
            composable("accounts") {
                AccountsScreen(vm, onBack = { nav.popBackStack() }, onAddImap = { nav.navigate("add-imap") })
            }
            composable("add-imap") { AddImapScreen(vm, onDone = { nav.popBackStack() }) }
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(bottom = 96.dp))
    }
    }
}
