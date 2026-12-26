package com.soham.skydive.app

import android.Manifest
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.soham.skydive.overlay.FloatingOrbService
import com.soham.skydive.overlay.OrbStateBridge
import com.soham.skydive.overlay.OverlayPermissionHelper
import com.soham.skydive.ui.SkydiveAppShell
import com.soham.skydive.voice.AndroidOnDeviceVoiceProvider
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch

/**
 * Edge-to-edge single-activity host for SKYDIVE MOBILE (V2).
 *
 * Owns Activity-scoped launchers (SAF document picker, overlay settings intent, share sheet,
 * explicit `RECORD_AUDIO` runtime permission), the privacy-first [AndroidOnDeviceVoiceProvider],
 * and renders [SkydiveAppShell] driven by [SkydiveViewModel].
 */
class MainActivity : ComponentActivity() {

    private val appContainer: SkydiveAppContainer
        get() = (application as SkydiveApplication).container

    private val viewModel: SkydiveViewModel by viewModels {
        SkydiveViewModel.Factory(appContainer)
    }

    private var voiceProvider: AndroidOnDeviceVoiceProvider? = null
    private var startVoiceAfterPermission: Boolean = false

    private val openGgufDocumentLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            viewModel.handleSafUriSelected(uri)
        }
    }

    private val requestMicPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        viewModel.refreshVoiceAndTokenStatus()
        if (granted && startVoiceAfterPermission) {
            startVoiceAfterPermission = false
            voiceProvider?.startListening()
        } else {
            startVoiceAfterPermission = false
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val provider = AndroidOnDeviceVoiceProvider(
            context = this,
            onFinalTranscript = { transcript ->
                runOnUiThread { viewModel.onVoiceTranscriptReady(transcript) }
            },
            onRmsChanged = { rms ->
                OrbStateBridge.updateRmsLevel(rms)
            },
        )
        voiceProvider = provider

        lifecycleScope.launch {
            provider.snapshot.collect { snap ->
                viewModel.onVoiceSnapshot(snap)
            }
        }

        // Forward "Stop active command" triggered from the floating orb's compact menu.
        lifecycleScope.launch {
            OrbStateBridge.stopCommandCounter.drop(1).collect {
                viewModel.onStopSession()
            }
        }

        setContent {
            val uiState by viewModel.uiState.collectAsStateWithLifecycle()

            LaunchedEffect(viewModel) {
                viewModel.hostEvents.collect { event ->
                    when (event) {
                        SkydiveHostEvent.LaunchSafDocumentPicker -> {
                            // Use */* so Android SAF shows .gguf files even when providers lack a custom MIME type;
                            // LocalSafRepositoryAdapter strictly enforces extension and GGUF header checks.
                            openGgufDocumentLauncher.launch(arrayOf("*/*"))
                        }

                        SkydiveHostEvent.LaunchOverlaySettings -> {
                            OverlayPermissionHelper.launchOverlaySettings(this@MainActivity)
                        }

                        SkydiveHostEvent.RequestMicPermission -> {
                            startVoiceAfterPermission = true
                            requestMicPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        }

                        SkydiveHostEvent.StartVoiceListening -> {
                            if (voiceProvider?.hasMicPermission() == true) {
                                voiceProvider?.startListening()
                            } else {
                                startVoiceAfterPermission = true
                                requestMicPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                            }
                        }

                        SkydiveHostEvent.StopVoiceListening -> {
                            voiceProvider?.cancel()
                        }

                        is SkydiveHostEvent.SetOrbServiceRunning -> {
                            if (event.enabled) {
                                FloatingOrbService.start(this@MainActivity)
                            } else {
                                FloatingOrbService.stop(this@MainActivity)
                            }
                        }

                        is SkydiveHostEvent.SharePlainText -> {
                            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                                type = "application/json"
                                putExtra(Intent.EXTRA_SUBJECT, event.title)
                                putExtra(Intent.EXTRA_TEXT, event.text)
                            }
                            val chooser = Intent.createChooser(sendIntent, event.title)
                            runCatching { startActivity(chooser) }
                        }
                    }
                }
            }

            SkydiveAppShell(
                uiState = uiState,
                actions = viewModel,
                modelHubActions = viewModel,
                onRequestImportGguf = viewModel::onImportGgufSaf,
            )
        }

        handleOrbLaunchIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleOrbLaunchIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        viewModel.refreshOverlayPermissionStatus()
        viewModel.refreshVoiceAndTokenStatus()
    }

    override fun onDestroy() {
        voiceProvider?.release()
        voiceProvider = null
        super.onDestroy()
    }

    private fun handleOrbLaunchIntent(intent: Intent?) {
        if (intent?.action == FloatingOrbService.ACTION_HOST_START_VOICE) {
            intent.action = null
            window.decorView.post {
                viewModel.onStartVoiceCommand()
            }
        }
    }
}
