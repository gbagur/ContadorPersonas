package com.contadorpersonas.data

/** Fila de la tabla de bloques de 5 s (detalle temporal). */
data class BucketRow(val ts: Long, val ab: Int, val ba: Int, val degraded: Boolean)

/** Fila de la tabla de bloques de 10 min (histórico permanente). [buckets] = bloques de 5 s presentes (0..120). */
data class AggRow(val ts: Long, val ab: Int, val ba: Int, val buckets: Int, val degraded: Int)

/** Acceso de solo lectura a los datos de conteo (permite testear las estadísticas sin SQLite). */
interface CountStore {
    /** Bloques de 5 s con ts en [fromSec, toSec). */
    fun buckets(fromSec: Long, toSec: Long): List<BucketRow>

    /** Bloques de 10 min con ts en [fromSec, toSec). */
    fun aggs(fromSec: Long, toSec: Long): List<AggRow>

    /** ts del bloque de 5 s más antiguo disponible (null si no hay). */
    fun oldestBucketTs(): Long?

    /** ts del bloque de 10 min más antiguo (null si no hay). */
    fun oldestAggTs(): Long?
}
