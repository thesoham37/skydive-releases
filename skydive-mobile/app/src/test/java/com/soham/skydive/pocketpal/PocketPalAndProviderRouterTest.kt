package com.soham.skydive.pocketpal

import com.soham.skydive.provider.CapabilityConfidence
import com.soham.skydive.provider.CapabilityState
import com.soham.skydive.provider.InferenceProvider
import com.soham.skydive.provider.ProviderCapabilities
import com.soham.skydive.provider.ProviderHealth
import com.soham.skydive.provider.ProviderHealthStatus
import com.soham.skydive.provider.ProviderId
import com.soham.skydive.provider.ProviderInferenceRequest
import com.soham.skydive.provider.ProviderRouter
import com.soham.skydive.provider.ProviderSelection
import com.soham.skydive.provider.ProviderStreamEvent
import com.soham.skydive.provider.RequiredModality
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PocketPalAndProviderRouterTest {

    @Test
    fun pocketPalConfig_restrictsExternalHostsByDefaultAndValidatesPorts() {
        assertTrue(PocketPalConfig("127.0.0.1", 8080).validate().isSuccess)
        assertTrue(PocketPalConfig("localhost", 8080).validate().isSuccess)
        assertTrue(PocketPalConfig("192.168.1.50", 8080, allowCustomLanHost = false).validate().isFailure)
        assertTrue(PocketPalConfig("192.168.1.50", 8080, allowCustomLanHost = true).validate().isSuccess)
        assertTrue(PocketPalConfig("127.0.0.1", 80).validate().isFailure)
        assertTrue(PocketPalConfig("http://127.0.0.1", 8080).validate().isFailure)
    }

    @Test
    fun capabilityRegistry_marksTextVerifiedAndVisionAudioToolsExplicitlyUnsupported() {
        val registry = PocketPalCapabilityRegistry()
        val caps = registry.evaluateModel(PocketPalModelInfo("LiquidAI/LFM2-VL-450M-GGUF"))

        assertTrue(caps.textGeneration.supported)
        assertEquals(CapabilityConfidence.VERIFIED, caps.textGeneration.confidence)
        assertTrue(caps.streaming.supported)
        assertTrue(caps.structuredOutput.supported)
        assertEquals(2048, caps.maxOutputTokens)

        // Honest wire verification: PocketPal Local API Server v1.25.1 rejects image/audio/tools with HTTP 400!
        assertFalse(caps.imageUnderstanding.supported)
        assertEquals(CapabilityConfidence.UNSUPPORTED, caps.imageUnderstanding.confidence)
        assertTrue(caps.isModelNameVisionHint)
        assertFalse(caps.audioInput.supported)
        assertFalse(caps.toolCallCompatible.supported)
    }

    @Test
    fun chatRequest_clampsMaxTokensToPocketPalServerCap() {
        val req = PocketPalChatRequest(
            requestId = "r1",
            messages = listOf(PocketPalChatMessage("user", "hi")),
            maxTokens = 8192,
        )
        assertEquals(PocketPalConstants.SERVER_MAX_TOKENS_CAP, req.effectiveMaxTokens)
    }

    @Test
    fun providerRouter_prefersPrimaryPocketPalAndFailsOverToBackupForTextOnly() = runTest {
        val primary = FakeProvider(ProviderId.POCKETPAL, true, ProviderHealthStatus.READY, textOnlyCaps("pp-model"))
        val backup = FakeProvider(ProviderId.NATIVE_LLAMA, false, ProviderHealthStatus.READY, textOnlyCaps("native-model"))
        val router = ProviderRouter(primary, backup)

        val selected = router.selectProvider(RequiredModality.TEXT)
        assertTrue(selected is ProviderSelection.Selected)
        assertEquals(ProviderId.POCKETPAL, (selected as ProviderSelection.Selected).provider.providerId)
        assertFalse(selected.isFallback)

        // Disconnect primary -> controlled failover to backup
        primary.healthFlow.value = ProviderHealth(ProviderHealthStatus.DISCONNECTED, detail = "offline")
        val fallback = router.selectProvider(RequiredModality.TEXT)
        assertTrue(fallback is ProviderSelection.Selected)
        assertEquals(ProviderId.NATIVE_LLAMA, (fallback as ProviderSelection.Selected).provider.providerId)
        assertTrue(fallback.isFallback)
    }

    @Test
    fun providerRouter_neverSilentlyDowngradesVisionToTextOnlyProvider() = runTest {
        val primary = FakeProvider(ProviderId.POCKETPAL, true, ProviderHealthStatus.READY, textOnlyCaps("pp-text"))
        val backup = FakeProvider(ProviderId.NATIVE_LLAMA, false, ProviderHealthStatus.READY, textOnlyCaps("native-text"))
        val router = ProviderRouter(primary, backup)

        val result = router.selectProvider(RequiredModality.IMAGE_VISION)
        assertTrue(result is ProviderSelection.Unavailable)
        assertEquals(RequiredModality.IMAGE_VISION, (result as ProviderSelection.Unavailable).missingCapability)
    }

    private fun textOnlyCaps(id: String) = ProviderCapabilities(
        modelId = id,
        textGeneration = CapabilityState(true, CapabilityConfidence.VERIFIED),
        imageUnderstanding = CapabilityState(false, CapabilityConfidence.UNSUPPORTED),
        visionLanguage = CapabilityState(false, CapabilityConfidence.UNSUPPORTED),
        audioInput = CapabilityState(false, CapabilityConfidence.UNSUPPORTED),
        audioOutput = CapabilityState(false, CapabilityConfidence.UNSUPPORTED),
        streaming = CapabilityState(true, CapabilityConfidence.VERIFIED),
        structuredOutput = CapabilityState(true, CapabilityConfidence.VERIFIED),
        toolCallCompatible = CapabilityState(false, CapabilityConfidence.UNSUPPORTED),
        thinkingControl = CapabilityState(true, CapabilityConfidence.VERIFIED),
    )

    private class FakeProvider(
        override val providerId: ProviderId,
        override val isPrimary: Boolean,
        status: ProviderHealthStatus,
        caps: ProviderCapabilities,
    ) : InferenceProvider {
        override val displayName: String = providerId.displayName
        val healthFlow = MutableStateFlow(ProviderHealth(status, modelId = caps.modelId))
        override val health: StateFlow<ProviderHealth> = healthFlow
        override val capabilities: StateFlow<ProviderCapabilities> = MutableStateFlow(caps)
        override suspend fun refreshHealth(): ProviderHealth = healthFlow.value
        override fun stream(request: ProviderInferenceRequest): Flow<ProviderStreamEvent> = flowOf()
        override fun cancel(requestId: String) = Unit
    }
}
