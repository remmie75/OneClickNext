package com.rpve.oneclick

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

enum class DestinationType { WEBDAV, WEBHOOK, FTP }

data class Destination(
    val id: String,
    val name: String,
    val type: DestinationType,
    val url: String,
    val username: String = "",
    val credentialKey: String? = null,
)

data class TargetConfig(
    val id: String = UUID.randomUUID().toString(),
    val name: String = "My server",
    val type: DestinationType = DestinationType.WEBHOOK,
    val url: String = "",
    val username: String = "",
    val password: String = "",
    val enabled: Boolean = false,
)

data class DestinationDraft(
    val name: String,
    val type: DestinationType,
    val url: String,
    val username: String,
    val password: String,
)

sealed interface ValidationResult {
    data object Valid : ValidationResult
    data class Invalid(val message: String) : ValidationResult
}

object DestinationValidator {
    fun validate(draft: DestinationDraft): ValidationResult {
        if (draft.name.isBlank()) return ValidationResult.Invalid("A destination name is required.")
        val uri = runCatching { java.net.URI(draft.url.trim()) }.getOrNull()
            ?: return ValidationResult.Invalid("Enter a valid destination URL.")
        val scheme = uri.scheme?.lowercase()
            ?: return ValidationResult.Invalid("The destination URL must include a scheme.")
        val allowed = when (draft.type) {
            DestinationType.WEBDAV -> setOf("http", "https")
            DestinationType.WEBHOOK -> setOf("https")
            DestinationType.FTP -> setOf("ftp")
        }
        if (scheme !in allowed) {
            return ValidationResult.Invalid("Use ${allowed.joinToString(" or ")} for this destination type.")
        }
        if (uri.host.isNullOrBlank()) return ValidationResult.Invalid("The destination URL must include a host.")
        if (draft.type == DestinationType.FTP) {
            return ValidationResult.Valid
        }
        if (scheme != "https") return ValidationResult.Invalid("Use HTTPS to protect credentials and media.")
        return ValidationResult.Valid
    }
}

class TargetStore(context: Context) {
    private val preferences = context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
    private val credentialStore by lazy { CredentialStore(context) }

    fun loadShowTransferStatus(): Boolean = preferences.getBoolean(SHOW_TRANSFER_STATUS_KEY, true)

    fun saveShowTransferStatus(show: Boolean) {
        check(preferences.edit().putBoolean(SHOW_TRANSFER_STATUS_KEY, show).commit()) {
            "Could not save transfer status preference."
        }
    }

    fun loadTargets(): List<TargetConfig> {
        val stored = preferences.getString(TARGETS_KEY, null) ?: return emptyList()
        val json = JSONArray(stored)
        val legacySelectedId = preferences.getString(SELECTED_TARGET_KEY, null)
        val selectedId = (0 until json.length()).map { json.getJSONObject(it).getString("id") }
            .let { ids -> legacySelectedId?.takeIf { it in ids } ?: ids.firstOrNull() }
        val targets = buildList {
            for (index in 0 until json.length()) {
                val item = json.getJSONObject(index)
                val id = item.getString("id")
                add(
                    TargetConfig(
                        id = id,
                        name = item.getString("name"),
                        type = DestinationType.valueOf(item.getString("type")),
                        url = item.getString("url"),
                        username = item.optString("username"),
                        password = credentialStore.read(credentialKey(id)).orEmpty(),
                        enabled = if (item.has("enabled")) item.getBoolean("enabled") else id == selectedId,
                    ),
                )
            }
        }
        if ((0 until json.length()).any { !json.getJSONObject(it).has("enabled") }) {
            saveTargets(targets)
        }
        return targets
    }

    fun saveTargets(targets: List<TargetConfig>) {
        val previousIds = storedTargetIds()
        val json = JSONArray()
        targets.forEach { target ->
            json.put(
                JSONObject()
                    .put("id", target.id)
                    .put("name", target.name)
                    .put("type", target.type.name)
                    .put("url", target.url)
                    .put("username", target.username)
                    .put("enabled", target.enabled),
            )
            credentialStore.save(credentialKey(target.id), target.password)
        }
        check(preferences.edit().putString(TARGETS_KEY, json.toString())
            .remove(SELECTED_TARGET_KEY).commit()) { "Could not save upload targets." }
        (previousIds - targets.mapTo(mutableSetOf()) { it.id }).forEach { removedId ->
            credentialStore.delete(credentialKey(removedId))
        }
    }

    private fun storedTargetIds(): Set<String> {
        val stored = preferences.getString(TARGETS_KEY, null) ?: return emptySet()
        val json = JSONArray(stored)
        return buildSet {
            for (index in 0 until json.length()) {
                add(json.getJSONObject(index).getString("id"))
            }
        }
    }

    private fun credentialKey(id: String) = "target-$id"

    private companion object {
        const val PREFERENCES_NAME = "upload_targets"
        const val TARGETS_KEY = "targets"
        const val SELECTED_TARGET_KEY = "selected_target"
        const val SHOW_TRANSFER_STATUS_KEY = "show_transfer_status"
    }
}
