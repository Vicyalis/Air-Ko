package me.rerere.rikkahub.data.db.migrations

import android.util.Log
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import me.rerere.rikkahub.data.db.DatabaseMigrationTracker

private const val TAG = "Migration_33_34"

/**
 * 移除「临时对话」功能后，清掉 conversationentity 上遗留的 temporary 列。
 *
 * 临时对话功能已彻底删除（侧边栏入口、创建路径、查询过滤都不再存在）。旧库里这一列不再
 * 被任何实体/查询引用；能删就删，删不掉（Android 12 以前的 SQLite 不支持 DROP COLUMN）
 * 就留作孤儿列，Room 运行时不校验多余列，不影响读写。
 */
val Migration_33_34 = object : Migration(33, 34) {
    override fun migrate(db: SupportSQLiteDatabase) {
        Log.i(TAG, "migrate: start migrate from 33 to 34 (drop conversation temporary)")
        DatabaseMigrationTracker.onMigrationStart(33, 34)
        db.beginTransaction()
        try {
            runCatching {
                db.execSQL("ALTER TABLE conversationentity DROP COLUMN temporary")
            }.onFailure {
                Log.w(TAG, "drop temporary column skipped: ${it.message}")
            }
            db.setTransactionSuccessful()
            Log.i(TAG, "migrate: migrate from 33 to 34 success")
        } finally {
            db.endTransaction()
            DatabaseMigrationTracker.onMigrationEnd()
        }
    }
}
