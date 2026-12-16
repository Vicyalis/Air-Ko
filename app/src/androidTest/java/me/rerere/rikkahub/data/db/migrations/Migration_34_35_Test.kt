package me.rerere.rikkahub.data.db.migrations

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import me.rerere.rikkahub.data.db.AppDatabase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * W0: 34 → 35 把旧桌面方案归一为 none 并删除自定义命令/端口列。
 *
 * 真机/模拟器上运行: `./gradlew :app:connectedDebugAndroidTest`。
 */
@RunWith(AndroidJUnit4::class)
class Migration_34_35_Test {
    private val testDb = "migration-34-35-test"

    @get:Rule
    val helper: MigrationTestHelper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        AppDatabase::class.java,
        emptyList(),
        FrameworkSQLiteOpenHelperFactory(),
    )

    @Test
    fun migrate34To35_normalizesLegacyDesktopsAndDropsCustomColumns() {
        val legacyDesktops = mapOf(
            "w-none" to "none",
            "w-code" to "code-server",
            "w-novnc" to "novnc",
            "w-gnome" to "gnome",
            "w-kde" to "kde",
            "w-custom" to "custom",
            "w-empty" to "",
            "w-garbage" to "unknown-value",
        )
        helper.createDatabase(testDb, 34).use { db ->
            legacyDesktops.forEach { (id, desktop) ->
                db.insert(
                    "workspaces",
                    SQLiteDatabase.CONFLICT_REPLACE,
                    ContentValues().apply {
                        put("id", id)
                        put("name", id)
                        put("root", id)
                        put("shell_status", "DISABLED")
                        put("created_at", 1L)
                        put("updated_at", 1L)
                        put("desktop", desktop)
                        put("desktop_custom_command", "python3 -m http.server 9000")
                        put("desktop_custom_port", 9000)
                    },
                )
            }
        }

        val db = helper.runMigrationsAndValidate(testDb, 35, true, Migration_34_35)
        val actual = mutableMapOf<String, String>()
        db.query("SELECT id, desktop FROM workspaces").use { cursor ->
            while (cursor.moveToNext()) {
                actual[cursor.getString(0)] = cursor.getString(1)
            }
        }
        assertEquals("none", actual["w-none"])
        assertEquals("code-server", actual["w-code"])
        listOf("w-novnc", "w-gnome", "w-kde", "w-custom", "w-empty", "w-garbage").forEach { id ->
            assertEquals("$id 应回退为 none", "none", actual[id])
        }
        assertEquals(legacyDesktops.size, actual.size)

        val columns = mutableSetOf<String>()
        db.query("PRAGMA table_info(workspaces)").use { cursor ->
            while (cursor.moveToNext()) {
                columns.add(cursor.getString(1))
            }
        }
        assertTrue("workspaces 表仍应保留 desktop 列", columns.contains("desktop"))
        assertFalse("desktop_custom_command 应被删除", columns.contains("desktop_custom_command"))
        assertFalse("desktop_custom_port 应被删除", columns.contains("desktop_custom_port"))
        db.close()
    }
}
