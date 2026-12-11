package app.swipemail.mail

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/** What happened to a folder last time we saw it. */
data class CachedList(val uidValidity: Long, val items: List<MailSummary>, val hasMore: Boolean)

enum class OpType { DELETE, MOVE, SEEN, UNSEEN, FLAG, UNFLAG }

/** A server change made while offline (or not yet synced). Applied in order. */
data class PendingOp(
    val id: Long,
    val accountId: String,
    val folder: String,
    val uids: List<Long>,
    val type: OpType,
    val target: String? = null,
    /** Not sent before this time (the Undo window). */
    val notBefore: Long = 0,
    val attempts: Int = 0,
    val lastError: String? = null,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("a", accountId).put("f", folder)
        .put("u", JSONArray(uids)).put("t", type.name).put("to", target ?: JSONObject.NULL)
        .put("nb", notBefore).put("n", attempts).put("err", lastError ?: JSONObject.NULL)

    companion object {
        fun fromJson(o: JSONObject) = PendingOp(
            id = o.getLong("id"),
            accountId = o.getString("a"),
            folder = o.getString("f"),
            uids = o.getJSONArray("u").let { a -> (0 until a.length()).map { a.getLong(it) } },
            type = OpType.valueOf(o.getString("t")),
            target = if (o.isNull("to")) null else o.getString("to"),
            notBefore = o.optLong("nb", 0),
            attempts = o.optInt("n", 0),
            lastError = if (o.isNull("err")) null else o.optString("err"),
        )
    }
}

/**
 * Offline storage. Folder listings and the op queue live in filesDir (kept);
 * message bodies live in cacheDir (Android may clear them when space is low).
 */
class MailCache(context: Context) {
    private val lists = File(context.filesDir, "mail").apply { mkdirs() }
    private val bodies = File(context.cacheDir, "bodies").apply { mkdirs() }
    private val opsFile = File(context.filesDir, "pending-ops.json")
    private val lock = Any()

    private fun hash(s: String): String =
        MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }.take(20)

    private fun listFile(accountId: String, folder: String) = File(File(lists, accountId).apply { mkdirs() }, hash(folder) + ".json")

    // --- Folder listings -------------------------------------------------

    fun loadList(accountId: String, folder: String): CachedList? = synchronized(lock) {
        val f = listFile(accountId, folder)
        if (!f.exists()) return null
        runCatching {
            val o = JSONObject(f.readText())
            val arr = o.getJSONArray("items")
            CachedList(
                o.getLong("v"),
                (0 until arr.length()).map { MailSummary.fromJson(arr.getJSONObject(it)) },
                o.optBoolean("more", true),
            )
        }.getOrNull()
    }

    fun saveList(accountId: String, folder: String, list: CachedList) = synchronized(lock) {
        val arr = JSONArray()
        list.items.take(MAX_CACHED).forEach { arr.put(it.toJson()) }
        val o = JSONObject().put("v", list.uidValidity).put("more", list.hasMore || list.items.size > MAX_CACHED).put("items", arr)
        atomicWrite(listFile(accountId, folder), o.toString())
    }

    fun loadFolders(accountId: String): List<MailFolder>? = synchronized(lock) {
        val f = File(File(lists, accountId), "folders.json")
        if (!f.exists()) return null
        runCatching {
            val a = JSONArray(f.readText())
            (0 until a.length()).map { MailFolder.fromJson(a.getJSONObject(it)) }
        }.getOrNull()
    }

    fun saveFolders(accountId: String, folders: List<MailFolder>) = synchronized(lock) {
        val a = JSONArray(); folders.forEach { a.put(it.toJson()) }
        atomicWrite(File(File(lists, accountId).apply { mkdirs() }, "folders.json"), a.toString())
    }

    // --- Bodies ------------------------------------------------------------

    fun loadBody(key: String): MailBody? {
        val f = File(bodies, hash(key) + ".json")
        if (!f.exists()) return null
        return runCatching { MailBody.fromJson(JSONObject(f.readText())) }.getOrNull()
    }

    fun saveBody(key: String, body: MailBody) {
        runCatching {
            atomicWrite(File(bodies, hash(key) + ".json"), body.toJson().toString())
            // Keep the newest 400 bodies.
            val files = bodies.listFiles()?.sortedByDescending { it.lastModified() } ?: return
            files.drop(400).forEach { it.delete() }
        }
    }

    fun attachmentDir(key: String): File = File(bodies, "att-" + hash(key)).apply { mkdirs() }

    // --- Pending ops -------------------------------------------------------

    fun ops(): List<PendingOp> = synchronized(lock) {
        if (!opsFile.exists()) return emptyList()
        runCatching {
            val a = JSONArray(opsFile.readText())
            (0 until a.length()).map { PendingOp.fromJson(a.getJSONObject(it)) }
        }.getOrDefault(emptyList())
    }

    fun addOp(op: PendingOp) = synchronized(lock) { writeOps(ops() + op) }

    fun removeOp(id: Long) = synchronized(lock) { writeOps(ops().filterNot { it.id == id }) }

    fun removeOps(ids: Collection<Long>) = synchronized(lock) { writeOps(ops().filterNot { it.id in ids }) }

    fun updateOp(op: PendingOp) = synchronized(lock) { writeOps(ops().map { if (it.id == op.id) op else it }) }

    fun removeOps(accountId: String) = synchronized(lock) { writeOps(ops().filterNot { it.accountId == accountId }) }

    private fun writeOps(list: List<PendingOp>) {
        val a = JSONArray(); list.forEach { a.put(it.toJson()) }
        atomicWrite(opsFile, a.toString())
    }

    /** Hide messages with a queued delete/move and show queued read/star changes. */
    fun applyPending(items: List<MailSummary>): List<MailSummary> {
        val ops = ops()
        if (ops.isEmpty()) return items
        val gone = mutableSetOf<String>()
        val flags = mutableMapOf<String, (MailSummary) -> MailSummary>()
        ops.forEach { op ->
            op.uids.forEach { uid ->
                val key = "${op.accountId}|${op.folder}|$uid"
                when (op.type) {
                    OpType.DELETE, OpType.MOVE -> gone += key
                    OpType.SEEN -> flags[key] = { it.copy(seen = true) }
                    OpType.UNSEEN -> flags[key] = { it.copy(seen = false) }
                    OpType.FLAG -> flags[key] = { it.copy(flagged = true) }
                    OpType.UNFLAG -> flags[key] = { it.copy(flagged = false) }
                }
            }
        }
        return items.filterNot { it.key in gone }.map { m -> flags[m.key]?.invoke(m) ?: m }
    }

    fun clearAccount(accountId: String) = synchronized(lock) {
        File(lists, accountId).deleteRecursively()
        writeOps(ops().filterNot { it.accountId == accountId })
    }

    private fun atomicWrite(f: File, text: String) {
        val tmp = File(f.parentFile, f.name + ".tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
    }

    companion object {
        const val MAX_CACHED = 500
    }
}
