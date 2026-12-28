package com.rpve.oneclick

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TargetStoreTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val preferences = context.getSharedPreferences("upload_targets", Context.MODE_PRIVATE)
    private val ids = listOf("test-hook", "test-dav", "test-ftp")

    @Before
    fun setUp() {
        clearTestData()
    }

    @After
    fun tearDown() {
        clearTestData()
    }

    private fun clearTestData() {
        preferences.edit().clear().commit()
        ids.forEach { CredentialStore(context).delete("target-$it") }
    }

    private fun targets() = DestinationType.entries.mapIndexed { index, type ->
        TargetConfig(
            id = ids[index], name = "Test ${type.name}", type = type,
            url = if (type == DestinationType.FTP) "ftp://example.test" else "https://example.test",
            username = "test-user", password = "test-only-$index", enabled = index != 1,
        )
    }

    @Test
    fun freshInstallStartsEmptyAndNewTargetsAreDisabled() {
        assertTrue(TargetStore(context).loadTargets().isEmpty())
        assertFalse(TargetConfig().enabled)
    }

    @Test
    fun roundTripsMixedTargetsAndCredentialsWithoutPlaintextSecrets() {
        val expected = targets()
        TargetStore(context).saveTargets(expected)
        assertEquals(expected, TargetStore(context).loadTargets())
        val stored = preferences.getString("targets", "")!!
        expected.forEach { assertFalse(stored.contains(it.password)) }
    }

    @Test
    fun migratesOnlyTheOldSelectedTargetAndDoesNotReenableAllOffSelection() {
        val expected = targets()
        storeLegacy(expected, expected[1].id)
        val migrated = TargetStore(context).loadTargets()
        assertEquals(expected.map { it.copy(enabled = it.id == expected[1].id) }, migrated)
        assertFalse(preferences.contains("selected_target"))
        TargetStore(context).saveTargets(migrated.map { it.copy(enabled = false) })
        assertTrue(TargetStore(context).loadTargets().none { it.enabled })
    }

    @Test
    fun fallsBackToFirstTargetForMissingOrStaleLegacySelection() {
        for (selection in listOf(null, "missing-id")) {
            storeLegacy(targets(), selection)
            val loaded = TargetStore(context).loadTargets()
            assertEquals(listOf(ids.first()), loaded.filter { it.enabled }.map { it.id })
        }
    }

    @Test
    fun deletingTargetRemovesItsCredentialOnly() {
        val targets = targets()
        TargetStore(context).saveTargets(targets)
        TargetStore(context).saveTargets(targets.drop(1))
        assertNull(CredentialStore(context).read("target-${ids.first()}"))
        assertEquals(targets.drop(1), TargetStore(context).loadTargets())
    }

    @Test
    fun corruptConfigurationIsNotReplacedByAnExampleTarget() {
        preferences.edit().putString("targets", "{invalid").commit()
        assertThrows(JSONException::class.java) { TargetStore(context).loadTargets() }
        assertEquals("{invalid", preferences.getString("targets", null))
    }

    private fun storeLegacy(targets: List<TargetConfig>, selection: String?) {
        val json = JSONArray()
        targets.forEach {
            json.put(JSONObject().put("id", it.id).put("name", it.name).put("type", it.type.name)
                .put("url", it.url).put("username", it.username))
            CredentialStore(context).save("target-${it.id}", it.password)
        }
        preferences.edit().putString("targets", json.toString()).putString("selected_target", selection).commit()
    }
}
