package app.swipemail.sync

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import app.swipemail.data.AccountStore
import app.swipemail.mail.ArchiveDb
import app.swipemail.mail.MailClient
import java.util.concurrent.TimeUnit

/**
 * Builds and maintains the offline archive (headers + text of every email).
 * Each run works for up to ~8 minutes (WorkManager's limit is 10), then queues the next run
 * until everything is downloaded. Afterwards a daily run picks up new mail and removes
 * messages deleted elsewhere.
 */
class ArchiveWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {

    override suspend fun doWork(): Result {
        val ctx = applicationContext
        val store = AccountStore(ctx)
        val client = MailClient(ctx, store)
        val db = ArchiveDb.get(ctx)
        val deadline = System.currentTimeMillis() + RUN_MS
        var moreLeft = false
        val accounts = store.accounts.value
        try {
            for (a in accounts) {
                val folders = try { client.archiveFolders(a) } catch (_: Exception) { moreLeft = true; continue }
                for (folder in folders) {
                    if (System.currentTimeMillis() > deadline) { moreLeft = true; break }
                    try {
                        // 1. Reconcile: which messages exist on the server right now?
                        val (validity, serverUids) = client.uidList(a, folder.fullName)
                        db.setFolderState(a.id, folder.fullName, validity, serverUids.size)
                        val known = db.knownUids(a.id, folder.fullName)
                        val serverSet = serverUids.toHashSet()
                        db.removeUids(a.id, folder.fullName, known.filterNot { it in serverSet })

                        // 2. Headers for messages we don't have yet, newest first.
                        val missing = serverUids.filterNot { it in known }.sortedDescending()
                        for (chunk in missing.chunked(HEADER_BATCH)) {
                            if (System.currentTimeMillis() > deadline) { moreLeft = true; break }
                            db.insertHeaders(a.id, folder.fullName, client.archiveHeaders(a, folder.fullName, chunk))
                        }

                        // 3. Text for the search index, newest first.
                        while (System.currentTimeMillis() < deadline) {
                            val next = db.needingText(a.id, folder.fullName, TEXT_BATCH)
                            if (next.isEmpty()) break
                            client.archiveText(a, folder.fullName, next).forEach { (uid, text) ->
                                db.setText(a.id, folder.fullName, uid, text)
                            }
                        }
                        if (db.needingText(a.id, folder.fullName, 1).isNotEmpty()) moreLeft = true
                    } catch (_: Exception) {
                        moreLeft = true // network hiccup: continue next run
                    }
                }
            }
        } finally {
            accounts.forEach { client.disconnect(it.id) }
        }
        if (moreLeft) continueLater(ctx, inputData.getBoolean(KEY_ANY_NETWORK, false))
        return Result.success()
    }

    companion object {
        private const val RUN_MS = 8 * 60_000L
        private const val HEADER_BATCH = 300
        private const val TEXT_BATCH = 25
        private const val CHAIN = "archive-chain"
        private const val DAILY = "archive-daily"
        private const val KEY_ANY_NETWORK = "anyNetwork"

        private fun constraints(anyNetwork: Boolean) = Constraints.Builder()
            .setRequiredNetworkType(if (anyNetwork) NetworkType.CONNECTED else NetworkType.UNMETERED)
            .setRequiresCharging(!anyNetwork)
            .build()

        /** Daily upkeep on Wi-Fi while charging (also kicks off the first full download). */
        fun schedule(ctx: Context) {
            val wm = WorkManager.getInstance(ctx)
            wm.enqueueUniquePeriodicWork(
                DAILY, ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<ArchiveWorker>(1, TimeUnit.DAYS).setConstraints(constraints(false)).build(),
            )
            continueLater(ctx, anyNetwork = false, replace = false)
        }

        /** "Download now" from Settings: any network, no charger needed. */
        fun startNow(ctx: Context) = continueLater(ctx, anyNetwork = true, replace = true)

        private fun continueLater(ctx: Context, anyNetwork: Boolean, replace: Boolean = true) {
            val req = OneTimeWorkRequestBuilder<ArchiveWorker>()
                .setConstraints(constraints(anyNetwork))
                .setInputData(workDataOf(KEY_ANY_NETWORK to anyNetwork))
                .build()
            WorkManager.getInstance(ctx).enqueueUniqueWork(
                CHAIN, if (replace) ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.KEEP, req,
            )
        }

        fun stop(ctx: Context) {
            WorkManager.getInstance(ctx).cancelUniqueWork(CHAIN)
        }
    }
}
