package com.soham.skydive

import com.soham.skydive.security.HashVerifier
import com.soham.skydive.security.PathSafetyValidator
import com.soham.skydive.security.VerificationStatus
import com.soham.skydive.storage.ModelRootStorage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class PathSafetyAndHashVerifierTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun rejectsTraversalAbsoluteNullBytesAndZipSlip() {
        assertFalse(PathSafetyValidator.validateRelativePath("../escape.gguf").isValid)
        assertFalse(PathSafetyValidator.validateRelativePath("models/../../etc/passwd").isValid)
        assertFalse(PathSafetyValidator.validateRelativePath("/data/local/tmp/model.gguf").isValid)
        assertFalse(PathSafetyValidator.validateRelativePath("model\u0000.gguf").isValid)
        assertFalse(PathSafetyValidator.validateArchiveEntryPath("..\\windows\\system32\\cmd.exe").isValid)
        assertFalse(PathSafetyValidator.validateArchiveEntryPath("../../libevil.so").isValid)
        assertTrue(PathSafetyValidator.validateRelativePath("installed/tiny-model/weights.gguf", requireAllowedModelExtension = true).isValid)
    }

    @Test
    fun rejectsExecutableScriptsAndNativeLibraries() {
        assertFalse(PathSafetyValidator.validateRelativePath("installed/m/plugin.so").isValid)
        assertFalse(PathSafetyValidator.validateRelativePath("installed/m/setup.sh").isValid)
        assertFalse(PathSafetyValidator.validateRelativePath("installed/m/run.py").isValid)
        assertFalse(PathSafetyValidator.validateRelativePath("installed/m/patch.dex").isValid)
        assertFalse(PathSafetyValidator.validateRelativePath("installed/m/evil.apk").isValid)
        assertTrue(PathSafetyValidator.validateRelativePath("installed/m/model.gguf", requireAllowedModelExtension = true).isValid)
        assertTrue(PathSafetyValidator.validateRelativePath("installed/m/config.json", requireAllowedModelExtension = true).isValid)
    }

    @Test
    fun enforcesHttpsForRemoteRepositoryUrls() {
        assertTrue(PathSafetyValidator.validateRepositoryUrl("https://huggingface.co/api/models").isValid)
        assertFalse(PathSafetyValidator.validateRepositoryUrl("http://huggingface.co/api/models").isValid)
        assertFalse(PathSafetyValidator.validateRepositoryUrl("file:///etc/passwd").isValid)
        assertFalse(PathSafetyValidator.validateRepositoryUrl("https://user:pass@huggingface.co/api").isValid)
    }

    @Test
    fun modelRootStorageBlocksSymlinkEscape() {
        val root = tempFolder.newFolder("model_root")
        val outside = tempFolder.newFile("secret.txt").apply { writeText("outside-data") }
        val storage = ModelRootStorage(root)

        val link = File(root, "escape.txt")
        Files.createSymbolicLink(link.toPath(), outside.toPath())

        var threw = false
        try {
            storage.resolveSafeRelativePath("escape.txt")
        } catch (_: SecurityException) {
            threw = true
        }
        assertTrue("Expected SecurityException for symlink escaping root", threw)
    }

    @Test
    fun hashVerifierDistinguishesPublisherLocalMismatchAndMissing() {
        val missing = File(tempFolder.root, "does_not_exist.gguf")
        assertEquals(VerificationStatus.MISSING, HashVerifier.verifyFile(missing, null).status)

        val file = tempFolder.newFile("sample.gguf").apply {
            writeText("skydive-test-weights")
        }
        val expected = HashVerifier.computeSha256(file)

        val localOnly = HashVerifier.verifyFile(file, null)
        assertEquals(VerificationStatus.LOCAL_COMPUTED_ONLY, localOnly.status)
        assertEquals(expected, localOnly.computedSha256)

        val verified = HashVerifier.verifyFile(file, "sha256:$expected")
        assertEquals(VerificationStatus.PUBLISHER_VERIFIED, verified.status)
        assertTrue(verified.isTrustedForRegistration)

        val mismatch = HashVerifier.verifyFile(file, "0".repeat(64))
        assertEquals(VerificationStatus.MISMATCH, mismatch.status)
        assertFalse(mismatch.isTrustedForRegistration)
    }
}
