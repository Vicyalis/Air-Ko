package me.rerere.rikkahub.data.datastore.migration

import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.mutablePreferencesOf
import kotlinx.coroutines.runBlocking
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.utils.JsonInstant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PreferenceStoreV5MigrationTest {
    private val migration = PreferenceStoreV5Migration()

    private val assistantId = "00000000-0000-0000-0000-000000000001"
    private val legacyAssistants = """
        [
          {"id":"$assistantId","name":"A","quickMessageIds":["11111111-1111-1111-1111-111111111111"],"futureField":{"x":1}},
          {"id":"00000000-0000-0000-0000-000000000002","name":"B"}
        ]
    """.trimIndent()

    private fun legacyPreferences(): Preferences = mutablePreferencesOf(
        SettingsStore.VERSION to 4,
        SettingsStore.ASSISTANTS to legacyAssistants,
        SettingsStore.SELECT_ASSISTANT to assistantId,
        SettingsStore.THEME_ID to "custom",
        SettingsStore.TITLE_PROMPT to "title",
        PreferenceStoreV5Migration.LEGACY_QUICK_MESSAGES to """[{"id":"11111111-1111-1111-1111-111111111111","title":"hi","content":"hello"}]""",
        PreferenceStoreV5Migration.LEGACY_SSH_HOSTS to """[{"id":"box","name":"box","host":"example.com"}]""",
    )

    @Test
    fun `should migrate only below version 5`() {
        assertTrue(runBlocking { migration.shouldMigrate(mutablePreferencesOf().toPreferences()) })
        assertTrue(runBlocking { migration.shouldMigrate(mutablePreferencesOf(SettingsStore.VERSION to 1).toPreferences()) })
        assertTrue(runBlocking { migration.shouldMigrate(mutablePreferencesOf(SettingsStore.VERSION to 4).toPreferences()) })
        assertFalse(runBlocking { migration.shouldMigrate(mutablePreferencesOf(SettingsStore.VERSION to 5).toPreferences()) })
    }

    @Test
    fun `v5 removes legacy quick message and ssh data while keeping other settings`() = runBlocking {
        val before = legacyPreferences()

        val after = migration.migrate(before)

        assertEquals(5, after[SettingsStore.VERSION])
        assertFalse(PreferenceStoreV5Migration.LEGACY_QUICK_MESSAGES in after)
        assertFalse(PreferenceStoreV5Migration.LEGACY_SSH_HOSTS in after)
        // 其它设置原样保留
        assertEquals(assistantId, after[SettingsStore.SELECT_ASSISTANT])
        assertEquals("custom", after[SettingsStore.THEME_ID])
        assertEquals("title", after[SettingsStore.TITLE_PROMPT])

        val assistants = JsonInstant.parseToJsonElement(after[SettingsStore.ASSISTANTS]!!).let {
            it as kotlinx.serialization.json.JsonArray
        }
        assertEquals(2, assistants.size)
        val first = assistants[0] as kotlinx.serialization.json.JsonObject
        assertFalse(first.containsKey("quickMessageIds"))
        assertEquals("A", first["name"]?.let { (it as kotlinx.serialization.json.JsonPrimitive).content })
        // 未知字段必须保留, 不能借清理之机丢掉新版本写入的数据
        assertTrue(first.containsKey("futureField"))
        val second = assistants[1] as kotlinx.serialization.json.JsonObject
        assertEquals("B", second["name"]?.let { (it as kotlinx.serialization.json.JsonPrimitive).content })
        assertFalse(second.containsKey("quickMessageIds"))
    }

    @Test
    fun `v2 to v5 chain cleans quick messages extracted by v3`() = runBlocking {
        val prefsV2 = mutablePreferencesOf(
            SettingsStore.VERSION to 2,
            SettingsStore.ASSISTANTS to """[{"id":"$assistantId","name":"A","quickMessages":[{"title":"hi","content":"hello"}]}]""",
            PreferenceStoreV5Migration.LEGACY_SSH_HOSTS to """[{"id":"box","host":"example.com"}]""",
        ).toPreferences()

        val v3 = PreferenceStoreV3Migration().migrate(prefsV2)
        assertEquals(3, v3[SettingsStore.VERSION])
        assertTrue(PreferenceStoreV5Migration.LEGACY_QUICK_MESSAGES in v3)

        val v4 = PreferenceStoreV4Migration().migrate(v3)
        assertEquals(4, v4[SettingsStore.VERSION])

        val v5 = migration.migrate(v4)
        assertEquals(5, v5[SettingsStore.VERSION])
        assertFalse(PreferenceStoreV5Migration.LEGACY_QUICK_MESSAGES in v5)
        assertFalse(PreferenceStoreV5Migration.LEGACY_SSH_HOSTS in v5)
        val assistant = (JsonInstant.parseToJsonElement(v5[SettingsStore.ASSISTANTS]!!) as kotlinx.serialization.json.JsonArray)[0]
            as kotlinx.serialization.json.JsonObject
        assertFalse(assistant.containsKey("quickMessageIds"))
        assertEquals("A", (assistant["name"] as kotlinx.serialization.json.JsonPrimitive).content)
    }

    @Test
    fun `v5 tolerates missing keys and malformed assistants json`() = runBlocking {
        val empty = migration.migrate(mutablePreferencesOf().toPreferences())
        assertEquals(5, empty[SettingsStore.VERSION])
        assertFalse(PreferenceStoreV5Migration.LEGACY_QUICK_MESSAGES in empty)

        val malformed = mutablePreferencesOf(
            SettingsStore.VERSION to 4,
            SettingsStore.ASSISTANTS to "{not-json",
            PreferenceStoreV5Migration.LEGACY_SSH_HOSTS to "[]",
        ).toPreferences()
        val after = migration.migrate(malformed)
        assertEquals(5, after[SettingsStore.VERSION])
        // 清理失败时保持原值, 不能让整份设置丢失
        assertEquals("{not-json", after[SettingsStore.ASSISTANTS])
        assertFalse(PreferenceStoreV5Migration.LEGACY_SSH_HOSTS in after)
    }

    @Test
    fun `assistant json without quickMessageIds is returned unchanged`() {
        val json = """[{"id":"a","name":"A","enabledSkills":["s"]}]"""
        assertEquals(json, migrateAssistantsRemoveQuickMessageIds(json))
        assertNull(migrateAssistantsRemoveQuickMessageIds("{not-json"))
    }

    @Test
    fun `legacy settings json with removed fields still decodes`() {
        // 旧备份里的 quickMessages / quickMessageIds / sshHosts 会由 ignoreUnknownKeys 忽略
        val legacyJson = """
            {
              "init": true,
              "themeId": "legacy-theme",
              "chatModelId": "00000000-0000-0000-0000-000000000010",
              "assistants": [
                {
                  "id": "$assistantId",
                  "name": "Legacy Assistant",
                  "quickMessageIds": ["11111111-1111-1111-1111-111111111111"],
                  "modeInjectionIds": []
                }
              ],
              "quickMessages": [
                {"id": "11111111-1111-1111-1111-111111111111", "title": "hi", "content": "hello"}
              ],
              "sshHosts": [
                {"id": "box", "name": "box", "host": "example.com", "port": 22, "user": "root"}
              ]
            }
        """.trimIndent()

        val settings = JsonInstant.decodeFromString<Settings>(legacyJson)

        assertEquals("legacy-theme", settings.themeId)
        assertEquals(1, settings.assistants.size)
        assertEquals("Legacy Assistant", settings.assistants.single().name)
        assertNotNull(settings.assistants.single().id)
    }
}
