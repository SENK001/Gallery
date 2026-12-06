package com.senk.gallery.data.db

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.util.Log

/**
 * 智能分类结果的 SQLite 存储（应用私有数据）。
 *
 * 表结构（v1）：
 * ```sql
 * CREATE TABLE classification (
 *   media_id      INTEGER PRIMARY KEY NOT NULL,
 *   category      TEXT,                          -- 类别 code；NULL = 已识别但未命中任何类别
 *   confidence    REAL NOT NULL DEFAULT 0,
 *   labels        TEXT,                          -- 诊断用：top 3 "label:score"（仅本机）
 *   media_date    INTEGER NOT NULL DEFAULT 0,    -- 拍摄时间毫秒（封面排序）
 *   date_modified INTEGER NOT NULL,              -- 毫秒；增量判断
 *   updated_at    INTEGER NOT NULL
 * );
 * CREATE INDEX idx_classification_category_date
 *   ON classification(category, media_date DESC);
 * ```
 *
 * - 只保存 MediaStore 媒体 id 与识别结果，不复制媒体文件；
 * - 数据库文件在应用私有目录（`databases/gallery_smart_classify.db`），跨进程重启持久化；
 * - 该库是设备相关的派生数据（MediaStore id 跨设备不稳定），**排除在自动备份/设备迁移之外**
 *   （见 `main/src/main/res/xml/backup_rules.xml` 与 `data_extraction_rules.xml`）；
 * - 单例使用（[get]），SQLite 自身负责并发串行化。
 */
internal class SmartClassifyDb private constructor(context: Context) : SQLiteOpenHelper(
    context.applicationContext,
    DB_NAME,
    null,
    VERSION,
) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(CREATE_CLASSIFICATION)
        db.execSQL(CREATE_CATEGORY_INDEX)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        Log.i(TAG, "onUpgrade $oldVersion -> $newVersion")
        // v1 为初始版本，暂无迁移。
    }

    companion object {

        private const val TAG = "SmartClassifyDb"

        /** 数据库名（应用私有目录 `databases/` 下）。 */
        const val DB_NAME = "gallery_smart_classify.db"

        private const val VERSION = 1

        const val TABLE = "classification"

        const val COLUMN_MEDIA_ID = "media_id"
        const val COLUMN_CATEGORY = "category"
        const val COLUMN_CONFIDENCE = "confidence"
        const val COLUMN_LABELS = "labels"
        const val COLUMN_MEDIA_DATE = "media_date"
        const val COLUMN_DATE_MODIFIED = "date_modified"
        const val COLUMN_UPDATED_AT = "updated_at"

        private const val CREATE_CLASSIFICATION =
            "CREATE TABLE IF NOT EXISTS $TABLE (" +
                "$COLUMN_MEDIA_ID INTEGER PRIMARY KEY NOT NULL, " +
                "$COLUMN_CATEGORY TEXT, " +
                "$COLUMN_CONFIDENCE REAL NOT NULL DEFAULT 0, " +
                "$COLUMN_LABELS TEXT, " +
                "$COLUMN_MEDIA_DATE INTEGER NOT NULL DEFAULT 0, " +
                "$COLUMN_DATE_MODIFIED INTEGER NOT NULL, " +
                "$COLUMN_UPDATED_AT INTEGER NOT NULL)"

        private const val CREATE_CATEGORY_INDEX =
            "CREATE INDEX IF NOT EXISTS idx_classification_category_date " +
                "ON $TABLE ($COLUMN_CATEGORY, $COLUMN_MEDIA_DATE DESC)"

        @Volatile
        private var instance: SmartClassifyDb? = null

        /** 进程内单例（同一数据库文件只保留一个 SQLiteOpenHelper）。 */
        fun get(context: Context): SmartClassifyDb =
            instance ?: synchronized(this) {
                instance ?: SmartClassifyDb(context.applicationContext).also { instance = it }
            }
    }
}
