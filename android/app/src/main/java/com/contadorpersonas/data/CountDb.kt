package com.contadorpersonas.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.contadorpersonas.counting.Bucket

/**
 * Base SQLite local.
 *  - bucket5s: detalle de 5 s (temporal, se purga según la retención).
 *  - agg10m:   bloques de 10 min (histórico permanente, nunca se purga).
 *  - sys_event: eventos del sistema (inicio, pausa, térmico, reinicio…).
 *
 * Cada vez que se inserta un bloque de 5 s se recalcula su bloque de 10 min a partir de los
 * bloques de 5 s presentes, por lo que el histórico queda siempre consistente (y se reconstruye
 * solo si hubo un reinicio a mitad de un bloque).
 */
class CountDb(context: Context) : SQLiteOpenHelper(context, "contador.db", null, 1), CountStore {

    init {
        setWriteAheadLoggingEnabled(true)
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE bucket5s (ts INTEGER PRIMARY KEY, ab INTEGER NOT NULL, ba INTEGER NOT NULL, q INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE agg10m (ts INTEGER PRIMARY KEY, ab INTEGER NOT NULL, ba INTEGER NOT NULL, buckets INTEGER NOT NULL, degraded INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE sys_event (id INTEGER PRIMARY KEY AUTOINCREMENT, ts INTEGER NOT NULL, type TEXT NOT NULL, detail TEXT)")
        db.execSQL("CREATE INDEX idx_sys_event_ts ON sys_event(ts)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {}

    /** Inserta un bloque de 5 s (ignora duplicados) y recalcula su bloque de 10 min. */
    fun insertBucket(b: Bucket) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val cv = ContentValues().apply {
                put("ts", b.ts); put("ab", b.ab); put("ba", b.ba); put("q", if (b.degraded) 1 else 0)
            }
            db.insertWithOnConflict("bucket5s", null, cv, SQLiteDatabase.CONFLICT_IGNORE)
            recomputeAgg(db, Math.floorDiv(b.ts, 600L) * 600L)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    private fun recomputeAgg(db: SQLiteDatabase, blockTs: Long) {
        db.rawQuery(
            "SELECT COALESCE(SUM(ab),0), COALESCE(SUM(ba),0), COUNT(*), COALESCE(SUM(q),0) FROM bucket5s WHERE ts >= ? AND ts < ?",
            arrayOf(blockTs.toString(), (blockTs + 600).toString())
        ).use { c ->
            if (c.moveToFirst() && c.getInt(2) > 0) {
                val cv = ContentValues().apply {
                    put("ts", blockTs); put("ab", c.getInt(0)); put("ba", c.getInt(1))
                    put("buckets", c.getInt(2)); put("degraded", c.getInt(3))
                }
                db.insertWithOnConflict("agg10m", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
            }
        }
    }

    /** Borra los bloques de 5 s anteriores a la retención. El corte se alinea a 10 min. */
    fun purgeBuckets(retentionDays: Int, nowSec: Long = System.currentTimeMillis() / 1000): Int {
        val cutoff = Math.floorDiv(nowSec - retentionDays * 86400L, 600L) * 600L
        return writableDatabase.delete("bucket5s", "ts < ?", arrayOf(cutoff.toString()))
    }

    fun logEvent(type: String, detail: String? = null, tsSec: Long = System.currentTimeMillis() / 1000) {
        try {
            val cv = ContentValues().apply { put("ts", tsSec); put("type", type); put("detail", detail) }
            writableDatabase.insert("sys_event", null, cv)
        } catch (_: Exception) {}
    }

    data class SysEvent(val ts: Long, val type: String, val detail: String?)

    fun events(fromSec: Long, toSec: Long, limit: Int = 500): List<SysEvent> {
        val out = ArrayList<SysEvent>()
        readableDatabase.rawQuery(
            "SELECT ts, type, detail FROM sys_event WHERE ts >= ? AND ts < ? ORDER BY ts DESC LIMIT $limit",
            arrayOf(fromSec.toString(), toSec.toString())
        ).use { c -> while (c.moveToNext()) out.add(SysEvent(c.getLong(0), c.getString(1), c.getString(2))) }
        return out
    }

    override fun buckets(fromSec: Long, toSec: Long): List<BucketRow> {
        val out = ArrayList<BucketRow>()
        readableDatabase.rawQuery(
            "SELECT ts, ab, ba, q FROM bucket5s WHERE ts >= ? AND ts < ? ORDER BY ts",
            arrayOf(fromSec.toString(), toSec.toString())
        ).use { c -> while (c.moveToNext()) out.add(BucketRow(c.getLong(0), c.getInt(1), c.getInt(2), c.getInt(3) != 0)) }
        return out
    }

    override fun aggs(fromSec: Long, toSec: Long): List<AggRow> {
        val out = ArrayList<AggRow>()
        readableDatabase.rawQuery(
            "SELECT ts, ab, ba, buckets, degraded FROM agg10m WHERE ts >= ? AND ts < ? ORDER BY ts",
            arrayOf(fromSec.toString(), toSec.toString())
        ).use { c -> while (c.moveToNext()) out.add(AggRow(c.getLong(0), c.getInt(1), c.getInt(2), c.getInt(3), c.getInt(4))) }
        return out
    }

    override fun oldestBucketTs(): Long? = scalarLong("SELECT MIN(ts) FROM bucket5s")
    override fun oldestAggTs(): Long? = scalarLong("SELECT MIN(ts) FROM agg10m")

    private fun scalarLong(sql: String): Long? =
        readableDatabase.rawQuery(sql, null).use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null }
}
