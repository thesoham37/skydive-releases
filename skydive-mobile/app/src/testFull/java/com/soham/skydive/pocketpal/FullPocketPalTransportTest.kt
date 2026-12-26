package com.soham.skydive.pocketpal

import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class FullPocketPalTransportTest {

    private lateinit var server: MockWebServer
    private lateinit var transport: FullPocketPalTransport
    private lateinit var config: PocketPalConfig

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        transport = FullPocketPalTransport()
        config = PocketPalConfig(host = "127.0.0.1", port = server.port)
    }

    @After
    fun tearDown() {
        transport.shutdown()
        server.shutdown()
    }

    @Test
    fun fetchModels_parsesLoadedModelAndSendsNoOriginHeader() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"object":"list","data":[{"id":"qwen2.5-1.5b-q4_k_m.gguf","object":"model","created":1700000000,"owned_by":"pocketpal"}]}"""),
        )

        val result = transport.fetchModels(config, apiKey = "secret-key-123")
        assertNull(result.error)
        assertEquals(1, result.models.size)
        assertEquals("qwen2.5-1.5b-q4_k_m.gguf", result.models[0].id)

        val recorded = server.takeRequest()
        assertEquals("/v1/models", recorded.path)
        assertEquals("Bearer secret-key-123", recorded.getHeader("Authorization"))
        assertNull("Native client must never send Origin header (403 web_apps_off)", recorded.getHeader("Origin"))
    }

    @Test
    fun fetchModels_maps503NoModelAnd401UnauthorizedAccurately() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(503)
                .setBody("""{"error":{"message":"No model loaded","type":"server_error","code":"no_model"}}"""),
        )
        val noModel = transport.fetchModels(config, apiKey = null)
        assertTrue(noModel.error is PocketPalError.NoModelLoaded)

        server.enqueue(
            MockResponse()
                .setResponseCode(401)
                .setBody("""{"error":{"message":"Missing or wrong API key","type":"authentication_error","code":"invalid_api_key"}}"""),
        )
        val unauth = transport.fetchModels(config, apiKey = "wrong")
        assertTrue(unauth.error is PocketPalError.Unauthorized)
    }

    @Test
    fun streamChatCompletion_parsesSseReasoningContentAndUsage() = runTest {
        val sse = buildString {
            appendLine("""data: {"id":"c1","object":"chat.completion.chunk","choices":[{"index":0,"delta":{"reasoning_content":"hmm "},"finish_reason":null}]}""")
            appendLine()
            appendLine("""data: {"id":"c1","object":"chat.completion.chunk","choices":[{"index":0,"delta":{"content":"Hello "},"finish_reason":null}]}""")
            appendLine()
            appendLine("""data: {"id":"c1","object":"chat.completion.chunk","choices":[{"index":0,"delta":{"content":"SKYDIVE"},"finish_reason":null}]}""")
            appendLine()
            appendLine("""data: {"id":"c1","object":"chat.completion.chunk","choices":[{"index":0,"delta":{},"finish_reason":"stop"}],"usage":{"prompt_tokens":12,"completion_tokens":4,"total_tokens":16}}""")
            appendLine()
            appendLine("data: [DONE]")
            appendLine()
        }
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "text/event-stream")
                .setBody(sse),
        )

        val events = transport.streamChatCompletion(
            config = config,
            apiKey = null,
            request = PocketPalChatRequest(
                requestId = "req-1",
                messages = listOf(PocketPalChatMessage("user", "say hi")),
                maxTokens = 4096, // must clamp to 2048!
                enableThinking = true,
            ),
        ).toList()

        val reasoning = events.filterIsInstance<PocketPalStreamEvent.ReasoningDelta>().joinToString("") { it.text }
        val content = events.filterIsInstance<PocketPalStreamEvent.ContentDelta>().joinToString("") { it.text }
        val usage = events.filterIsInstance<PocketPalStreamEvent.Usage>().single()
        val done = events.filterIsInstance<PocketPalStreamEvent.Done>().single()

        assertEquals("hmm ", reasoning)
        assertEquals("Hello SKYDIVE", content)
        assertEquals(16, usage.totalTokens)
        assertEquals("stop", done.finishReason)

        val reqBody = server.takeRequest().body.readUtf8()
        assertTrue(reqBody.contains("\"max_tokens\":2048"))
        assertTrue(reqBody.contains("\"enable_thinking\":true"))
        assertTrue(!reqBody.contains("\"tools\""))
    }
}
