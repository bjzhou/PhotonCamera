package com.hinnka.mycamera

import android.app.KeyguardManager
import android.content.Intent

/**
 * Camera entry point for secure launches from the lock screen.
 *
 * Visibility over the keyguard is declared in the manifest. Requesting it at runtime is too late
 * when the activity already exists: it stays hidden behind the keyguard and never receives the
 * new intent. A separate activity also keeps every other screen out of the lock screen; those
 * open in [MainActivity] after unlocking.
 */
class SecureCameraActivity : MainActivity() {

    override val isSecureCamera: Boolean = true

    override fun openUnlocked(route: String) {
        val keyguardManager = getSystemService(KeyguardManager::class.java)
        if (!keyguardManager.isKeyguardLocked) {
            openInMainActivity(route)
            return
        }
        keyguardManager.requestDismissKeyguard(
            this,
            object : KeyguardManager.KeyguardDismissCallback() {
                override fun onDismissSucceeded() = openInMainActivity(route)
            }
        )
    }

    private fun openInMainActivity(route: String) {
        startActivity(Intent(this, MainActivity::class.java).putExtra("route", route))
        finish()
    }
}
