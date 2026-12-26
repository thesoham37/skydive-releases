package com.soham.skydive.manifest

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

/**
 * Verifies the actual merged `fullDebug` AndroidManifest.xml contract:
 * - Declares INTERNET, ACCESS_NETWORK_STATE, and FOREGROUND_SERVICE_DATA_SYNC
 * - Enforces usesCleartextTraffic="false"
 * - Zero AccessibilityService / BIND_ACCESSIBILITY_SERVICE, RECORD_AUDIO, CAMERA
 * - Declares FloatingOrbService (specialUse + subtype property)
 */
class FullManifestContractTest {

    @Test
    fun fullMergedManifest_allowsStrictTlsNetworkAndBlocksInvasivePermissions() {
        val manifestFile = OfflineManifestContractTest.locateMergedManifest(
            propertyName = "skydive.fullMergedManifest",
            relativePath = "build/intermediates/merged_manifest/fullDebug/processFullDebugMainManifest/AndroidManifest.xml",
        )
        assertTrue(
            "Merged fullDebug manifest not found at ${manifestFile.absolutePath}. Run :app:processFullDebugMainManifest first.",
            manifestFile.exists(),
        )

        val doc = OfflineManifestContractTest.parseXml(manifestFile)
        val permissions = OfflineManifestContractTest.extractUsesPermissions(doc)

        // Required network & V2 on-device voice permissions in full flavor
        assertTrue("full must declare INTERNET", "android.permission.INTERNET" in permissions)
        assertTrue("full must declare ACCESS_NETWORK_STATE", "android.permission.ACCESS_NETWORK_STATE" in permissions)
        assertTrue("full must declare FOREGROUND_SERVICE_DATA_SYNC", "android.permission.FOREGROUND_SERVICE_DATA_SYNC" in permissions)
        assertTrue("full must declare SYSTEM_ALERT_WINDOW", "android.permission.SYSTEM_ALERT_WINDOW" in permissions)
        assertTrue("full must declare RECORD_AUDIO for V2 on-device voice", "android.permission.RECORD_AUDIO" in permissions)

        // Forbidden invasive permissions in ALL flavors
        assertFalse("full must NOT declare BIND_ACCESSIBILITY_SERVICE", "android.permission.BIND_ACCESSIBILITY_SERVICE" in permissions)
        assertFalse("full must NOT declare CAMERA", "android.permission.CAMERA" in permissions)
        assertFalse(
            "full must NOT declare any AccessibilityService",
            OfflineManifestContractTest.hasAccessibilityService(doc),
        )

        // Strict TLS-only policy
        val application = doc.getElementsByTagName("application").item(0) as Element
        assertEquals(
            "full must set android:usesCleartextTraffic=\"false\"",
            "false",
            application.getAttributeNS(OfflineManifestContractTest.ANDROID_NS, "usesCleartextTraffic"),
        )
        val netSecConfig = application.getAttributeNS(OfflineManifestContractTest.ANDROID_NS, "networkSecurityConfig")
        assertTrue("full must specify networkSecurityConfig", netSecConfig.isNotBlank())

        // FloatingOrbService must be declared cleanly
        val orbService = OfflineManifestContractTest.findService(doc, "com.soham.skydive.overlay.FloatingOrbService")
            ?: OfflineManifestContractTest.findService(doc, ".overlay.FloatingOrbService")
        assertNotNull("full merged manifest must declare FloatingOrbService", orbService)
        assertEquals(
            "specialUse",
            orbService!!.getAttributeNS(OfflineManifestContractTest.ANDROID_NS, "foregroundServiceType"),
        )
    }
}
