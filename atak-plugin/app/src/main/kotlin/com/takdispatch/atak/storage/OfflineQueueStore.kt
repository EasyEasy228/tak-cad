package com.takdispatch.atak.storage

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.takdispatch.core.xml.CotXmlSerializer
import java.time.Instant

data class QueuedCotRecord(
    val id: Long,
    val cotUid: String,
    val xmlPayload: String,
    val createdUtc: String
)

class OfflineQueueStore(context: Context) : SQLiteOpenHelper(context, DB_NAME, null, DB_VERSION) {

    companion object {
        private const val DB_NAME = "tak_dispatch_queue.db"
        private const val DB_VERSION = 1
        private const val TABLE = "cot_queue"
        const val STATUS_PENDING = "PENDING_SEND"
        const val STATUS_SENT = "SENT"
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                cot_uid TEXT NOT NULL,
                xml_payload TEXT NOT NULL,
                created_utc TEXT NOT NULL,
                status TEXT NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_cot_queue_status_time ON $TABLE(status, created_utc)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // v1 schema
    }

    fun enqueue(cotUid: String, xmlPayload: String, createdUtc: Instant = Instant.now()): Long {
        val values = ContentValues().apply {
            put("cot_uid", cotUid)
            put("xml_payload", xmlPayload)
            put("created_utc", CotXmlSerializer.formatUtc(createdUtc))
            put("status", STATUS_PENDING)
        }
        return writableDatabase.insert(TABLE, null, values)
    }

    fun pendingEntries(limit: Int = 100): List<QueuedCotRecord> {
        val result = mutableListOf<QueuedCotRecord>()
        readableDatabase.query(
            TABLE,
            arrayOf("id", "cot_uid", "xml_payload", "created_utc"),
            "status = ?",
            arrayOf(STATUS_PENDING),
            null,
            null,
            "created_utc ASC, id ASC",
            limit.toString()
        ).use { cursor ->
            while (cursor.moveToNext()) {
                result.add(
                    QueuedCotRecord(
                        id = cursor.getLong(0),
                        cotUid = cursor.getString(1),
                        xmlPayload = cursor.getString(2),
                        createdUtc = cursor.getString(3)
                    )
                )
            }
        }
        return result
    }

    fun markSent(id: Long) {
        val values = ContentValues().apply { put("status", STATUS_SENT) }
        writableDatabase.update(TABLE, values, "id = ?", arrayOf(id.toString()))
    }

    fun pruneOldSent(keepCount: Int = 200) {
        writableDatabase.execSQL(
            """
            DELETE FROM $TABLE
            WHERE status = '$STATUS_SENT'
              AND id NOT IN (
                  SELECT id FROM $TABLE WHERE status = '$STATUS_SENT' ORDER BY id DESC LIMIT $keepCount
              )
            """.trimIndent()
        )
    }
}
