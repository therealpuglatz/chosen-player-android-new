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
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.chosenplayer.tv.player.ScreenRate
import com.chosenplayer.tv.ui.ChosenPlayerAppRoot
import com.chosenplayer.tv.ui.components.ScaledTexts
import com.chosenplayer.tv.ui.theme.ChosenPlayerTheme
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val viewModel: AppViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Fix #7: Prevent Android TV screensaver/sleep at all times while Chosen Player is active
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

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

    /** The buttons that were programmed in the settings, on every screen. */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean = viewModel.onRemoteButton(event) || super.dispatchKeyEvent(event)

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
        viewModel.onAppVisible()
    }

    // Not called while the small picture-in-picture window is showing, only when nothing is visible any more
    override fun onStop() {
        super.onStop()
        viewModel.onAppHidden()
    }
}
