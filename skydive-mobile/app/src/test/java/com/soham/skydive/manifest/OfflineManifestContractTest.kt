package com.soham.skydive.manifest

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Document
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Verifies the actual merged `offlineDebug` AndroidManifest.xml contract:
 * - Zero INTERNET, ACCESS_NETWORK_STATE, FOREGROUND_SERVICE_DATA_SYNC
 * - Zero AccessibilityService / BIND_ACCESSIBILITY_SERVICE, RECORD_AUDIO, CAMERA
 * - Declares FloatingOrbService (specialUse + subtype property) and SYSTEM_ALERT_WINDOW
 */
class OfflineManifestContractTest {

    @Test
    fun offlineMergedManifest_hasStrictOfflineAndSafetyBoundaries() {
        val manifestFile = locateMergedManifest(
            propertyName = "skydive.offlineMergedManifest",
            relativePath = "build/intermediates/merged_manifest/offlineDebug/processOfflineDebugMainManifest/AndroidManifest.xml",
        )
        assertTrue(
            "Merged offlineDebug manifest not found at ${manifestFile.absolutePath}. Run :app:processOfflineDebugMainManifest first.",
            manifestFile.exists(),
        )

        val doc = parseXml(manifestFile)
        val permissions = extractUsesPermissions(doc)

        // Forbidden network & invasive permissions in offline flavor
        assertFalse("offline must NOT declare INTERNET", "android.permission.INTERNET" in permissions)
        assertFalse("offline must NOT declare ACCESS_NETWORK_STATE", "android.permission.ACCESS_NETWORK_STATE" in permissions)
        assertFalse("offline must NOT declare FOREGROUND_SERVICE_DATA_SYNC", "android.permission.FOREGROUND_SERVICE_DATA_SYNC" in permissions)
        assertFalse("offline must NOT declare BIND_ACCESSIBILITY_SERVICE", "android.permission.BIND_ACCESSIBILITY_SERVICE" in permissions)
        assertFalse("offline must NOT declare CAMERA", "android.permission.CAMERA" in permissions)

        // Required overlay & V2 on-device voice permissions
        assertTrue("offline must declare RECORD_AUDIO for V2 on-device voice", "android.permission.RECORD_AUDIO" in permissions)
        assertTrue("offline must declare SYSTEM_ALERT_WINDOW", "android.permission.SYSTEM_ALERT_WINDOW" in permissions)
        assertTrue("offline must declare FOREGROUND_SERVICE", "android.permission.FOREGROUND_SERVICE" in permissions)
        assertTrue("offline must declare FOREGROUND_SERVICE_SPECIAL_USE", "android.permission.FOREGROUND_SERVICE_SPECIAL_USE" in permissions)

        // Application-level cleartext enforcement
        val application = doc.getElementsByTagName("application").item(0) as Element
        assertEquals(
            "offline must set android:usesCleartextTraffic=\"false\"",
            "false",
            application.getAttributeNS(ANDROID_NS, "usesCleartextTraffic"),
        )

        // Zero AccessibilityService anywhere in merged manifest
        assertFalse(
            "offline must NOT declare any AccessibilityService",
            hasAccessibilityService(doc),
        )

        // FloatingOrbService must be declared with foregroundServiceType=specialUse + subtype property
        val orbService = findService(doc, "com.soham.skydive.overlay.FloatingOrbService")
            ?: findService(doc, ".overlay.FloatingOrbService")
        assertNotNull("offline merged manifest must declare FloatingOrbService", orbService)
        assertEquals(
            "false",
            orbService!!.getAttributeNS(ANDROID_NS, "exported"),
        )
        assertEquals(
            "specialUse",
            orbService.getAttributeNS(ANDROID_NS, "foregroundServiceType"),
        )
        val subtypeProperty = findProperty(orbService, "android.app.PROPERTY_SPECIAL_USE_FGS_SUBTYPE")
        assertNotNull("FloatingOrbService must declare PROPERTY_SPECIAL_USE_FGS_SUBTYPE", subtypeProperty)
        assertTrue(
            "PROPERTY_SPECIAL_USE_FGS_SUBTYPE must be non-blank",
            subtypeProperty!!.getAttributeNS(ANDROID_NS, "value").isNotBlank(),
        )
    }

    companion object {
        const val ANDROID_NS = "http://schemas.android.com/apk/res/android"

        fun locateMergedManifest(propertyName: String, relativePath: String): File {
            System.getProperty(propertyName)?.takeIf { it.isNotBlank() }?.let { return File(it) }
            val direct = File(relativePath)
            if (direct.exists()) return direct
            val fromRoot = File("app/$relativePath")
            if (fromRoot.exists()) return fromRoot
            return direct
        }

        fun parseXml(file: File): Document {
            val factory = DocumentBuilderFactory.newInstance().apply {
                isNamespaceAware = true
            }
            return factory.newDocumentBuilder().parse(file)
        }

        fun extractUsesPermissions(doc: Document): Set<String> {
            val nodes = doc.getElementsByTagName("uses-permission")
            val result = mutableSetOf<String>()
            for (i in 0 until nodes.length) {
                val el = nodes.item(i) as Element
                val name = el.getAttributeNS(ANDROID_NS, "name")
                if (name.isNotBlank()) result += name
            }
            return result
        }

        fun hasAccessibilityService(doc: Document): Boolean {
            val services = doc.getElementsByTagName("service")
            for (i in 0 until services.length) {
                val service = services.item(i) as Element
                val perm = service.getAttributeNS(ANDROID_NS, "permission")
                if (perm == "android.permission.BIND_ACCESSIBILITY_SERVICE") return true
                val actions = service.getElementsByTagName("action")
                for (j in 0 until actions.length) {
                    val action = actions.item(j) as Element
                    if (action.getAttributeNS(ANDROID_NS, "name") == "android.accessibilityservice.AccessibilityService") {
                        return true
                    }
                }
            }
            return false
        }

        fun findService(doc: Document, name: String): Element? {
            val services = doc.getElementsByTagName("service")
            for (i in 0 until services.length) {
                val el = services.item(i) as Element
                if (el.getAttributeNS(ANDROID_NS, "name") == name) return el
            }
            return null
        }

        fun findProperty(parent: Element, name: String): Element? {
            val props = parent.getElementsByTagName("property")
            for (i in 0 until props.length) {
                val el = props.item(i) as Element
                if (el.getAttributeNS(ANDROID_NS, "name") == name) return el
            }
            return null
        }
    }
}
