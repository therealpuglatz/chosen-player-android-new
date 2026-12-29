package com.chosenplayer.tv

import android.app.PictureInPictureParams
import android.os.Build
import android.os.Bundle
import android.util.Rational
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.chosenplayer.tv.backup.BackupTransferServer
import com.chosenplayer.tv.model.AppSettings
import com.chosenplayer.tv.model.RuntimeServerState
import com.chosenplayer.tv.pairing.PhonePairingServer
import com.chosenplayer.tv.player.FaultLog
import com.chosenplayer.tv.player.ScreenRate
import com.chosenplayer.tv.storage.AppStorage
import com.chosenplayer.tv.ui.ChosenPlayerAppRoot
import com.chosenplayer.tv.ui.ClosedScreen
import com.chosenplayer.tv.ui.components.ScaledTexts
import com.chosenplayer.tv.ui.theme.ChosenPlayerTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    private val viewModel: AppViewModel by viewModels()
    private var isAppOpen = false
    private var reportServer: BackupTransferServer? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Fix #7: Prevent Android TV screensaver/sleep at all times while Chosen Player is active
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val closing = LastClosing.reason
        if (closing != null) tellWhyItClosed(closing) else openApp()
    }

    /** Nothing here may touch [viewModel]: creating it connects the server and opens the last channel. */
    private fun tellWhyItClosed(reason: String) {
        val storage = AppStorage(applicationContext)
        val settings = runCatching { storage.loadSettings() }.getOrDefault(AppSettings())
        val lang = if (settings.languageChosenByUser) settings.language else "en"
        var report by mutableStateOf<FaultReport?>(null)
        lifecycleScope.launch {
            val text = withContext(Dispatchers.Default) {
                val servers = runCatching { storage.loadServers() }.getOrDefault(emptyList())
                runCatching { hideInReport(servers) }
                faultReportText(applicationContext, settings, servers.map { RuntimeServerState(profile = it) })
            }
            val server = BackupTransferServer(lang, null, text) { false }
            val ip = PhonePairingServer.detectLanIpAddress()
            val url = if (ip.startsWith("127.")) "" else runCatching { server.start(ip) }.getOrDefault("")
            if (url.isNotEmpty()) reportServer = server
            // Already gone on
            if (isAppOpen || isDestroyed) closeReport()
            report = FaultReport(url, FaultLog.aboutClosing(16, LastClosing.isFault))
        }
        setContent {
            CompositionLocalProvider(LocalLayoutDirection provides if (lang == "he") LayoutDirection.Rtl else LayoutDirection.Ltr) {
                ChosenPlayerTheme(themeId = settings.themeId) {
                    ClosedScreen(reason, report, lang) { mode ->
                        if (!isAppOpen) {
                            closeReport()
                            LastClosing.goOn(applicationContext, mode)
                            openApp()
                        }
                    }
                }
            }
        }
    }

    private fun closeReport() {
        runCatching { reportServer?.stop() }
        reportServer = null
    }

    override fun onDestroy() {
        closeReport()
        super.onDestroy()
    }

    private fun openApp() {
        isAppOpen = true
        viewModel.onRequestPip = { enterPipIfSupported() }
        followFrameRate()
        setContent {
            val state by viewModel.ui.collectAsState()
            val layoutDir = if (state.language == "he") LayoutDirection.Rtl else LayoutDirection.Ltr

            BackHandler(enabled = true) { viewModel.onBack() }

            CompositionLocalProvider(LocalLayoutDirection provides layoutDir) {
                ChosenPlayerTheme(themeId = state.themeId) {
                    ScaledTexts(if (state.appSettings.largeText) 1.15f else 1f) {
                        ChosenPlayerAppRoot(
                            vm = viewModel,
                            onConfirmExit = { finish() }
                        )
                    }
                }
            }
        }
    }

    /**
     * The buttons that were programmed in the settings, on every screen. A button that fails does nothing:
     * an arrow to a place that is just disappearing must not close the app.
     */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean = try {
        isAppOpen && viewModel.onRemoteButton(event) || super.dispatchKeyEvent(event)
    } catch (e: RuntimeException) {
        if (failsLoudly) throw e
        FaultLog.add("button ${event.keyCode} failed: " + e.stackTraceToString().lines().take(14).joinToString("\n"))
        FaultLog.save()
        true
    }

    /** The mode is chosen in full screen, kept while anything plays, and given back when playback ends. */
    private fun followFrameRate() {
        val screen = ScreenRate(this)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                combine(viewModel.player.frameRate, viewModel.ui) { rate, ui ->
                    when {
                        !ui.appSettings.enableAfr || ui.nowPlaying == null -> null
                        ui.isFullscreen -> rate
                        else -> 0f
                    }
                }.distinctUntilChanged().collectLatest { rate ->
                    if (rate == null) screen.release()
                    else if (rate > 0f) screen.modeFor(rate)?.let { mode ->
                        viewModel.announceScreenChange(rate)
                        viewModel.player.onScreenChange()
                        screen.use(mode)
                    }
                }
            }
        }
    }

    private fun enterPipIfSupported() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            runCatching {
                val params = PictureInPictureParams.Builder()
                    .setAspectRatio(Rational(16, 9))
                    .build()
                enterPictureInPictureMode(params)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        if (isAppOpen) viewModel.onAppVisible() else LastClosing.onScreen(applicationContext, isSeen = true)
    }

    // Not called while the small picture-in-picture window is showing, only when nothing is visible any more
    override fun onStop() {
        super.onStop()
        if (isAppOpen) viewModel.onAppHidden() else LastClosing.onScreen(applicationContext, isSeen = false)
    }

    internal companion object {
        /** For the tests, which have to see such a fault. */
        @Volatile var failsLoudly = false
    }
}
