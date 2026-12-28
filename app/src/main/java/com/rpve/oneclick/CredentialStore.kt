package com.rpve.oneclick

import android.content.Context
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

class CredentialStore(context: Context) {
    private val preferences = EncryptedSharedPreferences.create(
        context,
        "destination_credentials",
        MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
    )

    fun save(key: String, secret: String) {
        check(preferences.edit().putString(key, secret).commit()) { "Could not save target credentials." }
    }

    fun read(key: String): String? = preferences.getString(key, null)

    fun delete(key: String) {
        check(preferences.edit().remove(key).commit()) { "Could not remove target credentials." }
    }
}
