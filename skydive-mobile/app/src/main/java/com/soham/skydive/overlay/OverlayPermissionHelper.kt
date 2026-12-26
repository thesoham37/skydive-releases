package com.soham.skydive.overlay

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings

enum class OverlayPermissionStatus {
    GRANTED,
    DENIED,
    UNSUPPORTED,
}

data class OverlayPermissionRationale(
    val title: String,
    val summary: String,
    val disclosures: List<String>,
    val primaryActionLabel: String = "Open Settings",
    val secondaryActionLabel: String = "Not now",
)

/**
 * Checks `SYSTEM_ALERT_WINDOW` status, builds transparent user-facing rationale copy,
 * and launches system overlay settings safely without assuming vendor intent resolution.
 */
object OverlayPermissionHelper {

    fun checkStatus(context: Context): OverlayPermissionStatus {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            if (Settings.canDrawOverlays(context)) {
                OverlayPermissionStatus.GRANTED
            } else {
                OverlayPermissionStatus.DENIED
            }
        } else {
            OverlayPermissionStatus.UNSUPPORTED
        }
    }

    fun canDrawOverlays(context: Context): Boolean =
        checkStatus(context) == OverlayPermissionStatus.GRANTED

    fun shouldStopForRevokedPermission(context: Context): Boolean =
        !canDrawOverlays(context)

    fun buildRationale(): OverlayPermissionRationale = OverlayPermissionRationale(
        title = "Enable Floating Assistant Orb",
        summary = "SKYDIVE MOBILE uses Android's \"Display over other apps\" permission to show a small, draggable status orb when you turn it on.",
        disclosures = listOf(
            "Only renders the visible SKYDIVE orb — never reads other apps or uses AccessibilityService.",
            "Shows a persistent notification with explicit Open and Dismiss controls while active.",
            "Tap to open the app, drag to snap to screen edges, or long-press to dismiss immediately.",
            "You can revoke this permission anytime in Android Settings and the orb shuts down gracefully.",
        ),
        primaryActionLabel = "Open System Settings",
        secondaryActionLabel = "Cancel",
    )

    fun createOverlaySettingsIntent(context: Context): Intent {
        val packageUri = Uri.parse("package:${context.packageName}")
        val primary = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, packageUri)
        if (context !is android.app.Activity) {
            primary.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val packageManager = context.packageManager
        if (primary.resolveActivity(packageManager) != null) {
            return primary
        }

        val fallback = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri)
        if (context !is android.app.Activity) {
            fallback.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return fallback
    }

    fun launchOverlaySettings(context: Context): Boolean {
        val intent = createOverlaySettingsIntent(context)
        return runCatching {
            context.startActivity(intent)
            true
        }.getOrElse {
            val genericFallback = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION).apply {
                if (context !is android.app.Activity) {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
            runCatching {
                context.startActivity(genericFallback)
                true
            }.getOrDefault(false)
        }
    }
}
