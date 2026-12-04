package org.pqvault.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import android.os.SystemClock

/** Android access is best-effort: background reads can be denied and the process can die. */
class AndroidPasswordClipboard private constructor(context: Context) : PasswordClipboardPort {
    private val manager = context.getSystemService(ClipboardManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private val foreground = ForegroundOwners()
    private val policy = PasswordClipboard(this, SystemClock::elapsedRealtime) { delay, action ->
        handler.postDelayed({ action() }, delay)
    }

    fun copy(bytes: ByteArray): Boolean = policy.copy(bytes)
    fun setForeground(owner: Any, active: Boolean) {
        foreground.set(owner, active)
        if (active) retryExpired()
    }
    fun retryExpired() = policy.retryExpired()

    override fun write(bytes: ByteArray, marker: String): Boolean {
        if (!foreground.isActive()) return false
        return try {
            val clip = ClipData.newPlainText("PQVault пароль", bytes.toString(Charsets.UTF_8))
            clip.description.extras = PersistableBundle().apply {
                putString(OWNER_MARKER, marker)
                // Public EXTRA_IS_SENSITIVE value; older Android versions safely ignore it.
                putBoolean("android.content.extra.IS_SENSITIVE", true)
            }
            manager.setPrimaryClip(clip)
            true
        } catch (_: RuntimeException) { false }
    }

    override fun clearIfOwned(marker: String): ClipboardClearResult = try {
        // Inspect metadata only. Never retain/read password text for comparison.
        val description = manager.primaryClipDescription
        if (description == null) ClipboardClearResult.Unavailable
        else if (description.extras?.getString(OWNER_MARKER) != marker) ClipboardClearResult.Replaced
        else {
            if (Build.VERSION.SDK_INT >= 28) manager.clearPrimaryClip()
            else manager.setPrimaryClip(ClipData.newPlainText("", ""))
            ClipboardClearResult.Cleared
        }
    } catch (_: RuntimeException) { ClipboardClearResult.Unavailable }

    companion object {
        const val OWNER_MARKER = "org.pqvault.app.clip.OWNER"
        @Volatile private var shared: AndroidPasswordClipboard? = null

        /** Process lifetime preserves expiry retries across Activity/ViewModel destruction. */
        fun get(context: Context): AndroidPasswordClipboard = shared ?: synchronized(this) {
            shared ?: AndroidPasswordClipboard(context.applicationContext).also { shared = it }
        }
    }
}
