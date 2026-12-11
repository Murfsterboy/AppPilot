package com.batterysleuth

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

data class LevelPoint(val t: Long, val level: Int, val charging: Boolean)

/** Time spent and battery share for one key (an app package or one of the [Keys]). */
data class Usage(val key: String, val ms: Long, val pct: Double)

/**
 * Stores three things:
 *  - level: every change in battery level (for the chart),
 *  - drain: each 1% drop split between the apps that were on screen while it happened,
 *  - bg:    apps that were running in the background while the screen was off.
 */
class Db private constructor(ctx: Context) : SQLiteOpenHelper(ctx, "sleuth.db", null, 1) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE level(t INTEGER NOT NULL, level INTEGER NOT NULL, charging INTEGER NOT NULL)")
        db.execSQL("CREATE INDEX level_t ON level(t)")
        db.execSQL("CREATE TABLE drain(t INTEGER NOT NULL, key TEXT NOT NULL, ms INTEGER NOT NULL, pct REAL NOT NULL)")
        db.execSQL("CREATE INDEX drain_t ON drain(t)")
        db.execSQL("CREATE TABLE bg(t INTEGER NOT NULL, pkg TEXT NOT NULL, ms INTEGER NOT NULL)")
        db.execSQL("CREATE INDEX bg_t ON bg(t)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {}

    fun addLevel(t: Long, level: Int, charging: Boolean) {
        writableDatabase.insert("level", null, ContentValues().apply {
            put("t", t)
            put("level", level)
            put("charging", if (charging) 1 else 0)
        })
    }

    fun addDrain(t: Long, drain: List<Usage>, bg: Map<String, Long>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            for (u in drain) {
                db.insert("drain", null, ContentValues().apply {
                    put("t", t); put("key", u.key); put("ms", u.ms); put("pct", u.pct)
                })
            }
            for ((pkg, ms) in bg) {
                db.insert("bg", null, ContentValues().apply {
                    put("t", t); put("pkg", pkg); put("ms", ms)
                })
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    /** Level changes since [since], starting with the level in force at [since] if known. */
    fun levels(since: Long): List<LevelPoint> {
        val out = ArrayList<LevelPoint>()
        val db = readableDatabase
        db.rawQuery(
            "SELECT level, charging FROM level WHERE t < ? ORDER BY t DESC LIMIT 1",
            arrayOf(since.toString())
        ).use { c ->
            if (c.moveToFirst()) out += LevelPoint(since, c.getInt(0), c.getInt(1) != 0)
        }
        db.rawQuery(
            "SELECT t, level, charging FROM level WHERE t >= ? ORDER BY t",
            arrayOf(since.toString())
        ).use { c ->
            while (c.moveToNext()) out += LevelPoint(c.getLong(0), c.getInt(1), c.getInt(2) != 0)
        }
        return out
    }

    fun drain(since: Long): List<Usage> {
        val out = ArrayList<Usage>()
        readableDatabase.rawQuery(
            "SELECT key, SUM(ms), SUM(pct) FROM drain WHERE t >= ? GROUP BY key",
            arrayOf(since.toString())
        ).use { c ->
            while (c.moveToNext()) out += Usage(c.getString(0), c.getLong(1), c.getDouble(2))
        }
        return out
    }

    fun background(since: Long): Map<String, Long> {
        val out = HashMap<String, Long>()
        readableDatabase.rawQuery(
            "SELECT pkg, SUM(ms) FROM bg WHERE t >= ? GROUP BY pkg",
            arrayOf(since.toString())
        ).use { c ->
            while (c.moveToNext()) out[c.getString(0)] = c.getLong(1)
        }
        return out
    }

    fun deleteBefore(t: Long) {
        val args = arrayOf(t.toString())
        val db = writableDatabase
        db.delete("level", "t < ?", args)
        db.delete("drain", "t < ?", args)
        db.delete("bg", "t < ?", args)
    }

    fun clear() = deleteBefore(Long.MAX_VALUE)

    companion object {
        @Volatile private var instance: Db? = null
        fun get(ctx: Context): Db = instance ?: synchronized(this) {
            instance ?: Db(ctx.applicationContext).also { instance = it }
        }
    }
}
