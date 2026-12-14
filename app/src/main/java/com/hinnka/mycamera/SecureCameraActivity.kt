package com.hinnka.mycamera

import android.app.KeyguardManager
import android.content.Intent
import android.os.Bundle
import android.view.WindowManager

/**
 * Camera entry point for secure launches from the lock screen.
 *
 * Keep the regular task and its restored navigation state behind the keyguard.
 */
class SecureCameraActivity : MainActivity() {

    override val isSecureCamera: Boolean = true

    override fun onCreate(savedInstanceState: Bundle?) {
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        super.onCreate(savedInstanceState)
    }

    override fun onStop() {
        super.onStop()
        // A later lock-screen launch must not reuse thumbnails or multi-exposure previews.
        if (!isChangingConfigurations && !isFinishing) finish()
    }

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
