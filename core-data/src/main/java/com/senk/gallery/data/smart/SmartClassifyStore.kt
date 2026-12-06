package com.senk.gallery.data.smart

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.senk.gallery.data.db.SmartClassifyDb

/**
 * 智能分类结果的读写入口（应用私有 SQLite，见 [SmartClassifyDb]）。
 *
 * 设计要点：
 * - 只保存 MediaStore 媒体 id 与识别结果，不复制媒体文件；
 * - 未命中任何类别的照片也写一行（`category = NULL`），用 `date_modified` 标记「已处理」，
 *   避免每轮扫描重复推理；
 * - 行数可能很大（整库照片），分块删除/精确匹配索引走 SQLite；
 * - 线程安全由 SQLite + 单例 helper 负责；调用方（Provider/扫描器）各自兜底异常。
 */
class SmartClassifyStore private constructor(context: Context) {

    private val db: SmartClassifyDb = SmartClassifyDb.get(context)

    /** 一条识别结果。[category] 为 null 表示已识别但未命中任何类别。 */
    data class Classification(
        val mediaId: Long,
        val category: String?,
        val confidence: Float,
        val labels: String?,
        val mediaDate: Long,
        val dateModified: Long,
    )

    /** 已处理媒体 id → 上次识别的修改时间（毫秒），供增量扫描比对。 */
    fun knownDateModified(): Map<Long, Long> {
        val known = HashMap<Long, Long>()
        db.readableDatabase.rawQuery(
            "SELECT ${SmartClassifyDb.COLUMN_MEDIA_ID}, " +
                "${SmartClassifyDb.COLUMN_DATE_MODIFIED} " +
                "FROM ${SmartClassifyDb.TABLE}",
            null,
        ).use { cursor ->
            while (cursor.moveToNext()) {
                known[cursor.getLong(0)] = cursor.getLong(1)
            }
        }
        return known
    }

    /** 事务写入一批识别结果（主键冲突时覆盖）。 */
    fun upsertBatch(rows: List<Classification>) {
        if (rows.isEmpty()) {
            return
        }
        val now = System.currentTimeMillis()
        val database = db.writableDatabase
        database.beginTransaction()
        try {
            rows.forEach { row ->
                val values = ContentValues().apply {
                    put(SmartClassifyDb.COLUMN_MEDIA_ID, row.mediaId)
                    if (row.category == null) {
                        putNull(SmartClassifyDb.COLUMN_CATEGORY)
                    } else {
                        put(SmartClassifyDb.COLUMN_CATEGORY, row.category)
                    }
                    put(SmartClassifyDb.COLUMN_CONFIDENCE, row.confidence)
                    if (row.labels == null) {
                        putNull(SmartClassifyDb.COLUMN_LABELS)
                    } else {
                        put(SmartClassifyDb.COLUMN_LABELS, row.labels)
                    }
                    put(SmartClassifyDb.COLUMN_MEDIA_DATE, row.mediaDate)
                    put(SmartClassifyDb.COLUMN_DATE_MODIFIED, row.dateModified)
                    put(SmartClassifyDb.COLUMN_UPDATED_AT, now)
                }
                database.insertWithOnConflict(
                    SmartClassifyDb.TABLE,
                    null,
                    values,
                    SQLiteDatabase.CONFLICT_REPLACE,
                )
            }
            database.setTransactionSuccessful()
        } finally {
            database.endTransaction()
        }
    }

    /**
     * 删除不在当前可见照片集合里的旧行（照片被删/进回收站/权限变化）。
     *
     * @return 删除的行数
     */
    fun pruneNotIn(ids: Set<Long>): Int {
        val stale = ArrayList<Long>()
        db.readableDatabase.rawQuery(
            "SELECT ${SmartClassifyDb.COLUMN_MEDIA_ID} FROM ${SmartClassifyDb.TABLE}",
            null,
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val id = cursor.getLong(0)
                if (id !in ids) {
                    stale.add(id)
                }
            }
        }
        if (stale.isEmpty()) {
            return 0
        }
        var deleted = 0
        val database = db.writableDatabase
        database.beginTransaction()
        try {
            stale.chunked(ID_CHUNK_SIZE).forEach { chunk ->
                val placeholders = chunk.joinToString(", ") { "?" }
                deleted += database.delete(
                    SmartClassifyDb.TABLE,
                    "${SmartClassifyDb.COLUMN_MEDIA_ID} IN ($placeholders)",
                    chunk.map { it.toString() }.toTypedArray(),
                )
            }
            database.setTransactionSuccessful()
        } finally {
            database.endTransaction()
        }
        return deleted
    }

    /** 各非空类别的条目数（`category = NULL` 的已处理行不计入）。 */
    fun countsByCategory(): Map<String, Int> {
        val counts = LinkedHashMap<String, Int>()
        db.readableDatabase.rawQuery(
            "SELECT ${SmartClassifyDb.COLUMN_CATEGORY}, COUNT(*) " +
                "FROM ${SmartClassifyDb.TABLE} " +
                "WHERE ${SmartClassifyDb.COLUMN_CATEGORY} IS NOT NULL " +
                "GROUP BY ${SmartClassifyDb.COLUMN_CATEGORY}",
            null,
        ).use { cursor ->
            while (cursor.moveToNext()) {
                counts[cursor.getString(0)] = cursor.getInt(1)
            }
        }
        return counts
    }

    /** 某类别下拍摄时间最新的若干条 id（封面取第一条仍可见的）。 */
    fun latestIds(category: String, limit: Int): List<Long> {
        if (category.isEmpty() || limit <= 0) {
            return emptyList()
        }
        val ids = ArrayList<Long>(limit)
        db.readableDatabase.rawQuery(
            "SELECT ${SmartClassifyDb.COLUMN_MEDIA_ID} FROM ${SmartClassifyDb.TABLE} " +
                "WHERE ${SmartClassifyDb.COLUMN_CATEGORY} = ? " +
                "ORDER BY ${SmartClassifyDb.COLUMN_MEDIA_DATE} DESC, " +
                "${SmartClassifyDb.COLUMN_MEDIA_ID} DESC LIMIT ?",
            arrayOf(category, limit.toString()),
        ).use { cursor ->
            while (cursor.moveToNext()) {
                ids.add(cursor.getLong(0))
            }
        }
        return ids
    }

    /** 某类别下全部 id（内容查询用；顺序按拍摄时间倒序）。 */
    fun ids(category: String): List<Long> {
        if (category.isEmpty()) {
            return emptyList()
        }
        val ids = ArrayList<Long>()
        db.readableDatabase.rawQuery(
            "SELECT ${SmartClassifyDb.COLUMN_MEDIA_ID} FROM ${SmartClassifyDb.TABLE} " +
                "WHERE ${SmartClassifyDb.COLUMN_CATEGORY} = ? " +
                "ORDER BY ${SmartClassifyDb.COLUMN_MEDIA_DATE} DESC, " +
                "${SmartClassifyDb.COLUMN_MEDIA_ID} DESC",
            arrayOf(category),
        ).use { cursor ->
            while (cursor.moveToNext()) {
                ids.add(cursor.getLong(0))
            }
        }
        return ids
    }

    companion object {

        /** 一次 `IN (...)` 的 id 数上限，低于 SQLite 默认变量上限（999）。 */
        private const val ID_CHUNK_SIZE = 900

        @Volatile
        private var instance: SmartClassifyStore? = null

        fun get(context: Context): SmartClassifyStore =
            instance ?: synchronized(this) {
                instance ?: SmartClassifyStore(context.applicationContext).also { instance = it }
            }
    }
}
