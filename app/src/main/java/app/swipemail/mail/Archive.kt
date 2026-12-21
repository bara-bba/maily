package app.swipemail.mail

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.util.Date

/** Header data the archive stores for every message. */
data class ArchiveHeader(
    val uid: Long,
    val messageId: String?,
    val fromName: String,
    val fromAddress: String,
    val recipients: String,
    val subject: String,
    val date: Long,
    val seen: Boolean,
    val flagged: Boolean,
)

data class ArchiveStats(val headers: Int, val withText: Int, val serverTotal: Int, val bytes: Long)

/**
 * Offline copy of every email (headers + plain text, no images/attachments) with a full-text
 * index, so search is instant and works without network.
 * One row per (account, folder, uid); FTS4 table shares the rowid.
 */
class ArchiveDb private constructor(context: Context) :
    SQLiteOpenHelper(context.applicationContext, "archive.db", null, 1) {

    private val dbFile = context.applicationContext.getDatabasePath("archive.db")

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE msgs(
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                account TEXT NOT NULL, folder TEXT NOT NULL, uid INTEGER NOT NULL,
                msgid TEXT, from_name TEXT, from_addr TEXT, recipients TEXT, subject TEXT,
                date INTEGER, seen INTEGER, flagged INTEGER, body_done INTEGER NOT NULL DEFAULT 0,
                UNIQUE(account, folder, uid))"""
        )
        db.execSQL("CREATE INDEX msgs_date ON msgs(account, date DESC)")
        db.execSQL("CREATE INDEX msgs_body ON msgs(account, folder, body_done, date DESC)")
        db.execSQL("CREATE INDEX msgs_msgid ON msgs(account, msgid)")
        // unicode61 folds case and accents (è → e); fall back to the plain tokenizer if unavailable.
        try {
            db.execSQL("CREATE VIRTUAL TABLE fts USING fts4(subject, sender, recipients, body, tokenize=unicode61)")
        } catch (_: Exception) {
            db.execSQL("CREATE VIRTUAL TABLE fts USING fts4(subject, sender, recipients, body)")
        }
        db.execSQL("CREATE TABLE meta(account TEXT, folder TEXT, validity INTEGER, total INTEGER, PRIMARY KEY(account, folder))")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    // --- Writing -----------------------------------------------------------------

    /** Remembers the folder's UIDVALIDITY; if it changed, the folder's rows are stale and dropped. */
    @Synchronized
    fun setFolderState(account: String, folder: String, validity: Long, total: Int) {
        val db = writableDatabase
        val old = db.rawQuery("SELECT validity FROM meta WHERE account=? AND folder=?", arrayOf(account, folder)).use {
            if (it.moveToFirst()) it.getLong(0) else null
        }
        if (old != null && old != validity) clearFolder(account, folder)
        db.insertWithOnConflict("meta", null, ContentValues().apply {
            put("account", account); put("folder", folder); put("validity", validity); put("total", total)
        }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    @Synchronized
    fun knownUids(account: String, folder: String): Set<Long> =
        readableDatabase.rawQuery("SELECT uid FROM msgs WHERE account=? AND folder=?", arrayOf(account, folder)).use { c ->
            val out = HashSet<Long>(c.count)
            while (c.moveToNext()) out += c.getLong(0)
            out
        }

    @Synchronized
    fun insertHeaders(account: String, folder: String, list: List<ArchiveHeader>) {
        if (list.isEmpty()) return
        val db = writableDatabase
        db.beginTransaction()
        try {
            list.forEach { h ->
                val id = db.insertWithOnConflict("msgs", null, ContentValues().apply {
                    put("account", account); put("folder", folder); put("uid", h.uid)
                    put("msgid", h.messageId); put("from_name", h.fromName); put("from_addr", h.fromAddress)
                    put("recipients", h.recipients); put("subject", h.subject); put("date", h.date)
                    put("seen", if (h.seen) 1 else 0); put("flagged", if (h.flagged) 1 else 0)
                }, SQLiteDatabase.CONFLICT_IGNORE)
                if (id > 0) {
                    db.insert("fts", null, ContentValues().apply {
                        put("docid", id); put("subject", h.subject)
                        put("sender", "${h.fromName} ${h.fromAddress}"); put("recipients", h.recipients); put("body", "")
                    })
                }
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    /** Next messages still missing their text, newest first: (uid). */
    @Synchronized
    fun needingText(account: String, folder: String, limit: Int): List<Long> =
        readableDatabase.rawQuery(
            "SELECT uid FROM msgs WHERE account=? AND folder=? AND body_done=0 ORDER BY date DESC LIMIT $limit",
            arrayOf(account, folder),
        ).use { c -> buildList { while (c.moveToNext()) add(c.getLong(0)) } }

    @Synchronized
    fun setText(account: String, folder: String, uid: Long, text: String) {
        val db = writableDatabase
        val id = db.rawQuery("SELECT id FROM msgs WHERE account=? AND folder=? AND uid=?", arrayOf(account, folder, uid.toString()))
            .use { if (it.moveToFirst()) it.getLong(0) else return }
        db.beginTransaction()
        try {
            db.execSQL("UPDATE fts SET body=? WHERE docid=?", arrayOf<Any>(text, id))
            db.execSQL("UPDATE msgs SET body_done=1 WHERE id=?", arrayOf<Any>(id))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    @Synchronized
    fun removeUids(account: String, folder: String, uids: Collection<Long>) {
        if (uids.isEmpty()) return
        val db = writableDatabase
        db.beginTransaction()
        try {
            uids.chunked(500).forEach { chunk ->
                val inList = chunk.joinToString(",")
                db.execSQL("DELETE FROM fts WHERE docid IN (SELECT id FROM msgs WHERE account=? AND folder=? AND uid IN ($inList))",
                    arrayOf(account, folder))
                db.execSQL("DELETE FROM msgs WHERE account=? AND folder=? AND uid IN ($inList)", arrayOf(account, folder))
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    /** Drop rows for messages you deleted/moved in the app (matched by Message-ID across folders). */
    @Synchronized
    fun removeByMessageIds(account: String, ids: Collection<String>) {
        if (ids.isEmpty()) return
        val db = writableDatabase
        ids.forEach { mid ->
            db.execSQL("DELETE FROM fts WHERE docid IN (SELECT id FROM msgs WHERE account=? AND msgid=?)", arrayOf(account, mid))
            db.execSQL("DELETE FROM msgs WHERE account=? AND msgid=?", arrayOf(account, mid))
        }
    }

    @Synchronized
    fun updateFlags(account: String, msgId: String, seen: Boolean?, flagged: Boolean?) {
        val cv = ContentValues().apply {
            seen?.let { put("seen", if (it) 1 else 0) }
            flagged?.let { put("flagged", if (it) 1 else 0) }
        }
        if (cv.size() > 0) writableDatabase.update("msgs", cv, "account=? AND msgid=?", arrayOf(account, msgId))
    }

    @Synchronized
    fun clearFolder(account: String, folder: String) {
        val db = writableDatabase
        db.execSQL("DELETE FROM fts WHERE docid IN (SELECT id FROM msgs WHERE account=? AND folder=?)", arrayOf(account, folder))
        db.execSQL("DELETE FROM msgs WHERE account=? AND folder=?", arrayOf(account, folder))
    }

    @Synchronized
    fun clearAccount(account: String) {
        val db = writableDatabase
        db.execSQL("DELETE FROM fts WHERE docid IN (SELECT id FROM msgs WHERE account=?)", arrayOf(account))
        db.execSQL("DELETE FROM msgs WHERE account=?", arrayOf(account))
        db.execSQL("DELETE FROM meta WHERE account=?", arrayOf(account))
    }

    @Synchronized
    fun clearAll() {
        val db = writableDatabase
        db.execSQL("DELETE FROM fts"); db.execSQL("DELETE FROM msgs"); db.execSQL("DELETE FROM meta")
        db.execSQL("VACUUM")
    }

    // --- Reading -----------------------------------------------------------------

    /**
     * Instant full-text search. Every word must match (prefix match, so "fatt" finds "fattura").
     * [account] null = all accounts.
     */
    @Synchronized
    fun search(query: String, account: String?, limit: Int = 300): List<MailSummary> {
        val words = query.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length >= 2 }
        if (words.isEmpty()) return emptyList()
        val match = words.joinToString(" ") { "$it*" }
        val sql = buildString {
            append("SELECT m.account, m.folder, m.uid, m.msgid, m.from_name, m.from_addr, m.recipients, m.subject, m.date, m.seen, m.flagged ")
            append("FROM fts JOIN msgs m ON m.id = fts.docid WHERE fts MATCH ? ")
            if (account != null) append("AND m.account = ? ")
            append("ORDER BY m.date DESC LIMIT $limit")
        }
        val args = if (account != null) arrayOf(match, account) else arrayOf(match)
        return runCatching {
            readableDatabase.rawQuery(sql, args).use { c ->
                buildList {
                    while (c.moveToNext()) add(
                        MailSummary(
                            accountId = c.getString(0), folder = c.getString(1), uid = c.getLong(2),
                            fromName = c.getString(4).orEmpty(), fromAddress = c.getString(5).orEmpty(),
                            to = c.getString(6).orEmpty().split(", ").filter { it.isNotBlank() }, cc = emptyList(),
                            subject = c.getString(7).orEmpty(), date = c.getLong(8).takeIf { it > 0 }?.let { Date(it) },
                            seen = c.getInt(9) == 1, flagged = c.getInt(10) == 1, hasAttachments = false,
                            messageId = c.getString(3), inReplyTo = null, references = emptyList(), unsubscribe = emptyList(),
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    @Synchronized
    fun stats(): ArchiveStats {
        val db = readableDatabase
        val (h, t) = db.rawQuery("SELECT COUNT(*), SUM(body_done) FROM msgs", null).use {
            if (it.moveToFirst()) it.getInt(0) to it.getInt(1) else 0 to 0
        }
        val total = db.rawQuery("SELECT SUM(total) FROM meta", null).use { if (it.moveToFirst()) it.getInt(0) else 0 }
        return ArchiveStats(h, t, total, dbFile.length())
    }

    companion object {
        @Volatile private var instance: ArchiveDb? = null
        fun get(context: Context): ArchiveDb =
            instance ?: synchronized(this) { instance ?: ArchiveDb(context).also { instance = it } }
    }
}
