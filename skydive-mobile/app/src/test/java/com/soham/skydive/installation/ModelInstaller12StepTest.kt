package com.soham.skydive.installation

import com.soham.skydive.discovery.HashSource
import com.soham.skydive.discovery.ModelSourceType
import com.soham.skydive.security.HashVerifier
import com.soham.skydive.security.VerificationStatus
import com.soham.skydive.storage.AccelerationChoice
import com.soham.skydive.storage.InstallJobState
import com.soham.skydive.storage.InstallationJobEntity
import com.soham.skydive.storage.ModelEntity
import com.soham.skydive.storage.ModelFileEntity
import com.soham.skydive.storage.ModelProfileEntity
import com.soham.skydive.storage.ModelRootStorage
import com.soham.skydive.storage.ModelState
import com.soham.skydive.storage.VerificationMethod
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ModelInstaller12StepTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private class FakePersistenceStore : ModelPersistenceStore {
        val models = linkedMapOf<String, ModelEntity>()
        val files = linkedMapOf<String, List<ModelFileEntity>>()
        val profiles = linkedMapOf<String, ModelProfileEntity>()
        val jobs = linkedMapOf<String, InstallationJobEntity>()

        override suspend fun getModel(modelKey: String): ModelEntity? = models[modelKey]
        override suspend fun getModelFiles(modelKey: String): List<ModelFileEntity> = files[modelKey].orEmpty()
        override suspend fun getModelProfile(modelKey: String): ModelProfileEntity? = profiles[modelKey]

        override suspend fun upsertJob(job: InstallationJobEntity) {
            jobs[job.jobId] = job
        }

        override suspend fun updateJobProgress(
            jobId: String,
            state: InstallJobState,
            bytesDownloaded: Long,
            totalBytes: Long,
            updatedAt: Long,
        ) {
            val current = jobs[jobId] ?: return
            jobs[jobId] = current.copy(
                state = state,
                bytesDownloaded = bytesDownloaded,
                totalBytes = totalBytes,
                updatedAt = updatedAt,
            )
        }

        override suspend fun updateJobTerminal(
            jobId: String,
            state: InstallJobState,
            errorCode: String?,
            errorMessage: String?,
            retryCount: Int,
            finishedAt: Long?,
            updatedAt: Long,
        ) {
            val current = jobs[jobId] ?: return
            jobs[jobId] = current.copy(
                state = state,
                errorCode = errorCode,
                errorMessage = errorMessage,
                retryCount = retryCount,
                finishedAt = finishedAt,
                updatedAt = updatedAt,
            )
        }

        override suspend fun registerModelAtomically(
            model: ModelEntity,
            files: List<ModelFileEntity>,
            profile: ModelProfileEntity?,
        ) {
            models[model.modelKey] = model
            this.files[model.modelKey] = files
            if (profile != null) {
                profiles[model.modelKey] = profile
            }
        }

        override suspend fun upsertProfile(profile: ModelProfileEntity) {
            profiles[profile.modelKey] = profile
        }

        override suspend fun updateModelReady(modelKey: String, isCompatibilityMeasured: Boolean, updatedAt: Long) {
            val current = models[modelKey] ?: return
            models[modelKey] = current.copy(
                state = ModelState.READY,
                isCompatibilityMeasured = isCompatibilityMeasured,
                revision = current.revision + 1L,
                updatedAt = updatedAt,
            )
        }

        override suspend fun restoreModelSnapshot(
            modelKey: String,
            previousModel: ModelEntity?,
            previousFiles: List<ModelFileEntity>,
            previousProfile: ModelProfileEntity?,
        ) {
            if (previousModel == null) {
                models.remove(modelKey)
                files.remove(modelKey)
                profiles.remove(modelKey)
            } else {
                models[modelKey] = previousModel
                files[modelKey] = previousFiles
                if (previousProfile != null) {
                    profiles[modelKey] = previousProfile
                } else {
                    profiles.remove(modelKey)
                }
            }
        }
    }

    private fun createGgufFile(name: String, suffixText: String = "weights-v1"): File {
        val file = tempFolder.newFile(name)
        val header = byteArrayOf(0x47, 0x47, 0x55, 0x46, 0x03, 0x00, 0x00, 0x00) // "GGUF" v3
        file.writeBytes(header + suffixText.toByteArray(Charsets.UTF_8))
        return file
    }

    private fun defaultPreflight(
        freeStorageBytes: Long = 2L * 1024L * 1024L * 1024L,
        availableRamBytes: Long = 2L * 1024L * 1024L * 1024L,
        abis: List<String> = listOf("arm64-v8a"),
    ) = DevicePreflightContext(
        supportedAbis = abis,
        availableMemoryBytes = availableRamBytes,
        totalMemoryBytes = 4L * 1024L * 1024L * 1024L,
        ramClassLabel = "4GB",
        cpuCoreCount = 8,
        freeStorageOverrideBytes = freeStorageBytes,
    )

    @Test
    fun happyPath_localComputedOnly_completesAllStepsAndMarksReady() = runTest {
        val storage = ModelRootStorage(tempFolder.newFolder("models_root"))
        val store = FakePersistenceStore()
        val source = createGgufFile("tiny-q4_k_m.gguf")
        val expectedHash = HashVerifier.computeSha256(source)

        val installer = ModelInstaller(storage, store)
        val request = InstallRequest(
            jobId = "job-local-01",
            modelKey = "saf-tiny-01",
            repositoryId = "local-saf",
            sourceType = ModelSourceType.LOCAL_SAF,
            publisher = "local",
            displayName = "Tiny Local",
            repoId = "tiny-q4_k_m.gguf",
            requestedRevision = "local-v1",
            licenseId = "apache-2.0",
            files = listOf(
                InstallFileSpec(
                    relativePath = "tiny-q4_k_m.gguf",
                    expectedSizeBytes = source.length(),
                    expectedSha256 = null, // triggers LOCAL_COMPUTED_ONLY
                    hashSource = HashSource.NONE,
                    localSourceFile = source,
                ),
            ),
            preflightContext = defaultPreflight(),
        )

        val outcome = installer.install(request)
        assertTrue("Expected Success, got $outcome", outcome is InstallOutcome.Success)
        val success = outcome as InstallOutcome.Success

        assertEquals(ModelState.READY, success.model.state)
        assertFalse(success.model.isCompatibilityMeasured)
        assertEquals(VerificationStatus.LOCAL_COMPUTED_ONLY, success.verificationStatuses["tiny-q4_k_m.gguf"])
        assertEquals(expectedHash, success.files.single().sha256)
        assertEquals(VerificationMethod.LOCAL_COMPUTED_SHA256, success.files.single().verificationMethod)
        assertEquals(InstallJobState.SUCCEEDED, store.jobs["job-local-01"]?.state)
        assertTrue(File(storage.rootDir, success.files.single().relativePath).exists())
        assertFalse(File(storage.stagingRootDir(), "job-local-01").exists())
        assertNotNull(store.profiles["saf-tiny-01"])
    }

    @Test
    fun happyPath_publisherVerified_withMeasuredTestLoadHook() = runTest {
        val storage = ModelRootStorage(tempFolder.newFolder("models_root_pub"))
        val store = FakePersistenceStore()
        val source = createGgufFile("mini-pub.gguf", "publisher-verified-weights")
        val sha256 = HashVerifier.computeSha256(source)

        val hook = ModelTestLoadHook { model, files, _, modelDir ->
            assertTrue(modelDir.exists())
            assertEquals(1, files.size)
            assertEquals(ModelState.UPDATING, model.state) // Not READY before test load!
            TestLoadResult(
                passed = true,
                outputPreview = "ok",
                ttftMs = 420.5,
                tokensPerSec = 9.2,
                peakMemoryBytes = 512L * 1024L * 1024L,
                loadTimeMs = 1100L,
                isMeasured = true,
            )
        }

        val installer = ModelInstaller(storage, store, testLoadHook = hook)
        val outcome = installer.install(
            InstallRequest(
                jobId = "job-pub-01",
                modelKey = "hf-mini-pub-01",
                repositoryId = "hugging-face-hub",
                sourceType = ModelSourceType.HUGGING_FACE,
                publisher = "org",
                displayName = "Mini Pub",
                repoId = "org/mini-pub",
                requestedRevision = "0123456789abcdef0123456789abcdef01234567",
                licenseId = "mit",
                sourceUrl = "https://huggingface.co/org/mini-pub",
                files = listOf(
                    InstallFileSpec(
                        relativePath = "mini-pub.gguf",
                        expectedSizeBytes = source.length(),
                        expectedSha256 = sha256,
                        hashSource = HashSource.PUBLISHER_SHA256,
                        localSourceFile = source,
                    ),
                ),
                preflightContext = defaultPreflight(),
            ),
        )

        assertTrue("Expected Success, got $outcome", outcome is InstallOutcome.Success)
        val success = outcome as InstallOutcome.Success
        assertEquals(VerificationStatus.PUBLISHER_VERIFIED, success.verificationStatuses["mini-pub.gguf"])
        assertEquals(VerificationMethod.PUBLISHER_SHA256, success.files.single().verificationMethod)
        assertTrue(success.model.isCompatibilityMeasured)
        assertEquals(ModelState.READY, store.models["hf-mini-pub-01"]?.state)
    }

    @Test
    fun sha256Mismatch_rollsBackAndPreservesPriorWorkingModel() = runTest {
        val storage = ModelRootStorage(tempFolder.newFolder("models_root_rb"))
        val store = FakePersistenceStore()
        val v1Source = createGgufFile("model-v1.gguf", "working-v1-content")
        val v1Hash = HashVerifier.computeSha256(v1Source)
        val installer = ModelInstaller(storage, store)

        // First install succeeds cleanly
        val first = installer.install(
            InstallRequest(
                jobId = "job-v1",
                modelKey = "hf-shared-key",
                repositoryId = "hugging-face-hub",
                sourceType = ModelSourceType.HUGGING_FACE,
                publisher = "org",
                displayName = "Working Model V1",
                repoId = "org/model",
                requestedRevision = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
                licenseId = "apache-2.0",
                files = listOf(
                    InstallFileSpec(
                        relativePath = "model.gguf",
                        expectedSizeBytes = v1Source.length(),
                        expectedSha256 = v1Hash,
                        hashSource = HashSource.PUBLISHER_SHA256,
                        localSourceFile = v1Source,
                    ),
                ),
                preflightContext = defaultPreflight(),
            ),
        )
        assertTrue(first is InstallOutcome.Success)
        val v1InstalledFile = File(storage.modelDir("hf-shared-key"), "model.gguf")
        assertTrue(v1InstalledFile.exists())

        // Attempt replacement with WRONG expected SHA-256
        val v2Source = createGgufFile("model-v2.gguf", "tampered-v2-content")
        val wrongHash = "0".repeat(64)
        val second = installer.install(
            InstallRequest(
                jobId = "job-v2-bad-hash",
                modelKey = "hf-shared-key",
                repositoryId = "hugging-face-hub",
                sourceType = ModelSourceType.HUGGING_FACE,
                publisher = "org",
                displayName = "Tampered V2",
                repoId = "org/model",
                requestedRevision = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb",
                licenseId = "apache-2.0",
                approvals = InstallApprovalState(grantedGates = setOf(InstallApprovalGate.DESTRUCTIVE_REPLACE)),
                files = listOf(
                    InstallFileSpec(
                        relativePath = "model.gguf",
                        expectedSizeBytes = v2Source.length(),
                        expectedSha256 = wrongHash,
                        hashSource = HashSource.PUBLISHER_SHA256,
                        localSourceFile = v2Source,
                    ),
                ),
                preflightContext = defaultPreflight(),
            ),
        )

        assertTrue("Expected Failure, got $second", second is InstallOutcome.Failure)
        val failure = second as InstallOutcome.Failure
        assertEquals(InstallStep.VERIFY_INTEGRITY, failure.failedStep)
        assertEquals("SHA256_MISMATCH", failure.errorCode)
        assertTrue(failure.rolledBack)
        assertTrue(failure.preservedExistingModel)

        // Prior working model file & DB state are 100% preserved!
        assertEquals(v1Hash, HashVerifier.computeSha256(v1InstalledFile))
        assertEquals("Working Model V1", store.models["hf-shared-key"]?.displayName)
        assertEquals(ModelState.READY, store.models["hf-shared-key"]?.state)
        assertEquals(InstallJobState.ROLLED_BACK, store.jobs["job-v2-bad-hash"]?.state)
        assertFalse(File(storage.stagingRootDir(), "job-v2-bad-hash").exists())
    }

    @Test
    fun testLoadFailure_rollsBackFilesAndRestoresPriorWorkingModel() = runTest {
        val storage = ModelRootStorage(tempFolder.newFolder("models_root_testload_rb"))
        val store = FakePersistenceStore()
        val v1Source = createGgufFile("tl-v1.gguf", "good-v1")
        val v1Hash = HashVerifier.computeSha256(v1Source)

        val goodInstaller = ModelInstaller(storage, store)
        val first = goodInstaller.install(
            InstallRequest(
                jobId = "job-tl-v1",
                modelKey = "hf-tl-model",
                repositoryId = "hugging-face-hub",
                sourceType = ModelSourceType.LOCAL_SAF,
                publisher = "local",
                displayName = "Good V1",
                repoId = "tl-v1.gguf",
                requestedRevision = "local-v1",
                licenseId = "mit",
                files = listOf(InstallFileSpec("model.gguf", expectedSizeBytes = v1Source.length(), expectedSha256 = v1Hash, localSourceFile = v1Source)),
                preflightContext = defaultPreflight(),
            ),
        )
        assertTrue(first is InstallOutcome.Success)

        val v2Source = createGgufFile("tl-v2.gguf", "crashing-v2")
        val failingInstaller = ModelInstaller(
            storage,
            store,
            testLoadHook = { _, _, _, _ ->
                TestLoadResult(passed = false, failureReason = "Unsupported tensor operator")
            },
        )
        val second = failingInstaller.install(
            InstallRequest(
                jobId = "job-tl-v2",
                modelKey = "hf-tl-model",
                repositoryId = "hugging-face-hub",
                sourceType = ModelSourceType.LOCAL_SAF,
                publisher = "local",
                displayName = "Bad V2",
                repoId = "tl-v2.gguf",
                requestedRevision = "local-v2",
                licenseId = "mit",
                approvals = InstallApprovalState(grantedGates = setOf(InstallApprovalGate.DESTRUCTIVE_REPLACE)),
                files = listOf(InstallFileSpec("v2.gguf", expectedSizeBytes = v2Source.length(), localSourceFile = v2Source)),
                preflightContext = defaultPreflight(),
            ),
        )

        assertTrue(second is InstallOutcome.Failure)
        val failure = second as InstallOutcome.Failure
        assertEquals(InstallStep.TEST_LOAD_AND_BENCHMARK, failure.failedStep)
        assertTrue(failure.rolledBack)
        assertTrue(failure.preservedExistingModel)

        val installedDir = storage.modelDir("hf-tl-model")
        assertTrue(File(installedDir, "model.gguf").exists())
        assertFalse(File(installedDir, "v2.gguf").exists())
        assertEquals(v1Hash, HashVerifier.computeSha256(File(installedDir, "model.gguf")))
        assertEquals("Good V1", store.models["hf-tl-model"]?.displayName)
    }

    @Test
    fun pathTraversal_isRejected() = runTest {
        val storage = ModelRootStorage(tempFolder.newFolder("models_root_trav"))
        val store = FakePersistenceStore()
        val source = createGgufFile("legit.gguf")
        val installer = ModelInstaller(storage, store)

        val outcome = installer.install(
            InstallRequest(
                jobId = "job-trav",
                modelKey = "saf-trav",
                repositoryId = "local-saf",
                sourceType = ModelSourceType.LOCAL_SAF,
                publisher = "local",
                displayName = "Traversal Attempt",
                repoId = "evil",
                requestedRevision = "local-1",
                licenseId = "mit",
                files = listOf(InstallFileSpec("../escape.gguf", expectedSizeBytes = source.length(), localSourceFile = source)),
                preflightContext = defaultPreflight(),
            ),
        )

        assertTrue(outcome is InstallOutcome.Failure)
        val failure = outcome as InstallOutcome.Failure
        assertEquals("UNSAFE_FILE_PATH", failure.errorCode)
        assertNull(store.models["saf-trav"])
    }

    @Test
    fun nativeLibrarySo_andScriptSh_areRejected() = runTest {
        val storage = ModelRootStorage(tempFolder.newFolder("models_root_so"))
        val store = FakePersistenceStore()
        val badLib = tempFolder.newFile("evil.so").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
        val installer = ModelInstaller(storage, store)

        val soOutcome = installer.install(
            InstallRequest(
                jobId = "job-so",
                modelKey = "saf-so",
                repositoryId = "local-saf",
                sourceType = ModelSourceType.LOCAL_SAF,
                publisher = "local",
                displayName = "Native Lib",
                repoId = "evil.so",
                requestedRevision = "local-1",
                licenseId = "mit",
                files = listOf(InstallFileSpec("libevil.so", expectedSizeBytes = badLib.length(), localSourceFile = badLib)),
                preflightContext = defaultPreflight(),
            ),
        )
        assertTrue(soOutcome is InstallOutcome.Failure)
        assertEquals("UNSAFE_FILE_PATH", (soOutcome as InstallOutcome.Failure).errorCode)

        val shFile = tempFolder.newFile("install.sh").apply { writeText("#!/bin/sh\necho hi") }
        val shOutcome = installer.install(
            InstallRequest(
                jobId = "job-sh",
                modelKey = "saf-sh",
                repositoryId = "local-saf",
                sourceType = ModelSourceType.LOCAL_SAF,
                publisher = "local",
                displayName = "Shell Script",
                repoId = "install.sh",
                requestedRevision = "local-1",
                licenseId = "mit",
                files = listOf(InstallFileSpec("install.sh", expectedSizeBytes = shFile.length(), localSourceFile = shFile)),
                preflightContext = defaultPreflight(),
            ),
        )
        assertTrue(shOutcome is InstallOutcome.Failure)
        assertEquals("UNSAFE_FILE_PATH", (shOutcome as InstallOutcome.Failure).errorCode)
    }

    @Test
    fun lowStorage_isRejectedInPreflight() = runTest {
        val storage = ModelRootStorage(tempFolder.newFolder("models_root_low"))
        val store = FakePersistenceStore()
        val source = createGgufFile("big.gguf")
        val installer = ModelInstaller(storage, store)

        val outcome = installer.install(
            InstallRequest(
                jobId = "job-low-storage",
                modelKey = "saf-low",
                repositoryId = "local-saf",
                sourceType = ModelSourceType.LOCAL_SAF,
                publisher = "local",
                displayName = "Low Storage",
                repoId = "big.gguf",
                requestedRevision = "local-1",
                licenseId = "mit",
                files = listOf(InstallFileSpec("big.gguf", expectedSizeBytes = 500L * 1024L * 1024L, localSourceFile = source)),
                preflightContext = defaultPreflight(freeStorageBytes = 100L * 1024L * 1024L),
            ),
        )

        assertTrue(outcome is InstallOutcome.Failure)
        val failure = outcome as InstallOutcome.Failure
        assertEquals(InstallStep.PREFLIGHT_CHECKS, failure.failedStep)
        assertEquals("INSUFFICIENT_STORAGE", failure.errorCode)
    }

    @Test
    fun missingLicenseApproval_returnsNeedsApproval() = runTest {
        val storage = ModelRootStorage(tempFolder.newFolder("models_root_lic"))
        val store = FakePersistenceStore()
        val source = createGgufFile("llama-terms.gguf")
        val installer = ModelInstaller(storage, store)

        val outcome = installer.install(
            InstallRequest(
                jobId = "job-lic",
                modelKey = "hf-llama-terms",
                repositoryId = "hugging-face-hub",
                sourceType = ModelSourceType.HUGGING_FACE,
                publisher = "meta",
                displayName = "Llama Model",
                repoId = "meta/llama-gguf",
                requestedRevision = "cccccccccccccccccccccccccccccccccccccccc",
                licenseId = "llama3.2",
                files = listOf(InstallFileSpec("llama.gguf", expectedSizeBytes = source.length(), localSourceFile = source)),
                approvals = InstallApprovalState(grantedGates = emptySet()),
                preflightContext = defaultPreflight(),
            ),
        )

        assertTrue("Expected NeedsApproval, got $outcome", outcome is InstallOutcome.NeedsApproval)
        val approval = outcome as InstallOutcome.NeedsApproval
        assertTrue(InstallApprovalGate.LICENSE_ACCEPTANCE in approval.requiredGates)
        assertNull(store.models["hf-llama-terms"])
    }

    @Test
    fun userOverriddenProfile_isNeverSilentlyOverwritten() = runTest {
        val storage = ModelRootStorage(tempFolder.newFolder("models_root_ovr"))
        val store = FakePersistenceStore()
        val v1 = createGgufFile("ovr-v1.gguf", "weights-ovr-1")
        val customProfile = ModelProfileEntity(
            modelKey = "saf-ovr",
            contextLimitTokens = 1536,
            outputLimitTokens = 300,
            threadCount = 3,
            memoryBudgetBytes = 700L * 1024L * 1024L,
            accelerationChoice = AccelerationChoice.CPU,
            isUserOverridden = true,
            recommendationReason = "User customized for Redmi 13 5G",
            revision = 5L,
            updatedAt = 100L,
        )
        store.models["saf-ovr"] = ModelEntity(
            modelKey = "saf-ovr",
            publisher = "local",
            displayName = "Override Model",
            pinnedRevision = "local-1",
            architecture = "llama",
            format = "gguf",
            capabilitiesJson = "[\"TEXT_GENERATION\"]",
            state = ModelState.READY,
            totalSizeBytes = v1.length(),
            createdAt = 100L,
            updatedAt = 100L,
        )
        store.profiles["saf-ovr"] = customProfile

        val installer = ModelInstaller(storage, store)
        val outcome = installer.install(
            InstallRequest(
                jobId = "job-ovr-update",
                modelKey = "saf-ovr",
                repositoryId = "local-saf",
                sourceType = ModelSourceType.LOCAL_SAF,
                publisher = "local",
                displayName = "Override Model",
                repoId = "ovr-v1.gguf",
                requestedRevision = "local-2",
                licenseId = "mit",
                approvals = InstallApprovalState(grantedGates = setOf(InstallApprovalGate.DESTRUCTIVE_REPLACE)),
                files = listOf(InstallFileSpec("model.gguf", expectedSizeBytes = v1.length(), localSourceFile = v1)),
                preflightContext = defaultPreflight(),
            ),
        )

        assertTrue(outcome is InstallOutcome.Success)
        val savedProfile = store.profiles["saf-ovr"]!!
        assertTrue(savedProfile.isUserOverridden)
        assertEquals(1536, savedProfile.contextLimitTokens)
        assertEquals(3, savedProfile.threadCount)
        assertEquals(AccelerationChoice.CPU, savedProfile.accelerationChoice)
    }

    @Test
    fun invalidGgufMagicHeader_isRejectedInStep7() = runTest {
        val storage = ModelRootStorage(tempFolder.newFolder("models_root_magic"))
        val store = FakePersistenceStore()
        val fakeHtml = tempFolder.newFile("bad.gguf").apply {
            writeText("<html><body>502 Bad Gateway</body></html>")
        }
        val installer = ModelInstaller(storage, store)

        val outcome = installer.install(
            InstallRequest(
                jobId = "job-bad-magic",
                modelKey = "saf-bad-magic",
                repositoryId = "local-saf",
                sourceType = ModelSourceType.LOCAL_SAF,
                publisher = "local",
                displayName = "Disguised HTML",
                repoId = "bad.gguf",
                requestedRevision = "local-1",
                licenseId = "mit",
                files = listOf(InstallFileSpec("bad.gguf", expectedSizeBytes = fakeHtml.length(), localSourceFile = fakeHtml)),
                preflightContext = defaultPreflight(),
            ),
        )

        assertTrue(outcome is InstallOutcome.Failure)
        val failure = outcome as InstallOutcome.Failure
        assertEquals(InstallStep.VALIDATE_PATHS_AND_SIZES, failure.failedStep)
        assertEquals("INVALID_GGUF_HEADER", failure.errorCode)
        assertTrue(failure.rolledBack)
    }
}
