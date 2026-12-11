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
import app.swipemail.data.AccountStore
import app.swipemail.data.AppSettings
import app.swipemail.data.SettingsStore
import app.swipemail.mail.CachedList
import app.swipemail.mail.MailCache
import app.swipemail.mail.MailClient
import app.swipemail.mail.isOffline
import app.swipemail.mail.merged
import java.util.concurrent.TimeUnit

/**
 * Periodic background job: pushes queued offline changes, checks every INBOX for
 * new mail, adds it to the offline cache and posts notifications.
 */
class MailCheckWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {

    override suspend fun doWork(): Result {
        val ctx = applicationContext
        val store = AccountStore(ctx)
        val settings = SettingsStore(ctx)
        val cache = MailCache(ctx)
        val client = MailClient(ctx, store)
        val accounts = store.accounts.value
        try {
            // 1. Sync changes made while offline.
            for (op in cache.ops()) {
                if (op.notBefore > System.currentTimeMillis()) continue // still in its Undo window
                val a = store.get(op.accountId) ?: run { cache.removeOp(op.id); null } ?: continue
                try {
                    client.apply(a, op); cache.removeOp(op.id)
                } catch (e: Exception) {
                    if (e.isOffline()) break
                    if (op.attempts + 1 >= 3) cache.removeOp(op.id)
                    else cache.updateOp(op.copy(attempts = op.attempts + 1, lastError = e.message))
                }
            }
            // 2. Sync each INBOX: new mail + read/star/deleted changes, saved to the offline cache,
            //    then download the content of the newest emails so they open instantly.
            for (a in accounts) {
                try {
                    val last = settings.lastUid(a.id)
                    val old = cache.loadList(a.id, "INBOX")
                    val list: CachedList = if (old != null && old.items.isNotEmpty() && old.uidValidity != 0L) {
                        client.sync(a, "INBOX", old.uidValidity, old.items.minOf { it.uid }, old.items.maxOf { it.uid })
                            ?.let { old.merged(it) }
                            ?: client.fetchPage(a, "INBOX").let { CachedList(it.uidValidity, it.items, it.hasMore) }
                    } else {
                        client.fetchPage(a, "INBOX").let { CachedList(it.uidValidity, it.items, it.hasMore) }
                    }
                    cache.saveList(a.id, "INBOX", list)

                    val top = list.items.maxOfOrNull { it.uid } ?: 0L
                    val fresh = if (last == null) emptyList() else list.items.filter { it.uid > last && !it.seen }
                    if (top > 0) settings.setLastUid(a.id, top)
                    if (fresh.isNotEmpty() && settings.settings.value.notifications) {
                        Notifier.notify(ctx, a, cache.applyPending(fresh))
                    }

                    list.items.take(PREFETCH).forEach { m ->
                        if (cache.loadBody(m.key) == null) {
                            runCatching { cache.saveBody(m.key, client.loadBody(a, m.folder, m.uid)) }
                        }
                    }
                } catch (_: Exception) {
                    // Offline, expired Google grant, etc.: try again next run.
                }
            }
        } finally {
            accounts.forEach { client.disconnect(it.id) }
        }
        return Result.success()
    }

    companion object {
        private const val PERIODIC = "mail-check"
        /** Newest emails whose content is downloaded in the background. */
        private const val PREFETCH = 20
        private const val ONCE = "mail-check-now"

        private val constraints = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

        fun schedule(ctx: Context, s: AppSettings) {
            val wm = WorkManager.getInstance(ctx)
            if (!s.notifications) {
                wm.cancelUniqueWork(PERIODIC)
                return
            }
            val req = PeriodicWorkRequestBuilder<MailCheckWorker>(s.checkMinutes.coerceAtLeast(15).toLong(), TimeUnit.MINUTES)
                .setConstraints(constraints)
                .build()
            wm.enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.UPDATE, req)
        }

        fun runOnce(ctx: Context) {
            val req = OneTimeWorkRequestBuilder<MailCheckWorker>().setConstraints(constraints).build()
            WorkManager.getInstance(ctx).enqueueUniqueWork(ONCE, ExistingWorkPolicy.REPLACE, req)
        }
    }
}
