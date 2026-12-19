package com.example.control

import android.app.KeyguardManager
import android.content.Context

/**
 * Enforces Joyride's non-negotiable safety rules in code before any action executes:
 * 1. Never act while the device is on the lock screen.
 * 2. Block all actions on PermissionController, PackageInstaller, or Settings permission screens.
 * 3. Never type into password fields (isPassword nodes).
 */
object SafetyGuard {

    private val blockedPackages = setOf(
        "com.android.permissioncontroller",
        "com.google.android.permissioncontroller",
        "com.android.packageinstaller",
        "com.google.android.packageinstaller",
    )

    private val settingsPackages = setOf(
        "com.android.settings",
        "com.google.android.settings",
    )

    private val restrictedSettingsKeywords = listOf(
        "permission",
        "grant",
        "appops",
        "managepermissions",
        "installunknown",
        "accessibility",
        "deviceadmin",
        "security",
        "biometric",
        "lockscreen",
        "credential",
    )

    fun isDeviceLocked(context: Context): Boolean {
        val keyguardManager = context.getSystemService(KeyguardManager::class.java)
        return keyguardManager?.isKeyguardLocked == true
    }

    fun isBlockedForegroundScreen(packageName: String?, className: String? = null): Boolean {
        if (packageName.isNullOrBlank()) return false
        val pkg = packageName.lowercase()
        if (pkg in blockedPackages) return true
        if (pkg in settingsPackages) {
            val cls = className.orEmpty().lowercase()
            if (cls.isBlank() || restrictedSettingsKeywords.any { it in cls }) {
                return true
            }
        }
        return false
    }

    fun isPasswordFieldBlocked(isPasswordNode: Boolean): Boolean = isPasswordNode
}
