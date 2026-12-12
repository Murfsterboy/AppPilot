package com.batterysleuth

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

data class LevelPoint(val t: Long, val level: Int, val charging: Boolean)

/** Time spent and battery share for one key (an app package or one of the [Keys]). */
data class Usage(val key: String, val ms: Long, val pct: Double)

/** Average measured battery current (mA) for an app, from [n] readings. */
data class Precise(val ma: Double, val n: Int)

/**
 * Tables:
 *  - level:   every change in battery level (for the chart),
 *  - drain:   each 1% drop split between what was on screen while it happened,
 *  - bg:      apps running in the background while the screen was off,
 *  - samples: precise-mode readings of battery current and the app on screen,
 *  - fixes:   when the user changed an app's settings (for before/after tracking),
 *  - health:  battery capacity estimates from charging sessions.
 */
class Db private constructor(ctx: Context) : SQLiteOpenHelper(ctx, "sleuth.db", null, 3) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE level(t INTEGER NOT NULL, level INTEGER NOT NULL, charging INTEGER NOT NULL)")
        db.execSQL("CREATE INDEX level_t ON level(t)")
        db.execSQL("CREATE TABLE drain(t INTEGER NOT NULL, key TEXT NOT NULL, ms INTEGER NOT NULL, pct REAL NOT NULL)")
        db.execSQL("CREATE INDEX drain_t ON drain(t)")
        db.execSQL("CREATE TABLE bg(t INTEGER NOT NULL, pkg TEXT NOT NULL, ms INTEGER NOT NULL)")
        db.execSQL("CREATE INDEX bg_t ON bg(t)")
        createV2(db)
        createV3(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) createV2(db)
        if (oldVersion < 3) createV3(db)
    }

    private fun createV3(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE temp(t INTEGER NOT NULL, tenths INTEGER NOT NULL, charging INTEGER NOT NULL)")
        db.execSQL("CREATE INDEX temp_t ON temp(t)")
    }

    private fun createV2(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE samples(t INTEGER NOT NULL, pkg TEXT NOT NULL, ma INTEGER NOT NULL)")
        db.execSQL("CREATE INDEX samples_t ON samples(t)")
        db.execSQL("CREATE TABLE fixes(pkg TEXT PRIMARY KEY, t INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE health(t INTEGER NOT NULL, mah INTEGER NOT NULL)")
    }

    // ---- writing ----

    fun addLevel(t: Long, level: Int, charging: Boolean) {
        writableDatabase.insert("level", null, ContentValues().apply {
            put("t", t); put("level", level); put("charging", if (charging) 1 else 0)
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
                db.insert("bg", null, ContentValues().apply { put("t", t); put("pkg", pkg); put("ms", ms) })
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun addSample(t: Long, pkg: String, ma: Int) {
        writableDatabase.insert("samples", null, ContentValues().apply { put("t", t); put("pkg", pkg); put("ma", ma) })
    }

    fun addTemp(t: Long, tenths: Int, charging: Boolean) {
        writableDatabase.insert("temp", null, ContentValues().apply {
            put("t", t); put("tenths", tenths); put("charging", if (charging) 1 else 0)
        })
    }

    /** Battery temperature changes (tenths of a degree) since [since], as (time, tenths, charging). */
    fun temps(since: Long): List<Triple<Long, Int, Boolean>> {
        val out = ArrayList<Triple<Long, Int, Boolean>>()
        readableDatabase.rawQuery("SELECT t, tenths, charging FROM temp WHERE t >= ? ORDER BY t",
            arrayOf(since.toString())).use { c ->
            while (c.moveToNext()) out += Triple(c.getLong(0), c.getInt(1), c.getInt(2) != 0)
        }
        return out
    }

    fun firstTempTime(): Long? =
        readableDatabase.rawQuery("SELECT MIN(t) FROM temp", null).use { c ->
            if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null
        }

    fun setFix(pkg: String, t: Long) {
        writableDatabase.insertWithOnConflict("fixes", null,
            ContentValues().apply { put("pkg", pkg); put("t", t) }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun clearFix(pkg: String) {
        writableDatabase.delete("fixes", "pkg = ?", arrayOf(pkg))
    }

    fun addHealth(t: Long, mah: Int) {
        writableDatabase.insert("health", null, ContentValues().apply { put("t", t); put("mah", mah) })
    }

    // ---- reading ----

    /** Level changes since [since], starting with the level in force at [since] if known. */
    fun levels(since: Long): List<LevelPoint> {
        val out = ArrayList<LevelPoint>()
        val db = readableDatabase
        db.rawQuery("SELECT level, charging FROM level WHERE t < ? ORDER BY t DESC LIMIT 1",
            arrayOf(since.toString())).use { c ->
            if (c.moveToFirst()) out += LevelPoint(since, c.getInt(0), c.getInt(1) != 0)
        }
        db.rawQuery("SELECT t, level, charging FROM level WHERE t >= ? ORDER BY t",
            arrayOf(since.toString())).use { c ->
            while (c.moveToNext()) out += LevelPoint(c.getLong(0), c.getInt(1), c.getInt(2) != 0)
        }
        return out
    }

    fun drain(since: Long, until: Long = Long.MAX_VALUE): List<Usage> {
        val out = ArrayList<Usage>()
        readableDatabase.rawQuery(
            "SELECT key, SUM(ms), SUM(pct) FROM drain WHERE t >= ? AND t < ? GROUP BY key",
            arrayOf(since.toString(), until.toString())
        ).use { c ->
            while (c.moveToNext()) out += Usage(c.getString(0), c.getLong(1), c.getDouble(2))
        }
        return out
    }

    /** (time, percent) for each recorded share of one app since [since]. */
    fun drainRows(key: String, since: Long): List<Pair<Long, Double>> {
        val out = ArrayList<Pair<Long, Double>>()
        readableDatabase.rawQuery("SELECT t, pct FROM drain WHERE key = ? AND t >= ? ORDER BY t",
            arrayOf(key, since.toString())).use { c ->
            while (c.moveToNext()) out += c.getLong(0) to c.getDouble(1)
        }
        return out
    }

    fun background(since: Long, until: Long = Long.MAX_VALUE): Map<String, Long> {
        val out = HashMap<String, Long>()
        readableDatabase.rawQuery(
            "SELECT pkg, SUM(ms) FROM bg WHERE t >= ? AND t < ? GROUP BY pkg",
            arrayOf(since.toString(), until.toString())
        ).use { c ->
            while (c.moveToNext()) out[c.getString(0)] = c.getLong(1)
        }
        return out
    }

    fun precise(since: Long): Map<String, Precise> {
        val out = HashMap<String, Precise>()
        readableDatabase.rawQuery(
            "SELECT pkg, AVG(ma), COUNT(*) FROM samples WHERE t >= ? GROUP BY pkg",
            arrayOf(since.toString())
        ).use { c ->
            while (c.moveToNext()) out[c.getString(0)] = Precise(c.getDouble(1), c.getInt(2))
        }
        return out
    }

    fun firstTime(): Long? =
        readableDatabase.rawQuery("SELECT MIN(t) FROM level", null).use { c ->
            if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null
        }

    fun fixes(): Map<String, Long> {
        val out = HashMap<String, Long>()
        readableDatabase.rawQuery("SELECT pkg, t FROM fixes", null).use { c ->
            while (c.moveToNext()) out[c.getString(0)] = c.getLong(1)
        }
        return out
    }

    fun health(): List<Pair<Long, Int>> {
        val out = ArrayList<Pair<Long, Int>>()
        readableDatabase.rawQuery("SELECT t, mah FROM health ORDER BY t", null).use { c ->
            while (c.moveToNext()) out += c.getLong(0) to c.getInt(1)
        }
        return out
    }

    // ---- housekeeping ----

    fun deleteBefore(t: Long) {
        val args = arrayOf(t.toString())
        val db = writableDatabase
        for (table in arrayOf("level", "drain", "bg", "samples", "temp")) db.delete(table, "t < ?", args)
    }

    fun clear() {
        deleteBefore(Long.MAX_VALUE)
        writableDatabase.delete("fixes", null, null)
        writableDatabase.delete("health", null, null)
    }

    companion object {
        @Volatile private var instance: Db? = null
        fun get(ctx: Context): Db = instance ?: synchronized(this) {
            instance ?: Db(ctx.applicationContext).also { instance = it }
        }

        /** For tests: forget the open database so the next test gets a fresh one. */
        internal fun resetForTests() = synchronized(this) {
            instance?.close()
            instance = null
        }
    }
}
