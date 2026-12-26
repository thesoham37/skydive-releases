package com.soham.skydive.discovery

import com.soham.skydive.installation.DownloadRequest
import com.soham.skydive.installation.DownloadResult
import com.soham.skydive.installation.NetworkPolicyChecker
import com.soham.skydive.installation.OkHttpResumableDownloader
import com.soham.skydive.security.HashVerifier
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class HuggingFaceAdapterTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun getModelDetails_extractsPinnedSha_ggufLfsSha256_andSanitizesUntrustedFiles() = runTest {
        val validSha = "a1b2c3d4e5f60718293a4b5c6d7e8f90a1b2c3d4e5f60718293a4b5c6d7e8f90"
        val pinnedCommit = "7b923e60af99239b876f33c192b736623ab573cf"

        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "application/json")
                .setBody(
                    """
                    {
                      "id": "demo-org/tiny-chat-gguf",
                      "sha": "$pinnedCommit",
                      "downloads": 4200,
                      "gated": false,
                      "tags": ["gguf", "llama", "license:apache-2.0"],
                      "cardData": { "license": "apache-2.0", "base_model": "demo/tiny-1b" },
                      "siblings": [
                        {
                          "rfilename": "tiny-chat-Q4_K_M.gguf",
                          "size": 123456789,
                          "lfs": { "sha256": "$validSha", "size": 123456789 }
                        },
                        {
                          "rfilename": "malicious.so",
                          "size": 500
                        },
                        {
                          "rfilename": "../traversal.gguf",
                          "size": 500
                        },
                        {
                          "rfilename": "bad-hash.gguf",
                          "size": 9999,
                          "lfs": { "sha256": "not-a-valid-sha" }
                        },
                        {
                          "rfilename": "README.md",
                          "size": 1200
                        }
                      ]
                    }
                    """.trimIndent(),
                ),
        )

        val baseUrl = server.url("/").toString().trimEnd('/')
        val adapter = HuggingFaceRepositoryAdapter(
            baseUrl = baseUrl,
            rateLimitTracker = RateLimitTracker(minIntervalMs = 0L),
            allowLoopbackHttpForTests = true,
        )

        val result = adapter.getModelDetails("demo-org/tiny-chat-gguf")
        assertTrue("Expected success, got $result", result is DiscoveryResult.Success)
        val model = (result as DiscoveryResult.Success).value

        assertEquals(pinnedCommit, model.pinnedRevision)
        assertTrue(model.revisionPinned)
        assertEquals("apache-2.0", model.licenseId)
        assertEquals("Q4_K_M", model.quantization)
        assertEquals(2, model.files.size) // Only valid .gguf files kept (.so, traversal, README filtered)

        val mainFile = model.files.first { it.relativePath == "tiny-chat-Q4_K_M.gguf" }
        assertEquals(validSha, mainFile.sha256)
        assertEquals(HashSource.PUBLISHER_SHA256, mainFile.hashSource)
        assertEquals(123456789L, mainFile.sizeBytes)
        assertEquals(DataConfidence.VERIFIED, mainFile.sizeConfidence)
        assertTrue(mainFile.downloadUrl!!.contains("/resolve/$pinnedCommit/tiny-chat-Q4_K_M.gguf"))

        val badHashFile = model.files.first { it.relativePath == "bad-hash.gguf" }
        assertEquals(null, badHashFile.sha256)
        assertEquals(HashSource.NONE, badHashFile.hashSource)

        val recorded = server.takeRequest()
        assertTrue(recorded.path!!.contains("blobs=true"))
    }

    @Test
    fun search_parsesLinkHeaderPagination() = runTest {
        val nextUrl = server.url("/api/models?cursor=page2").toString()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Link", "<$nextUrl>; rel=\"next\"")
                .setBody(
                    """
                    [
                      {
                        "id": "org/model-a-gguf",
                        "sha": "1111111111111111111111111111111111111111",
                        "downloads": 100,
                        "tags": ["gguf", "license:mit"],
                        "siblings": [
                          { "rfilename": "model-a-Q4_0.gguf", "size": 2048 }
                        ]
                      }
                    ]
                    """.trimIndent(),
                ),
        )

        val adapter = HuggingFaceRepositoryAdapter(
            baseUrl = server.url("/").toString().trimEnd('/'),
            rateLimitTracker = RateLimitTracker(minIntervalMs = 0L),
            allowLoopbackHttpForTests = true,
        )

        val res = adapter.search(DiscoveryQuery(query = "model-a", formatFilter = "gguf", pageSize = 10))
        assertTrue(res is DiscoveryResult.Success)
        val page = (res as DiscoveryResult.Success).value
        assertEquals(1, page.models.size)
        assertTrue(page.hasMore)
        assertEquals(nextUrl, page.nextCursor)
    }

    @Test
    fun search_handles429RateLimitWithRetryAfter() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(429)
                .addHeader("Retry-After", "12")
                .setBody("Too Many Requests"),
        )

        val adapter = HuggingFaceRepositoryAdapter(
            baseUrl = server.url("/").toString().trimEnd('/'),
            rateLimitTracker = RateLimitTracker(minIntervalMs = 0L, sleeper = {}),
            allowLoopbackHttpForTests = true,
        )

        val res = adapter.search(DiscoveryQuery(query = "tiny"))
        assertTrue(res is DiscoveryResult.Failure)
        val err = (res as DiscoveryResult.Failure).error
        assertTrue("Expected RateLimited, got $err", err is DiscoveryError.RateLimited)
        assertEquals(12L, (err as DiscoveryError.RateLimited).retryAfterSeconds)
    }

    @Test
    fun downloader_resumesWithHttpRangeAndComputesFullSha256() = runTest {
        val fullPayload = ("GGUF\u0003\u0000\u0000\u0000" + "0123456789ABCDEF".repeat(256)).toByteArray(Charsets.UTF_8)
        val expectedSha = HashVerifier.computeSha256(fullPayload.inputStream())
        val splitPoint = 1000

        // Seed partial `.part` file as if a previous attempt was interrupted after 1000 bytes
        val destFile = tempFolder.newFile("resumed.gguf")
        destFile.delete()
        val partFile = java.io.File(destFile.parentFile, "resumed.gguf.part")
        partFile.writeBytes(fullPayload.copyOfRange(0, splitPoint))

        val remaining = fullPayload.copyOfRange(splitPoint, fullPayload.size)
        server.enqueue(
            MockResponse()
                .setResponseCode(206)
                .addHeader("Content-Range", "bytes $splitPoint-${fullPayload.size - 1}/${fullPayload.size}")
                .setBody(Buffer().write(remaining)),
        )

        val downloader = OkHttpResumableDownloader(
            networkPolicyChecker = object : NetworkPolicyChecker {
                override fun isNetworkConnected() = true
                override fun isMeteredNetwork() = false
            },
            allowLoopbackHttpForTests = true,
            sleeper = {},
        )

        val url = server.url("/files/resumed.gguf").toString()
        val result = downloader.download(
            DownloadRequest(
                url = url,
                destinationFile = destFile,
                expectedSizeBytes = fullPayload.size.toLong(),
                expectedSha256 = expectedSha,
                requireWifiOnly = true,
                computeSha256WhileDownloading = true,
            ),
        )

        assertTrue("Expected Success, got $result", result is DownloadResult.Success)
        val success = result as DownloadResult.Success
        assertEquals(splitPoint.toLong(), success.resumedFromBytes)
        assertEquals(fullPayload.size.toLong(), success.bytesDownloaded)
        assertEquals(expectedSha, success.computedSha256)
        assertEquals(expectedSha, HashVerifier.computeSha256(destFile))
        assertFalse(partFile.exists())

        val req = server.takeRequest()
        assertEquals("bytes=$splitPoint-", req.getHeader("Range"))
    }

    @Test
    fun downloader_pausesOnMeteredNetworkWhenWifiOnlyEnabled() = runTest {
        val destFile = tempFolder.newFile("wifi_only.gguf")
        destFile.delete()

        val downloader = OkHttpResumableDownloader(
            networkPolicyChecker = object : NetworkPolicyChecker {
                override fun isNetworkConnected() = true
                override fun isMeteredNetwork() = true
            },
            allowLoopbackHttpForTests = true,
        )

        val result = downloader.download(
            DownloadRequest(
                url = server.url("/files/wifi_only.gguf").toString(),
                destinationFile = destFile,
                requireWifiOnly = true,
                allowMobileData = false,
            ),
        )

        assertTrue("Expected Paused, got $result", result is DownloadResult.Paused)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun downloader_rejectsNonHttpsInProductionMode() = runTest {
        val destFile = tempFolder.newFile("insecure.gguf")
        destFile.delete()

        val downloader = OkHttpResumableDownloader(
            allowLoopbackHttpForTests = false,
        )

        val result = downloader.download(
            DownloadRequest(
                url = "http://huggingface.co/org/model/resolve/main/model.gguf",
                destinationFile = destFile,
            ),
        )

        assertTrue(result is DownloadResult.Failure)
        assertEquals("UNSAFE_URL", (result as DownloadResult.Failure).errorCode)
    }

    @Test
    fun downloader_retriesOn429AndSucceeds() = runTest {
        val payload = "GGUF\u0003\u0000\u0000\u0000hello-retry".toByteArray(Charsets.UTF_8)
        server.enqueue(
            MockResponse()
                .setResponseCode(429)
                .addHeader("Retry-After", "1"),
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(Buffer().write(payload)),
        )

        val sleptMs = mutableListOf<Long>()
        val downloader = OkHttpResumableDownloader(
            networkPolicyChecker = object : NetworkPolicyChecker {
                override fun isNetworkConnected() = true
                override fun isMeteredNetwork() = false
            },
            allowLoopbackHttpForTests = true,
            sleeper = { sleptMs += it },
        )

        val destFile = tempFolder.newFile("retried.gguf").apply { delete() }
        val res = downloader.download(
            DownloadRequest(
                url = server.url("/files/retried.gguf").toString(),
                destinationFile = destFile,
                expectedSizeBytes = payload.size.toLong(),
            ),
        )

        assertTrue("Expected Success, got $res", res is DownloadResult.Success)
        assertEquals(1, sleptMs.size)
        assertEquals(1000L, sleptMs.single())
        assertEquals(payload.size.toLong(), destFile.length())
    }

    @Test
    fun genericRegistryAdapter_validatesSchemaAndParsesCatalog() = runTest {
        val sha = "f".repeat(64)
        val fileUrl = server.url("/models/tiny.gguf").toString()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "schemaVersion": 1,
                      "registryName": "Test Registry",
                      "models": [
                        {
                          "repoId": "lab/tiny-1b",
                          "displayName": "Tiny 1B",
                          "publisher": "lab",
                          "revision": "rev-2026-12",
                          "architecture": "llama",
                          "format": "gguf",
                          "license": "mit",
                          "files": [
                            {
                              "relativePath": "tiny.gguf",
                              "downloadUrl": "$fileUrl",
                              "sizeBytes": 4096,
                              "sha256": "$sha"
                            }
                          ]
                        }
                      ]
                    }
                    """.trimIndent(),
                ),
        )

        val adapter = GenericCompatibleRepositoryAdapter(
            repositoryId = "custom-reg",
            displayName = "Test Registry",
            indexUrl = server.url("/index.json").toString(),
            rateLimitTracker = RateLimitTracker(minIntervalMs = 0L),
            allowLoopbackHttpForTests = true,
        )

        val res = adapter.search(DiscoveryQuery(query = "tiny"))
        assertTrue("Expected Success, got $res", res is DiscoveryResult.Success)
        val model = (res as DiscoveryResult.Success).value.models.single()
        assertEquals("rev-2026-12", model.pinnedRevision)
        assertTrue(model.revisionPinned)
        assertEquals(sha, model.files.single().sha256)
        assertNotNull(model.files.single().downloadUrl)
    }
}
