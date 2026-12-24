package com.example.livetv.ui

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.example.livetv.R
import com.example.livetv.auth.Account
import com.example.livetv.auth.AccountType
import com.example.livetv.auth.CredentialStore
import com.example.livetv.data.PlaylistRepository
import kotlinx.coroutines.launch

/**
 * Collects the login, validates it against the provider, and — only on success —
 * writes it to the encrypted on-device store (which also marks the session active).
 * After that the user stays signed in across restarts/reboots until they log out.
 */
class LoginActivity : AppCompatActivity() {

    private val repo = PlaylistRepository()
    private val store by lazy { CredentialStore(this) }

    private lateinit var host: EditText
    private lateinit var username: EditText
    private lateinit var password: EditText
    private lateinit var playlistUrl: EditText
    private lateinit var epgUrl: EditText
    private lateinit var loginXtream: Button
    private lateinit var loginM3u: Button
    private lateinit var status: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_login)
        host = findViewById(R.id.host)
        username = findViewById(R.id.username)
        password = findViewById(R.id.password)
        playlistUrl = findViewById(R.id.playlistUrl)
        epgUrl = findViewById(R.id.epgUrl)
        loginXtream = findViewById(R.id.loginXtream)
        loginM3u = findViewById(R.id.loginM3u)
        status = findViewById(R.id.status)

        // Playlists saved on this device (kept when you log out) can be used again with one click.
        val saved = runCatching { com.example.livetv.data.PlaylistStore.all(this) }.getOrDefault(emptyList())
        if (saved.isNotEmpty()) {
            val root = (findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as ViewGroup).getChildAt(0) as ViewGroup
            root.addView(Button(this).apply {
                text = "Sign in with saved playlists (" + saved.size + ")"
                setOnClickListener {
                    withPin("Enter your PIN to use the playlists saved on this device.") {
                        store.save(saved[0].account)
                        goToMain()
                    }
                }
            }, 3)
        }
        loginXtream.setOnClickListener { submitXtream() }
        loginM3u.setOnClickListener { submitM3u() }
        findViewById<Button>(R.id.restoreBackup).setOnClickListener {
            // A restore replaces blocks and logins, so a device that has a PIN asks for it first.
            withPin("Enter your PIN to restore a backup.") {
                BackupUi.chooseBackup(this, pick = { restore(it, store.backupPassphrase) },
                    browse = { restorePicker.launch(arrayOf("*/*")) })
            }
        }
    }

    private val restorePicker = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument()
    ) { uri -> if (uri != null) restore(uri, store.backupPassphrase) }

    /** Loads a backup file (login, playlists, settings, favorites and the rest) and carries on into the app. */
    private fun restore(uri: android.net.Uri, passphrase: String?) {
        setBusy(true)
        lifecycleScope.launch {
            com.example.livetv.data.BackupManager.restore(this@LoginActivity, uri, passphrase).onSuccess {
                if (passphrase != null) store.backupPassphrase = passphrase
                com.example.livetv.data.ChannelOverrides.reset()
                com.example.livetv.data.GuideLoader.reset()
                WatchActivity.forgetGuide()
                if (store.isLoggedIn) goToMain()
                else {
                    setBusy(false)
                    showError("That backup has no login in it. Sign in below.")
                }
            }.onFailure { e ->
                setBusy(false)
                val wrong = e.message == "Wrong passphrase"
                if (e is com.example.livetv.data.BackupManager.NeedsPassphrase || wrong)
                    BackupUi.askPassphrase(this@LoginActivity, "Backup passphrase",
                        if (wrong) "Wrong passphrase, try again." else "This backup is encrypted.") { restore(uri, it) }
                else showError("Restore failed: ${e.message}")
            }
        }
    }

    private fun submitXtream() {
        val h = try {
            com.example.livetv.xtream.XtreamClient.normalizeHost(host.text.toString())
        } catch (e: Exception) {
            showError("Server URL looks invalid. Use http://host:port"); return
        }
        val user = username.text.toString().trim()
        val pass = password.text.toString().trim()
        if (h.isEmpty() || user.isEmpty() || pass.isEmpty()) {
            showError("Enter server, username and password."); return
        }
        setBusy(true)
        lifecycleScope.launch {
            try {
                // Validate by actually loading channels before we save anything.
                repo.loadXtream(h, user, pass)
                val acct = Account(AccountType.XTREAM, host = h, username = user, password = pass)
                signIn(acct)
            } catch (e: Exception) {
                setBusy(false)
                showError("Sign-in failed: ${com.example.livetv.data.ErrorText.of(e, "check your details")}")
            }
        }
    }

    private fun submitM3u() {
        val playlist = playlistUrl.text.toString().trim()
        val epg = epgUrl.text.toString().trim()
        if (playlist.isEmpty()) {
            showError("Enter an M3U playlist URL."); return
        }
        setBusy(true)
        lifecycleScope.launch {
            try {
                repo.loadM3u(playlist, epg.ifBlank { null })
                val acct = Account(AccountType.M3U, playlistUrl = playlist, epgUrl = epg)
                signIn(acct)
            } catch (e: Exception) {
                setBusy(false)
                showError("Could not load playlist: ${com.example.livetv.data.ErrorText.of(e, "check the URL")}")
            }
        }
    }

    /**
     * Saved playlists come back with any sign-in, so details that are not one of theirs need the PIN too.
     * Typing a saved playlist's own details needs none (also the way back in if the PIN is forgotten).
     */
    private fun signIn(account: Account) {
        val saved = runCatching { com.example.livetv.data.PlaylistStore.all(this) }.getOrDefault(emptyList())
        val finishSignIn = {
            store.save(account)
            com.example.livetv.data.PlaylistStore.addIfMissing(this, "My playlist", account)
            if (saved.isEmpty()) SetupGuide.offerNext(this)      // a first sign-in: walk through the choices
            goToMain()
        }
        if (saved.any { it.account.key == account.key && it.account.password == account.password }) finishSignIn()
        else withPin("This device has saved playlists. Enter your PIN to sign in with different details.", finishSignIn)
    }

    /** Runs [action] after the PIN, or at once when no PIN has been set. (A PIN outlives the playlists: it also guards blocks.) */
    private fun withPin(reason: String, action: () -> Unit) {
        if (!com.example.livetv.data.ChannelPrefs.hasPin(this)) action()
        else PinDialog.require(this, reason, onCancel = {
            setBusy(false)
            status.visibility = View.GONE
        }, onOk = action)
    }

    private fun goToMain() {
        startActivity(Intent(this, WatchActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
        })
        finish()
    }

    private fun setBusy(busy: Boolean) {
        loginXtream.isEnabled = !busy
        loginM3u.isEnabled = !busy
        findViewById<Button>(R.id.restoreBackup).isEnabled = !busy
        if (busy) {
            status.visibility = View.VISIBLE
            status.setText(R.string.loading)
        }
    }

    private fun showError(message: String) {
        status.visibility = View.VISIBLE
        status.text = message
    }
}
