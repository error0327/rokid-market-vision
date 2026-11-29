package dev.marketvision.app

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.time.Instant

internal class ProductCache(context: Context) : SQLiteOpenHelper(context, "market_facts.db", null, 1) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE facts (key TEXT PRIMARY KEY, payload TEXT NOT NULL, saved INTEGER NOT NULL)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    fun get(key: String): Pair<String, String>? = readableDatabase.query(
        "facts", arrayOf("payload", "saved"), "key=? AND saved>=?",
        arrayOf(key, (System.currentTimeMillis() - 30L * 24 * 60 * 60 * 1_000).toString()), null, null, null,
    ).use { rows ->
        if (rows.moveToFirst()) rows.getString(0) to Instant.ofEpochMilli(rows.getLong(1)).toString() else null
    }

    fun put(key: String, payload: String) {
        val values = ContentValues().apply {
            put("key", key)
            put("payload", payload)
            put("saved", System.currentTimeMillis())
        }
        writableDatabase.insertWithOnConflict("facts", null, values, SQLiteDatabase.CONFLICT_REPLACE)
        writableDatabase.execSQL("DELETE FROM facts WHERE key IN (SELECT key FROM facts ORDER BY saved DESC LIMIT -1 OFFSET 200)")
    }

    fun remove(key: String) {
        writableDatabase.delete("facts", "key=?", arrayOf(key))
    }
}
