package com.example.livetv.auth

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

/**
 * Stores the user's login ON THE DEVICE ONLY — never sent anywhere.
 *
 * Backed by EncryptedSharedPreferences, whose master key lives in the Android
 * Keystore (hardware-backed on the Shield). The password is encrypted at rest, so
 * even someone pulling the app's data files can't read it.
 *
 * Persistence model (as requested):
 *   • Saving a login also sets logged_in = true.
 *   • SharedPreferences survive app restarts AND device reboots.
 *   • Nothing here clears automatically — the session stays valid until the user
 *     explicitly calls [logout]. There is no expiry and no cloud sync.
 */
class CredentialStore(context: Context) {

    private val prefs: SharedPreferences = run {
        val masterKey = MasterKey.Builder(context)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        EncryptedSharedPreferences.create(
            context.applicationContext,
            PREFS_NAME,
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    }

    val isLoggedIn: Boolean
        get() = prefs.getBoolean(KEY_LOGGED_IN, false)

    /** Persist the account and mark the session active. Survives reboot/restart. */
    fun save(account: Account) {
        prefs.edit()
            .putString(KEY_TYPE, account.type.name)
            .putString(KEY_HOST, account.host)
            .putString(KEY_USER, account.username)
            .putString(KEY_PASS, account.password)
            .putString(KEY_PLAYLIST, account.playlistUrl)
            .putString(KEY_EPG, account.epgUrl)
            .putBoolean(KEY_LOGGED_IN, true)
            .apply()
    }

    fun load(): Account? {
        if (!isLoggedIn) return null
        val typeName = prefs.getString(KEY_TYPE, null) ?: return null
        return Account(
            type = AccountType.valueOf(typeName),
            host = prefs.getString(KEY_HOST, "").orEmpty(),
            username = prefs.getString(KEY_USER, "").orEmpty(),
            password = prefs.getString(KEY_PASS, "").orEmpty(),
            playlistUrl = prefs.getString(KEY_PLAYLIST, "").orEmpty(),
            epgUrl = prefs.getString(KEY_EPG, "").orEmpty()
        )
    }

    /** The ONLY thing that ends a session. Wipes the stored credentials entirely. */
    fun logout() {
        val keep = backupPassphrase
        val keepUpdate = updateKey
        prefs.edit().clear().apply()
        backupPassphrase = keep          // neither of these is part of the login
        updateKey = keepUpdate
    }

    /** Passphrase that encrypts backup files, remembered (encrypted) so backing up needs no typing. */
    var backupPassphrase: String?
        get() = prefs.getString(KEY_BACKUP_PASS, null)
        set(v) { prefs.edit().apply { if (v == null) remove(KEY_BACKUP_PASS) else putString(KEY_BACKUP_PASS, v) }.apply() }

    /** Read-only GitHub key for checking a private repository for updates. Entered on the TV; not part of backups. */
    var updateKey: String?
        get() = prefs.getString(KEY_UPDATE, null)
        set(v) { prefs.edit().apply { if (v == null) remove(KEY_UPDATE) else putString(KEY_UPDATE, v) }.apply() }

    companion object {
        private const val KEY_UPDATE = "update_key"
        private const val PREFS_NAME = "secure_credentials"
        private const val KEY_LOGGED_IN = "logged_in"
        private const val KEY_TYPE = "type"
        private const val KEY_HOST = "host"
        private const val KEY_USER = "username"
        private const val KEY_PASS = "password"
        private const val KEY_PLAYLIST = "playlist_url"
        private const val KEY_EPG = "epg_url"
        private const val KEY_BACKUP_PASS = "backup_passphrase"
    }
}
