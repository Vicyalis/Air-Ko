package me.rerere.rikkahub.data.db.migrations

import android.util.Log
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import me.rerere.rikkahub.data.db.DatabaseMigrationTracker

private const val TAG = "Migration_34_35"

/**
 * W0 范围重置: 桌面只保留 `none` 与 `code-server`，并移除自定义命令/端口列。
 *
 * - 旧库里其它桌面方案 (noVNC / JupyterLab / GNOME / KDE / ... / custom) 统一归一成 `none`;
 *   旧桌面进程不启动、rootfs 内的已装内容与用户文件不动。
 * - `desktop_custom_command` / `desktop_custom_port` 只服务已删除的自定义方案，直接丢弃。
 * - 与 [Migration_33_34] 一样：Android 12 以前的 SQLite 不支持 DROP COLUMN 时跳过，留作孤儿列,
 *   Room 运行时不校验多余列，不影响读写。
 */
val Migration_34_35 = object : Migration(34, 35) {
    override fun migrate(db: SupportSQLiteDatabase) {
        Log.i(TAG, "migrate: start migrate from 34 to 35 (normalize desktop, drop custom columns)")
        DatabaseMigrationTracker.onMigrationStart(34, 35)
        db.beginTransaction()
        try {
            db.execSQL(
                "UPDATE workspaces SET desktop = 'none' WHERE desktop IS NULL OR desktop NOT IN ('none', 'code-server')"
            )
            Log.i(TAG, "migrate: legacy desktop values normalized to none")
            runCatching {
                db.execSQL("ALTER TABLE workspaces DROP COLUMN desktop_custom_command")
            }.onFailure {
                Log.w(TAG, "drop desktop_custom_command skipped: ${it.message}")
            }
            runCatching {
                db.execSQL("ALTER TABLE workspaces DROP COLUMN desktop_custom_port")
            }.onFailure {
                Log.w(TAG, "drop desktop_custom_port skipped: ${it.message}")
            }
            db.setTransactionSuccessful()
            Log.i(TAG, "migrate: migrate from 34 to 35 success")
        } finally {
            db.endTransaction()
            DatabaseMigrationTracker.onMigrationEnd()
        }
    }
}
