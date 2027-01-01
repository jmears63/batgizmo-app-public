/*
 * Copyright (c) 2025-2026 John Mears
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in all
 * copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
 * SOFTWARE.
 */

package org.batgizmo.app.ui

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.net.Uri
import android.os.SystemClock
import android.view.WindowManager
import android.webkit.WebView
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.ManagedActivityResultLauncher
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccessTime
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.ScreenLockRotation
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.WbTwilight
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.BottomAppBar
import androidx.compose.material3.BottomAppBarDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.adaptive.currentWindowAdaptiveInfo
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.window.core.layout.WindowHeightSizeClass
import androidx.window.core.layout.WindowSizeClass
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import org.batgizmo.app.DocumentHelper
import org.batgizmo.app.FileWriter
import org.batgizmo.app.FileWriter.TriggerType
import org.batgizmo.app.HORange
import org.batgizmo.app.OpenWavFileResult
import org.batgizmo.app.Settings
import org.batgizmo.app.SunriseSunset
import org.batgizmo.app.UIModel
import org.batgizmo.app.diagnosticLogger
import org.batgizmo.app.pipeline.LiveAudioStartResult
import org.batgizmo.app.ui.TopLevelUI.AppMode
import timber.log.Timber
import uk.org.gimell.batgimzoapp.BuildConfig
import uk.org.gimell.batgimzoapp.R
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.floor
import kotlin.time.Duration.Companion.milliseconds

private typealias LiveMode = LiveSessionController.LiveMode

class SpectrogramUI(
    private val model: UIModel
) {
    val localShowGrid = compositionLocalOf<Boolean> { true }
    val localShowHeterodyneReferenceLine = compositionLocalOf<Boolean> { true }
    val localOverlayTextMode = compositionLocalOf<Int> {
        Settings.OverlayTextModeOptions.BASIC.value
    }
    val localAutoId = compositionLocalOf<Boolean> { false }

    /**
     * True when the detector behind auto trigger [mode] can run: the classifier
     * trigger needs Auto Id on, and the smart trigger needs a sample rate that
     * GenericBatNet accepts.
     */
    private fun triggerDetectorReady(
        mode: Int,
        autoIdEnabled: Boolean,
        sampleRateHz: Int?,
    ): Boolean = when (mode) {
        Settings.AutoTriggerModeOptions.CLASSIFIER.value -> autoIdEnabled
        Settings.AutoTriggerModeOptions.SMART.value ->
            sampleRateHz != null && Settings.isSmartSampleRateApplicable(sampleRateHz)
        else -> true
    }

    /**
     * True when auto trigger [mode] is the smart trigger and it cannot run at
     * [sampleRateHz] (or at all). The trigger button stays enabled then, and
     * pressing it explains the problem instead of arming.
     */
    private fun smartTriggerUnavailable(mode: Int, sampleRateHz: Int?): Boolean =
        mode == Settings.AutoTriggerModeOptions.SMART.value &&
            sampleRateHz != null && !Settings.isSmartSampleRateApplicable(sampleRateHz)

    /** Why the smart trigger cannot be armed, and what to do about it. */
    private fun smartTriggerUnavailableMessage(): String {
        val problem = Settings.smartMinSampleRateKhz()
            ?.let { "The sampling rate is too low for the smart trigger (minimum $it kHz)." }
            // GenericBatNet failed to compile at startup.
            ?: "The smart trigger is unavailable because its model could not be loaded."
        return "$problem Select a different trigger method in Settings/Recording."
    }

    /**
     * If triggered recording is armed but its detector is not ready (see
     * [triggerDetectorReady]), uncheck the button and stop the writer.
     * Returns true when it disarmed.
     */
    private fun disarmTriggeredRecordingIfNotReady(detectorReady: Boolean): Boolean {
        if (detectorReady || !buttonState.triggeredRecordingChecked.value)
            return false
        buttonState.triggeredRecordingChecked.value = false
        model.fileWriter?.configureTrigger(
            FileWriter.TriggerConfig(triggerType = TriggerType.OFF)
        )
        return true
    }

    /**
     * Possible UI states relating to audio mode.
     * Note that these are just UI states, not underlying audio processing.
     */
    private enum class AudioMode(val value: Int) {
        OFF(0),
        CONNECTING(1),
        ON(2)
    }

    // Represent the state of buttons in the UI:
    data class ButtonState(
        val acquisitionChecked: MutableState<Boolean> = mutableStateOf(false),
        val acquisitionEnabled: MutableState<Boolean> = mutableStateOf(false),
        val manualRecordingChecked: MutableState<Boolean> = mutableStateOf(false),
        val manualRecordingEnabled: MutableState<Boolean> = mutableStateOf(false),
        val triggeredRecordingChecked: MutableState<Boolean> = mutableStateOf(false),
        val triggeredRecordingEnabled: MutableState<Boolean> = mutableStateOf(false),
        val audioChecked: MutableState<Boolean> = mutableStateOf(false),
        val audioEnabled: MutableState<Boolean> = mutableStateOf(false),
        val slidersButtonChecked: MutableState<Boolean> = mutableStateOf(false),
        val slidersButtonEnabled: MutableState<Boolean> = mutableStateOf(true),
        val showMetadataEnabled: MutableState<Boolean> = mutableStateOf(false),
        val closeFileEnabled: MutableState<Boolean> = mutableStateOf(false),
        val previousFileEnabled: MutableState<Boolean> = mutableStateOf(false),
        val nextFileEnabled: MutableState<Boolean> = mutableStateOf(false),
        val screenOrientationLocked: MutableState<Boolean> = mutableStateOf(false),
        val screenOrientationEnabled: MutableState<Boolean> = mutableStateOf(true)
    ) {
        fun reset() {
            acquisitionChecked.value = false
            acquisitionEnabled.value = false
            manualRecordingChecked.value = false
            manualRecordingEnabled.value = false
            triggeredRecordingChecked.value = false
            triggeredRecordingEnabled.value = false
            audioChecked.value = false
            audioEnabled.value = false
            slidersButtonChecked.value = false
            slidersButtonEnabled.value = true
            showMetadataEnabled.value = false
            closeFileEnabled.value = false
            previousFileEnabled.value = false
            nextFileEnabled.value = false
        }
    }

    /*
         Define state needed by this class that will be stored by the model for persistence.
         We have to do this for state that is needed outside the Compose context.
     */
    data class UIState(
        val fileIsOpen: MutableState<Boolean> = mutableStateOf(false),
        val title: MutableState<String?> = mutableStateOf(null),
        val menuExpanded: MutableState<Boolean> = mutableStateOf(false),
        val showMetadata: MutableState<Boolean> = mutableStateOf(false),
        val showErrorDialog: MutableState<Boolean> = mutableStateOf(false),
        val showInternalMicFallbackDialog: MutableState<Boolean> = mutableStateOf(false),
        val resetUIOnErrorDialogDismissed: MutableState<Boolean> = mutableStateOf(false),
        val errorMessage: MutableState<String> = mutableStateOf(""),
        val showHighRateMicOffer: MutableState<Boolean> = mutableStateOf(false),
        val highRateMicOfferProduct: MutableState<String?> = mutableStateOf(null),
        val highRateMicOfferRateHz: MutableState<Int?> = mutableStateOf(null),
        val processingFlag: MutableState<Boolean> = mutableStateOf(false),
        val pagingState: MutableState<PagingController?> = mutableStateOf(null),
        val pagingEnabled: MutableState<Boolean> = mutableStateOf(false),
        val rawPageRange: MutableState<HORange?> = mutableStateOf(null),
        val pageLeftEnabled: MutableState<Boolean> = mutableStateOf(false),
        val pageRightEnabled: MutableState<Boolean> = mutableStateOf(false),
        val liveMode: MutableIntState = mutableIntStateOf(LiveMode.OFF.value),
        val audioMode: MutableIntState = mutableIntStateOf(AudioMode.OFF.value),
        val showAudioConfig: MutableState<Boolean> = mutableStateOf(false),
        val showAudioFeedbackWarning: MutableState<Boolean> = mutableStateOf(false),
        val showMlOverloadWarning: MutableState<Boolean> = mutableStateOf(false),
        val showReleaseNotes: MutableState<Boolean> = mutableStateOf(false),
        val audioSettingsAlreadyShown: MutableState<Boolean> = mutableStateOf(false),
        val heterodyneRef1kHz: MutableState<Int?> = mutableStateOf(null),
        val heterodyneRef2kHz: MutableState<Int?> = mutableStateOf(null),
        val samplingRateHz: MutableState<Int?> = mutableStateOf(null),
        val dataPresent: MutableState<Boolean> = mutableStateOf(false),
        /** Bumped when auto-het axis highlight inputs change. */
        val autoHetAxisHighlightKey: MutableIntState = mutableIntStateOf(0),
        val autoTriggerMode: MutableIntState =
            mutableIntStateOf(Settings.AutoTriggerModeOptions.ENERGY.value),
    ) {
        fun isAudioPlaybackOn(): Boolean = audioMode.intValue == AudioMode.ON.value

        fun reset() {
            fileIsOpen.value = false
            title.value = null
            menuExpanded.value = false
            showMetadata.value = false
            showErrorDialog.value = false
            showInternalMicFallbackDialog.value = false
            resetUIOnErrorDialogDismissed.value = false
            errorMessage.value = ""
            showHighRateMicOffer.value = false
            highRateMicOfferProduct.value = null
            highRateMicOfferRateHz.value = null
            processingFlag.value = false
            pagingState.value = null
            pagingEnabled.value = false
            rawPageRange.value = null
            pageLeftEnabled.value = false
            pageRightEnabled.value = false
            liveMode.intValue = LiveMode.OFF.value
            audioMode.intValue = AudioMode.OFF.value
            showAudioConfig.value = false
            showAudioFeedbackWarning.value = false
            showMlOverloadWarning.value = false
            showReleaseNotes.value = false
            // Keep audioSettingsAlreadyShown across file open / mode reset so a short
            // press can reuse last settings; long-press still opens the modal. Cleared
            // separately on USB stream errors (new mic may need ref sanity checks).
            heterodyneRef1kHz.value = null
            heterodyneRef2kHz.value = null
        }
    }

    private var uiState: UIState = model.spectrogramUIState
    private var buttonState: ButtonState = model.spectrogramButtonState

    /** Record dot colour for manual recording (triggered uses the same dot with a bat overlay). */
    private val manualRecordDotColour = Color(0xFFE53935)

    /** Button bar colour flashed when a live ML queue drops a request. */
    private val mlDropFlashColour = Color(0xFF8A5A00)
    private val mlDropFlashHoldMs = 150L
    private val mlDropFlashFadeMs = 500

    /** ML queue drops in this period after acquisition starts are startup transients. */
    private val mlOverloadGracePeriodMs = 10_000L

    /** [base] blended towards [mlDropFlashColour] by [fraction] (0 = base, 1 = full flash). */
    private fun mlDropFlashBlend(base: Color, fraction: Float): Color =
        lerp(base, mlDropFlashColour, fraction)

    /**
     * Flash intensity (1 at a drop, fading to 0) driven by [UIModel.mlQueueDropFlow].
     * Returned as State so only the composables that read it recompose per frame.
     */
    @Composable
    private fun rememberMlDropFlashFraction(): State<Float> {
        val fraction = remember { Animatable(0f) }
        LaunchedEffect(Unit) {
            model.mlQueueDropFlow.collectLatest {
                fraction.snapTo(1f)
                delay(mlDropFlashHoldMs)
                fraction.animateTo(0f, tween(mlDropFlashFadeMs))
            }
        }
        return fraction.asState()
    }

    private val spectrogramGraph = SpectrogramGraph(model, uiState.rawPageRange)
    private val amplitudeGraph = AmplitudeGraph(model, uiState.rawPageRange)
    private val sliders = Sliders()
    private val heterodyneCursors = HeterodyneCursors(model,
        uiState.heterodyneRef1kHz, uiState.heterodyneRef2kHz)

    private val audioConfig = AudioConfig()

    private val liveSession by lazy {
        LiveSessionController(
            model = model,
            uiState = uiState,
            buttonState = buttonState,
            stopAudioAndResetUi = ::stopAudioAndResetUi,
            onAudioPlaybackModeReselectionRequired = ::onAudioPlaybackModeReselectionRequired,
            startAudioNow = ::startAudioNow,
            audioModeOff = AudioMode.OFF.value,
            audioModeConnecting = AudioMode.CONNECTING.value,
        )
    }

    init {
        // Set the initial state:
        spectrogramGraph.reset()
        amplitudeGraph.reset()
    }

    /**
     * Define the main spectrogram UI.
     */
    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    fun Compose(
        viewModel: UIModel,
        amplitudePaneVisibility: Int,
        leftHandedMode: Boolean,
        settingsVisible: MutableState<Boolean>,
        orientation: MutableIntState,
        appMode: MutableIntState,
        onExitApp: () -> Unit
    ) {
       Timber.d("SpectrogramUI.Compose called")

        val context = LocalContext.current

        val recordAudioPermissionLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.RequestPermission()
        ) { granted ->
            liveSession.onRecordAudioPermissionResult(granted)
        }

        liveSession.attachOpenLiveWithPermissions { liveInputSourceOverride ->
            liveSession.ensureRecordAudioAndOpenLive(
                context,
                recordAudioPermissionLauncher,
                liveInputSourceOverride
            )
        }

        val documentPickerLauncher = DocumentHelper.composeDocumentPickerLauncher(
            model.documentHelper,
            onSelection = { uriData: DocumentHelper.UriData ->
                model.resetUIMode(AppMode.VIEWER, uriData)
            }
        )

        // Collect file metadata from a file that has just been opened:
        LaunchedEffect(Unit) {
            // Main UI thread. The following suspends waiting for file open events.
            viewModel.fileOpenedFlow.collectLatest { result ->
                onViewingFileOpened(result, appMode)
            }
        }

        // Response to a live connect result:
        LaunchedEffect(Unit) {
            // Main UI thread. The following suspends waiting for live data open events.
            viewModel.liveConnectFlow.collectLatest { result ->
                liveSession.onLiveConnected(result, appMode)
            }
        }

        // Response to a USB error:
        LaunchedEffect(Unit) {
            // Main UI thread. The following suspends waiting for live data open events.
            viewModel.usbErrorFlow.collectLatest { result ->
                liveSession.onUsbError(result)
            }
        }

        // Response to audio start result:
        LaunchedEffect(Unit) {
            // Main UI thread. The following suspends waiting for live data open events.
            viewModel.liveAudioStartFlow.collectLatest { result ->
                onLiveAudioStarted(result, appMode)
            }
        }

        // Offer to enter live when a high-rate USB bat mic is detected at startup:
        LaunchedEffect(Unit) {
            model.highRateMicOffer.collectLatest { offer ->
                if (offer != null) {
                    uiState.highRateMicOfferProduct.value = offer.productName
                    uiState.highRateMicOfferRateHz.value = offer.sampleRateHz
                    uiState.showHighRateMicOffer.value = true
                }
            }
        }

        // Enable buttons depending on audio state:
        LaunchedEffect(uiState.audioMode.intValue) {
            buttonState.audioChecked.value = (
                    uiState.audioMode.intValue == AudioMode.CONNECTING.value
                    || uiState.audioMode.intValue == AudioMode.ON.value)
            uiState.autoHetAxisHighlightKey.intValue++
        }

        val connectedLiveInputSource by model.connectedLiveInputSourceFlow.collectAsState()

        /**
         * Handle the case when data streaming has started.
         */
        LaunchedEffect(
            appMode.intValue,
            uiState.liveMode.intValue,
            uiState.dataPresent.value,
            connectedLiveInputSource,
            model.settings.liveInputSource
        ) {
            liveSession.updateAudioButtonEnabled(appMode.intValue)
        }

        /**
         * Logic to enable/disable auto BnC.
         */
        LaunchedEffect(appMode.intValue, model.settings.autoBnCEnabledLive, model.settings.autoBnCEnabledViewer) {
            // This effect reliably re-runs on app mode changes (appMode is observable). Settings
            // changes are handled separately in onSettingsUpdate, because model.settings is a plain
            // var that Compose does not observe.

            // Set the value via the model - which exposes back to us as autoBnCRequiredFlow.
            model.setAutoBnCRequired(autoBnCRequired(appMode.intValue, model.settings))
        }

        /**
         * Prevent sleep when we are acquiring live data:
         */
        val activity: Activity = LocalActivity.current as Activity
        LaunchedEffect(uiState.liveMode.intValue, appMode.intValue) {
            val keepScreenOn = appMode.intValue == AppMode.LIVE.value && uiState.liveMode.intValue != LiveMode.OFF.value
            // Timber.d("keepScreenOn = $keepScreenOn")
            if (keepScreenOn)
                activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            else
                activity.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }

        /**
         * Prevent any change to the X visible range during live data update, to avoid
         * confusing UI behaviour:
         */
        LaunchedEffect(uiState.liveMode.intValue, appMode.intValue) {
            val clampX = uiState.liveMode.intValue == LiveMode.STREAMING.value &&
                appMode.intValue == AppMode.LIVE.value
            spectrogramGraph.setClampX(clampX)
            amplitudeGraph.setClampX(clampX)
        }

        /**
         * Propagate audio settings changes through the UI and model, when any of the arguments
         * change in value. Note that changes to settings values cam't trigger a launched effect.
         */
        LaunchedEffect(appMode.intValue, uiState.audioMode.intValue) {
            updateHeterodyneUIState()
        }

        /**
         * Notify the heterodyne frequencies to the native layer (manual modes only).
         */
        LaunchedEffect(
            uiState.heterodyneRef1kHz.value,
            uiState.heterodyneRef2kHz.value,
            uiState.samplingRateHz.value
        ) {
            val sampleRateHz = uiState.samplingRateHz.value ?: return@LaunchedEffect
            if (!model.settings.isHeterodynePlayback(sampleRateHz))
                return@LaunchedEffect
            uiState.heterodyneRef1kHz.value?.let { kHz1 ->
                model.setHeterodyne(kHz1, uiState.heterodyneRef2kHz.value)
            }
        }

        /**
         * Tracked heterodyne: keep the spectrogram cursor on the LO.
         * Auto uses the activity tracker; smart uses GenericBatNet FmaxE.
         */
        LaunchedEffect(Unit) {
            model.autoHeterodyneRefkHzFlow.collectLatest { refkHz ->
                val sampleRateHz = uiState.samplingRateHz.value ?: return@collectLatest
                if (!model.settings.isTrackedHeterodynePlayback(sampleRateHz))
                    return@collectLatest
                if (uiState.audioMode.intValue != AudioMode.ON.value)
                    return@collectLatest
                uiState.heterodyneRef1kHz.value = refkHz
                uiState.heterodyneRef2kHz.value = null
                model.spectrogramBitmapHolder.signalUpdate()
            }
        }

        /**
         * Logic to enable the sliders button asynchronously.
         */
        LaunchedEffect(uiState.dataPresent.value) {
            // Enable the sliders button in when data is present, in live or viewer mode:
            buttonState.slidersButtonEnabled.value = uiState.dataPresent.value
        }

        LaunchedEffect(Unit) {
            // Main UI thread. The following suspends waiting for file open events.
            viewModel.audioProgressFlow.collectLatest { position ->
                onAudioProgress(position)
            }
        }

        var logSizeChecked by rememberSaveable { mutableStateOf(false) }
        if (!logSizeChecked && diagnosticLogger.logFileIsLarge(context)) {
            uiState.errorMessage.value = "The diagnosticLogger log is large. Considered disabling and/or clearing diagnosticLogger in Settings"
            uiState.showErrorDialog.value = true
        }
        logSizeChecked = true

        val mlDropFlash = rememberMlDropFlashFraction()

        Scaffold(
            modifier = Modifier.fillMaxSize(),
            topBar = {
                if (orientation.intValue == Configuration.ORIENTATION_PORTRAIT) {
                    ComposeTopBar(
                        appMode,
                        documentPickerLauncher,
                        settingsVisible,
                        onExitApp
                    )
                }
            },

            bottomBar = {
                // Put the buttons at the bottom when in portrait mode:
                ComposeBottomBar(
                    orientation,
                    appMode,
                    uiState.liveMode,
                    mlDropFlash
                )
            }

        ) { innerPadding ->

            ComposeMiddle(
                context,
                orientation,
                appMode,
                innerPadding,
                viewModel,
                amplitudePaneVisibility,
                leftHandedMode,
                settingsVisible,
                uiState.liveMode,
                documentPickerLauncher,
                onExitApp,
                mlDropFlash
            )
        }
    }

    @Composable
    private fun ComposeMiddle(
        context: Context,
        orientation: MutableIntState,
        appMode: MutableIntState,
        innerPadding: PaddingValues,
        viewModel: UIModel,
        amplitudePaneVisibility: Int,
        leftHandedMode: Boolean,
        settingsVisible: MutableState<Boolean>,
        liveMode: MutableIntState,
        documentPickerLauncher: ManagedActivityResultLauncher<Array<String>, List<Uri>>,
        onExitApp: () -> Unit,
        mlDropFlash: State<Float>
    ) {
        // Timber.d("ComposeMiddle called")
        val scope = rememberCoroutineScope()
        Row {
            /*
                zIndex is set for the following two sibling elements. This is so that
                the left hand button element is draw above the spectrogram, to avoid it
                being hidden by the SurfaceView. That is a quirk of API 30.
             */

            if (orientation.intValue == Configuration.ORIENTATION_LANDSCAPE && leftHandedMode) {
                Column(Modifier.zIndex(1f)) {
                    ComposeButtonsVertical(
                        innerPadding,
                        liveMode,
                        appMode,
                        documentPickerLauncher,
                        settingsVisible,
                        onExitApp,
                        mlDropFlash
                    )
                }
            }

            Column(
                Modifier
                    .weight(1f)     // Needs to be present so that any column to the right can get its natural width.
                    .zIndex((0f))
            ) {
                // Box so that we can overlay things on the spectrogram:
                Box {
                    val title = uiState.title
                    val detailsText = model.detailsTextFlow.collectAsStateWithLifecycle()

                    SpectrogramPaneSet(
                        modifier = Modifier.padding(innerPadding),
                        model = viewModel,
                        amplitudePaneVisibility = amplitudePaneVisibility,
                        title = title,
                        { modifier: Modifier, plotPadding: GraphBase.GraphPadding ->
                            ComposeOverlay(
                                modifier, buttonState, detailsText, appMode, plotPadding
                            )
                        }
                    )

                    if (uiState.processingFlag.value) {
                        Box(
                            modifier = Modifier.fillMaxSize(),  // Expands Box to full size
                            contentAlignment = Alignment.Center // Centers the icon inside the Box
                        ) {
                            CircularProgressIndicator()
                        }
                    }
                }
            }
            if (orientation.intValue == Configuration.ORIENTATION_LANDSCAPE && !leftHandedMode) {
                Column {
                    ComposeButtonsVertical(
                        innerPadding,
                        liveMode,
                        appMode,
                        documentPickerLauncher,
                        settingsVisible,
                        onExitApp,
                        mlDropFlash
                    )
                }
            }
        }

        if (uiState.showMetadata.value) {
            FileMetadata(context, model, onDismiss = { uiState.showMetadata.value = false })
        }

        if (uiState.showAudioConfig.value) {

            val scope = rememberCoroutineScope()

            // Calculate the heterodyne range we can support:
            var heterodyneRangekHz = IntRange(heterodyneCursors.minimumHeterodynekHz, 150)
            uiState.samplingRateHz.value?.let { hz ->
                var upper = floor(hz / (2f * 1000f)).toInt() - 1
                // Limit the heterodyne to the useful range so that the UI slider is
                // more manageable on smaller screens:
                upper = minOf(upper, 150)
                if (upper - heterodyneCursors.minimumHeterodynekHz > 2)    // Sanity
                    heterodyneRangekHz = IntRange(heterodyneCursors.minimumHeterodynekHz, upper)
            }

            val isStarting = uiState.audioMode.intValue != AudioMode.ON.value
            val sampleRateHz = uiState.samplingRateHz.value
                ?: Settings.DIRECT_PLAYBACK_MAX_SAMPLE_RATE_HZ
            audioConfig.Compose(
                model.settings,
                sampleRateHz,
                appMode.intValue,
                isStarting,
                onDismiss =  {
                    // They changed their mind:
                    uiState.showAudioConfig.value = false
                    if (isStarting)
                        buttonState.audioChecked.value = false
                },
                onConfirm = { audioPlaybackMode: Int, audioRef1kHz: Int,
                              audioRef2kHz: Int, loopedPlayback: Boolean,
                              audioPitchRatio: Int, audioTimeExpansionFactor: Int,
                              audioOutputDeviceId: String ->
                    scope.launch {
                        val coercedPlaybackMode =
                            model.settings.coerceAudioPlaybackModeForSampleRate(
                                audioPlaybackMode, sampleRateHz
                            )
                        model.updateStoredSettings(
                            model.settings.copy(
                                audioPlaybackMode = coercedPlaybackMode,
                                audioPlaybackModePersisted = true,
                                audioPitchRatio =
                                    Settings.AudioPitchRatioOptions.coerceForSampleRate(
                                        audioPitchRatio, sampleRateHz
                                    ),
                                audioTimeExpansionFactor =
                                    Settings.AudioTimeExpansionFactorOptions.coerce(
                                        audioTimeExpansionFactor
                                    ),
                                heterodyneDual = coercedPlaybackMode ==
                                    Settings.AudioPlaybackModeOptions.DUAL_HETERODYNE.value,
                                heterodyneRef1kHz = audioRef1kHz,
                                heterodyneRef2kHz = audioRef2kHz,
                                loopedAudioPlayback = loopedPlayback,
                                audioOutputDeviceId = audioOutputDeviceId
                            )
                        )

                        // The following is inside this launch so that settings are updated
                        // before use them to start the audio.

                        uiState.showAudioConfig.value = false
                        uiState.audioSettingsAlreadyShown.value = true

                        // Notify changes to the UI, and model.
                        updateHeterodyneUIState()

                        startAudio(appMode)
                    }
                },
                heterodyneRange = heterodyneRangekHz,
                audioOutputOptions = model.availableAudioOutputs().map { it.id to it.label }
            )
        }

        if (uiState.showErrorDialog.value) {
            ErrorDialog(
                onDismiss = {
                    uiState.showErrorDialog.value = false
                    if (uiState.resetUIOnErrorDialogDismissed.value) {
                        uiState.resetUIOnErrorDialogDismissed.value = false
                        // Reset the UI state:
                        model.resetUIMode()
                    }
                },
                uiState.errorMessage.value
            )
        }

        if (uiState.showReleaseNotes.value) {
            ReleaseNotesDialog(onDismiss = { uiState.showReleaseNotes.value = false })
        }

        if (uiState.showInternalMicFallbackDialog.value) {
            val micOptions = remember { model.availableInternalMics().map { it.id to it.label } }
            if (micOptions.size > 1) {
                // Real internal microphones are available, so let the user choose one.
                MicSelectionDialog(
                    title = "Internal Microphone",
                    message = "No suitable USB microphone was detected. " +
                        "Select an internal microphone to use instead.",
                    options = micOptions,
                    initialSelectedId = model.settings.internalMicId,
                    onDismiss = { uiState.showInternalMicFallbackDialog.value = false },
                    onConfirm = { micId ->
                        uiState.showInternalMicFallbackDialog.value = false
                        liveSession.switchToInternalMicAndConnect(scope, micId)
                    },
                )
            } else {
                // No selectable microphones were enumerated; fall back to a simple confirmation.
                ConfirmDialog(
                    onDismiss = { uiState.showInternalMicFallbackDialog.value = false },
                    onConfirm = {
                        uiState.showInternalMicFallbackDialog.value = false
                        liveSession.switchToInternalMicAndConnect(scope)
                    },
                    title = "Internal Microphone",
                    message = "No suitable USB microphone was detected. " +
                        "Would you like to use the internal device microphone instead?",
                )
            }
        }

        if (uiState.showHighRateMicOffer.value) {
            val product = uiState.highRateMicOfferProduct.value ?: "USB microphone"
            val rateHz = uiState.highRateMicOfferRateHz.value
            val rateText = if (rateHz != null)
                String.format(Locale.getDefault(), " (%.0f kHz)", rateHz / 1000f)
            else
                ""
            val dontShowAgain = remember { mutableStateOf(false) }
            ConfirmDialog(
                onDismiss = {
                    uiState.showHighRateMicOffer.value = false
                    model.dismissHighRateMicOffer(dontShowAgain.value)
                },
                onConfirm = {
                    uiState.showHighRateMicOffer.value = false
                    model.dismissHighRateMicOffer(dontShowAgain.value)
                    liveSession.acceptHighRateMicOffer(appMode)
                },
                title = "Bat microphone detected",
                message = "$product$rateText is connected.\n\n" +
                    "Start live monitoring with acquisition and audio enabled?",
                confirmText = "Start",
                dismissText = "Not now",
                checkboxLabel = "Don't show me this startup helper again",
                checkboxChecked = dontShowAgain.value,
                onCheckboxChange = { dontShowAgain.value = it },
            )
        }

        // Warn if ML requests are dropped once acquisition, or the ML pipeline since its
        // last rebuild, is past its start-up period.
        val streaming = uiState.liveMode.intValue == LiveMode.STREAMING.value
        val mlPipelineGeneration by model.mlPipelineGenerationFlow.collectAsState()
        LaunchedEffect(streaming, mlPipelineGeneration) {
            if (!streaming) return@LaunchedEffect
            val startedMs = SystemClock.elapsedRealtime()
            model.mlQueueDropFlow.collect {
                val pastGracePeriod =
                    SystemClock.elapsedRealtime() - startedMs >= mlOverloadGracePeriodMs
                if (pastGracePeriod && !model.settings.suppressMlOverloadWarning) {
                    uiState.showMlOverloadWarning.value = true
                }
            }
        }

        if (uiState.showMlOverloadWarning.value) {
            val dontShowAgain = remember { mutableStateOf(false) }
            val dismiss = {
                uiState.showMlOverloadWarning.value = false
                if (dontShowAgain.value) {
                    // Persist the preference so the warning is not shown again.
                    scope.launch {
                        model.updateStoredSettings(
                            model.settings.copy(suppressMlOverloadWarning = true)
                        )
                    }
                }
            }
            ConfirmDialog(
                onDismiss = dismiss,
                onConfirm = dismiss,
                title = "ML overload",
                message = "ML processing appears to have exceeded the capacity of this " +
                    "device. Consider disabling auto classifiers and avoid " +
                    "\"smart\" features.",
                dismissText = null,
                checkboxLabel = "Don't show this again",
                checkboxChecked = dontShowAgain.value,
                onCheckboxChange = { dontShowAgain.value = it },
            )
        }

        if (uiState.showAudioFeedbackWarning.value) {
            val dontShowAgain = remember { mutableStateOf(false) }
            ConfirmDialog(
                onDismiss = {
                    // They declined, so revert the audio UI state.
                    uiState.showAudioFeedbackWarning.value = false
                    uiState.audioMode.intValue = AudioMode.OFF.value
                    buttonState.audioChecked.value = false
                },
                onConfirm = {
                    uiState.showAudioFeedbackWarning.value = false
                    if (dontShowAgain.value) {
                        // Persist the preference so the warning is not shown again.
                        scope.launch {
                            model.updateStoredSettings(
                                model.settings.copy(suppressAudioFeedbackWarning = true)
                            )
                        }
                    }
                    startAudioNow(appMode)
                },
                title = "Feedback warning",
                message = "Using the internal microphone can result in audio feedback. " +
                    "You may need to reduce the speaker volume, or use headphones.",
                confirmText = "Continue",
                checkboxLabel = "Don't show me this audio feedback warning again",
                checkboxChecked = dontShowAgain.value,
                onCheckboxChange = { dontShowAgain.value = it },
            )
        }
    }

    @Composable
    private fun ComposeOverlay(
        modifier: Modifier,
        buttonState: ButtonState,
        detailsText: State<String?>,
        appMode: MutableIntState,
        plotPadding: GraphBase.GraphPadding,
    ) {
        val currentlyWritingFile by model.currentlyWritingFlow.collectAsState()
        val recordingArmed =
            buttonState.triggeredRecordingChecked.value || buttonState.manualRecordingChecked.value
        val showRecordingFrame =
            uiState.liveMode.intValue == LiveMode.STREAMING.value && recordingArmed
        val showRedRecordingFrame = showRecordingFrame && currentlyWritingFile
        val redPulseAlpha = remember { Animatable(1f) }
        LaunchedEffect(showRedRecordingFrame) {
            if (showRedRecordingFrame) {
                repeat(3) {
                    redPulseAlpha.animateTo(0.2f, animationSpec = tween(300))
                    redPulseAlpha.animateTo(1f, animationSpec = tween(300))
                }
                redPulseAlpha.snapTo(1f)
            } else {
                redPulseAlpha.snapTo(1f)
            }
        }
        val liveStatusColour = when {
            !showRecordingFrame -> null
            currentlyWritingFile ->
                manualRecordDotColour.copy(alpha = redPulseAlpha.value)
            else ->
                Color(0xFFB07020)   // Waiting for trigger / armed
        }
        val liveStatusFrame = if (liveStatusColour != null) {
            Modifier.liveStatusEdgeFade(liveStatusColour)
        } else {
            Modifier
        }

        // Chrome and status frame sit in the data area (inside axis/title borders).
        Box(
            modifier
                .fillMaxSize()
                .padding(
                    start = maxOf(plotPadding.leftDp.dp, 0.dp),
                    top = plotPadding.topDp.dp,
                    end = plotPadding.rightDp.dp,
                    bottom = plotPadding.bottomDp.dp + 0.5.dp
                )
                .then(liveStatusFrame)
        ) {

            Column(
                Modifier
                    .fillMaxSize()
                    .padding(5.dp)
            ) {
                // (1) Auto Id sparkle | ML results | heterodyne references | close button
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.Top
                ) {
                    if (localAutoId.current) {
                        // Sparkle only while a user-selected classifier accepts this
                        // sample rate. Results stay while any model does.
                        // Hidden after the viewer is closed (live with acquisition off).
                        val mlWillAcceptAudio by
                            model.mlWillAcceptAudioFlow.collectAsStateWithLifecycle()
                        val mlUserModelsActive by
                            model.mlUserModelsActiveFlow.collectAsStateWithLifecycle()
                        // The symbol tracks user-selected classifiers only.
                        // Internal liveSystem models do not show it.
                        val showSparkle =
                            mlUserModelsActive &&
                                (appMode.intValue == AppMode.VIEWER.value ||
                                    uiState.liveMode.intValue in setOf(
                                        LiveMode.STREAMING.value,
                                        LiveMode.PAUSED.value,
                                    ))
                        if (showSparkle) {
                            val mlBuffering by model.mlBufferingFlow.collectAsStateWithLifecycle()
                            val mlBusy by model.mlBusyFlow.collectAsStateWithLifecycle()
                            // Viewer page ingest is brief; keep pulsing while the processor
                            // still has queued/in-flight work from that submit.
                            AutoIdSparkleIcon(active = mlBuffering || mlBusy)
                        }

                        if (mlWillAcceptAudio) {
                            val mlSummary by model.mlSummaryFlow.collectAsStateWithLifecycle()
                            MlResultsPanel(
                                modifier = Modifier.weight(1f),
                                summary = mlSummary,
                                ageColors = appMode.intValue == AppMode.LIVE.value,
                            )
                        } else {
                            Spacer(Modifier.weight(1f))
                        }
                    } else {
                        Spacer(Modifier.weight(1f))
                    }

                    if (uiState.audioMode.intValue == AudioMode.ON.value) {
                        Column(
                            modifier = Modifier.padding(horizontal = 8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            uiState.heterodyneRef1kHz.value?.let {
                                Text("${uiState.heterodyneRef1kHz.value} kHz")
                            }
                            uiState.heterodyneRef2kHz.value?.let {
                                Text("${uiState.heterodyneRef2kHz.value} kHz")
                            }
                        }
                    }

                    if (uiState.fileIsOpen.value) {
                        MyTransparentButton(
                            ImageVector.vectorResource(R.drawable.baseline_close_24),
                            "Close file", true
                        ) {
                            model.resetUIMode(AppMode.LIVE)
                        }
                    }
                }

                // (2) Page left / page right
                if (uiState.pagingEnabled.value) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        MyTransparentButton(
                            image = ImageVector.vectorResource(R.drawable.baseline_keyboard_double_arrow_left_24),
                            contentDescription = "page left",
                            enabled = uiState.pageLeftEnabled.value
                        ) {
                            doPageLeft()
                        }

                        Spacer(Modifier.weight(1f))

                        MyTransparentButton(
                            image = ImageVector.vectorResource(R.drawable.baseline_keyboard_double_arrow_right_24),
                            contentDescription = "page right",
                            enabled = uiState.pageRightEnabled.value
                        ) {
                            doPageRight()
                        }
                    }
                }

                // (3) Spare height — only the spacer absorbs it.
                Spacer(modifier = Modifier.weight(1f))

                if (buttonState.slidersButtonChecked.value) {
                    val bnCRange = model.bnCRangeFlow.collectAsStateWithLifecycle()
                    val audioBoost = model.audioBoostFlow.collectAsStateWithLifecycle()
                    Box(
                        modifier = Modifier.fillMaxWidth(),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            modifier = Modifier
                                .widthIn(max = 400.dp)
                                .fillMaxWidth(),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            sliders.Compose(
                                Modifier, model, bnCRange,
                                uiState.dataPresent,
                                audioBoost
                            )
                        }
                    }
                }

                // (4) Overlay text (left) | slider button (right)
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.Bottom
                ) {
                    Box(Modifier.weight(1f)) {
                        ComposeOverlayText(detailsText)
                    }
                    MyTransparentLatchingButton(
                        buttonState.slidersButtonChecked,
                        buttonState.slidersButtonEnabled,
                        ImageVector.vectorResource(R.drawable.baseline_tune_24),
                        "Show sliders",
                        onSelectionChanged = { _: Boolean -> })
                }
            }

            // Heterodyne cursors: same data-area bounds as the chrome above.
            val sampleRateHz = uiState.samplingRateHz.value
            val trackedHet = sampleRateHz != null &&
                model.settings.isTrackedHeterodynePlayback(sampleRateHz)
            if (!trackedHet || localShowHeterodyneReferenceLine.current)
                heterodyneCursors.Compose()
        }
    }

    @Composable
    private fun ComposeOverlayText(detailsText: State<String?>) {
        val overlayTextMode = localOverlayTextMode.current
        if (overlayTextMode == Settings.OverlayTextModeOptions.NONE.value)
            return

        val showTimeLine =
            overlayTextMode >= Settings.OverlayTextModeOptions.BASIC.value
        val showDetails =
            overlayTextMode == Settings.OverlayTextModeOptions.FULL.value
        val timeFormatter = remember {
            DateTimeFormatter.ofPattern("HH:mm")
        }
        var currentTimeText by remember {
            mutableStateOf(LocalTime.now().format(timeFormatter))
        }
        val location by model.locationFlow.collectAsStateWithLifecycle()
        var sunsetText by remember { mutableStateOf<String?>(null) }
        if (showTimeLine) {
            LaunchedEffect(Unit) {
                while (true) {
                    currentTimeText =
                        LocalTime.now().format(timeFormatter)
                    delay(1_000.milliseconds)
                }
            }
            LaunchedEffect(location) {
                val loc = location
                if (loc == null) {
                    sunsetText = null
                    return@LaunchedEffect
                }
                while (true) {
                    val times = SunriseSunset.forLocation(
                        loc.latitude, loc.longitude
                    )
                    sunsetText = times.sunset?.format(timeFormatter)
                    delay(60_000.milliseconds)
                }
            }
        }
        val details = if (showDetails) detailsText.value else null
        val overlayStyle = SpectrogramOverlayStyle.textStyle
        val iconSize = with(LocalDensity.current) {
            SpectrogramOverlayStyle.textSize.toDp()
        }
        if (details != null || showTimeLine) {
            Column(horizontalAlignment = Alignment.Start) {
                if (details != null) {
                    Text(
                        details,
                        overflow = TextOverflow.Ellipsis,
                        style = overlayStyle
                    )
                }
                if (showTimeLine) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Start
                    ) {
                        Icon(
                            imageVector = Icons.Filled.AccessTime,
                            contentDescription = null,
                            modifier = Modifier.size(iconSize),
                            tint = SpectrogramOverlayStyle.textColor
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            currentTimeText,
                            overflow = TextOverflow.Ellipsis,
                            style = overlayStyle
                        )
                        sunsetText?.let { sunset ->
                            Spacer(Modifier.width(8.dp))
                            Icon(
                                imageVector = Icons.Filled.WbTwilight,
                                contentDescription = null,
                                modifier = Modifier.size(iconSize),
                                tint = SpectrogramOverlayStyle.textColor
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                sunset,
                                overflow = TextOverflow.Ellipsis,
                                style = overlayStyle
                            )
                        }
                    }
                }
            }
        }
    }

    private fun updateHeterodyneUIState() {
        val sampleRateHz = uiState.samplingRateHz.value ?: return
        val audioOn = uiState.audioMode.intValue in setOf(AudioMode.ON.value)
        when {
            audioOn && model.settings.isHeterodynePlayback(sampleRateHz) -> {
                // Manual classic/dual: settings drive cursors.
                uiState.heterodyneRef1kHz.value = model.settings.heterodyneRef1kHz
                uiState.heterodyneRef2kHz.value =
                    if (model.settings.isDualHeterodynePlayback(sampleRateHz))
                        model.settings.heterodyneRef2kHz
                    else
                        null
            }
            audioOn && model.settings.isTrackedHeterodynePlayback(sampleRateHz) -> {
                uiState.heterodyneRef1kHz.value =
                    model.autoHeterodyneRefkHzFlow.value ?: 50
                uiState.heterodyneRef2kHz.value = null
            }
            else -> {
                uiState.heterodyneRef1kHz.value = null
                uiState.heterodyneRef2kHz.value = null
            }
        }

        // Rebuild the frequency-axis range marks (auto-het / trigger) for the current mode.
        uiState.autoHetAxisHighlightKey.intValue++

        // Trigger a re-render to take these changes into account:
        model.spectrogramBitmapHolder.signalUpdate()
    }

    private fun doPageLeft() {
        val ps = uiState.pagingState.value
        ps?.let {
            it.doPageLeft()
            uiState.rawPageRange.value?.let { r ->
                model.onPageChange(model.settings, r)
            }
        }
    }

    private fun doPageRight() {
        val ps = uiState.pagingState.value
        ps?.let {
            it.doPageRight()
            uiState.rawPageRange.value?.let { r ->
                model.onPageChange(model.settings, r)
            }
        }
    }

    @Composable
    private fun ComposeBottomBar(
        orientation: MutableIntState,
        appMode: MutableIntState,
        liveMode: MutableIntState,
        mlDropFlash: State<Float>
    ) {
        if (orientation.intValue == Configuration.ORIENTATION_PORTRAIT) {
            BottomAppBar(
                containerColor = mlDropFlashBlend(
                    BottomAppBarDefaults.containerColor,
                    mlDropFlash.value
                )
            ) {
                ComposeButtonsHorizontal(liveMode, appMode)
            }
        }
    }

    @Composable
    @OptIn(ExperimentalMaterial3Api::class)
    private fun ComposeTopBar(
        appMode: MutableIntState,
        documentPickerLauncher: ManagedActivityResultLauncher<Array<String>, List<Uri>>,
        settingsVisible: MutableState<Boolean>,
        onExitApp: () -> Unit
    ) {
        TopAppBar(
            // Colours will be obtained from the enclosing theme, no need
            // to specify theme here.

            title = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "BatGizmo ${AppMode.getText(appMode.intValue)}",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            },

            navigationIcon = {
                ComposeNavigationIcon(documentPickerLauncher, settingsVisible, onExitApp)
            },

            actions = {
                IconButton(onClick = { settingsVisible.value = true }) {
                    Icon(
                        imageVector = Icons.Filled.Build,
                        contentDescription = "Settings"
                    )
                }
            }
        )
    }

    @Composable
    private fun ComposeNavigationIcon(
        documentPickerLauncher: ManagedActivityResultLauncher<Array<String>, List<Uri>>,
        settingsVisible: MutableState<Boolean>,
        onExitApp: () -> Unit
    )
    {
        // Make sure the menu appears next to the button it relates to:
        var iconButtonCoordinates by remember { mutableStateOf(Offset.Zero) }
        var iconButtonSize by remember { mutableStateOf(IntSize.Zero) }
        var menuExpanded by remember { uiState.menuExpanded }

        IconButton(onClick = {
            menuExpanded = true
            },
            modifier = Modifier
                .onGloballyPositioned { coordinates ->
                    iconButtonCoordinates = coordinates.localToWindow(Offset.Zero)
                    iconButtonSize = coordinates.size
                }
        ) {
            Icon(
                imageVector = Icons.Filled.Menu,
                contentDescription = "Main Menu"
            )
        }

        DropdownMenu(
            expanded = menuExpanded,
            onDismissRequest = { menuExpanded = false }
        ) {
            DropdownMenuItem(
                text = { Text("View file(s)...") },
                onClick = {
                    documentPickerLauncher.launch(DocumentHelper.WAV_MIME_TYPES)
                },
                leadingIcon = { Icon(
                    painter = painterResource(id = R.drawable.outline_audio_file_24),
                    contentDescription = "Settings")
                }
            )
            DropdownMenuItem(
                text = { Text("File info") },
                onClick = {
                    uiState.showMetadata.value = true
                },
                leadingIcon = { Icon(
                    imageVector = Icons.Filled.Info,
                    contentDescription = "File info")
                },
                enabled = uiState.fileIsOpen.value
            )
            DropdownMenuItem(
                text = { Text("Close file") },
                onClick = {
                    // In case we are currently viewing in multiple file mode:
                    model.run {
                        documentHelper.reset()
                        resetUIMode(AppMode.LIVE)
                    }
                },
                leadingIcon = { Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = "Settings")
                },
                enabled = uiState.fileIsOpen.value
            )
            DropdownMenuItem(
                text = { Text("Settings") },
                onClick = {
                    settingsVisible.value = true
                    menuExpanded = false
                },
                leadingIcon = { Icon(
                    imageVector = Icons.Filled.Build,
                    contentDescription = "Settings")
                }
            )
            DropdownMenuItem(
                text = { Text("Exit") },
                onClick = {
                    menuExpanded = false
                    onExitApp()
                },
                leadingIcon = { Icon(
                    painter = painterResource(id = R.drawable.outline_power_settings_new_24),
                    contentDescription = "Settings")
                }
            )

            HorizontalDivider()

            DropdownMenuItem(
                onClick = {
                    menuExpanded = false
                    uiState.showReleaseNotes.value = true
                },
                text = { Text("Version: ${BuildConfig.VERSION_NAME}") }
            )
        }
    }

    @Composable
    fun SpectrogramPaneSet(
        modifier: Modifier,
        model: UIModel,
        amplitudePaneVisibility: Int,
        title: MutableState<String?>,
        overlayComposer: @Composable (Modifier, GraphBase.GraphPadding) -> Unit,
        windowSizeClass: WindowSizeClass = currentWindowAdaptiveInfo().windowSizeClass,
    ) {
        // Timber.d("SpectrogramPaneSet called")

        var showAmplitudePane = true
        if (amplitudePaneVisibility == Settings.VisibilityOptions.NEVER.value)
            showAmplitudePane = false
        else if (amplitudePaneVisibility == Settings.VisibilityOptions.AUTO.value) {
            if (windowSizeClass.windowHeightSizeClass == WindowHeightSizeClass.COMPACT)
                showAmplitudePane = false
        }

        // Used to make sure that pane sizes relate to the same UI generation to avoid
        // race conditions during reconfiguration. Preserved across reconfigurations.

        val scope = rememberCoroutineScope()

        val density = LocalDensity.current

        val paneSizeHelper = PaneSizeHelper()
        val (onAmplitudeSizeChange, onSpectrogramSizeChange) = paneSizeHelper.compose(
            model, scope, showAmplitudePane, density, uiState.rawPageRange.value)

        Column(modifier.fillMaxSize()) {
            if (showAmplitudePane) {
                amplitudeGraph.Compose(
                    Modifier
                        .fillMaxWidth()
                        .weight(0.15f)
                        .onSizeChanged { sizePx ->
                            // Timber.d("Amplitude size is $sizePx")
                            onAmplitudeSizeChange(sizePx)
                        },
                    model,
                    localShowGrid.current
                )
            }

            // The spectrogram:
            key(uiState.autoHetAxisHighlightKey.intValue) {
                spectrogramGraph.Compose(
                    Modifier
                        .fillMaxWidth()
                        .weight(0.85f)
                        .onSizeChanged { sizePx ->
                            // Timber.d("Spectrogram size is $sizePx")
                            onSpectrogramSizeChange(sizePx)
                        },
                    model,
                    localShowGrid.current,
                    title.value,
                    overlayComposer
                )
            }
        }
    }

    @Composable
    fun ComposeButtonsHorizontal(
        liveMode: MutableIntState,
        appMode: MutableIntState
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Spacer(Modifier.weight(1f))
            ComposeButtonsGroup1(liveMode, appMode)
            Spacer(Modifier.weight(1f))
        }
    }

    @Composable
    fun ComposeButtonsVertical(
        innerPadding: PaddingValues,
        liveMode: MutableIntState,
        appMode: MutableIntState,
        documentPickerLauncher: ManagedActivityResultLauncher<Array<String>, List<Uri>>,
        settingsVisible: MutableState<Boolean>,
        onExitApp: () -> Unit,
        mlDropFlash: State<Float>
    ) {
        Column(
            modifier = Modifier
                .fillMaxHeight()
                .background(
                    mlDropFlashBlend(MaterialTheme.colorScheme.background, mlDropFlash.value)
                )
                .padding(innerPadding),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box {   // Box so that the menu is correctly located relative to its button
                ComposeNavigationIcon(
                    documentPickerLauncher,
                    settingsVisible,
                    onExitApp
                )
            }
            Spacer(Modifier.weight(1f))
            ComposeButtonsGroup1(liveMode, appMode)
            Spacer(Modifier.weight(1f))
        }
    }

    private fun stopAudioAndResetUi() {
        model.stopAudio()
        uiState.audioMode.intValue = AudioMode.OFF.value
        model.amplitudeBitmapHolder.cursorTime = null
    }

    /**
     * When stored auto heterodyne is no longer valid at [sampleRateHz], require an explicit
     * mode choice in the audio modal instead of silently downgrading at playback.
     */
    private fun onAudioPlaybackModeReselectionRequired(sampleRateHz: Int) {
        if (!model.settings.requiresAudioModeReselection(sampleRateHz))
            return

        uiState.audioSettingsAlreadyShown.value = false

        val audioActive =
            uiState.audioMode.intValue == AudioMode.ON.value ||
                uiState.audioMode.intValue == AudioMode.CONNECTING.value
        if (audioActive) {
            stopAudioAndResetUi()
            uiState.showAudioConfig.value = true
        }
    }

    private suspend fun onAudioProgress(position: Int) {
        // Timber.d("onAudioProgress called: $position")

        if (position < 0) {
            // Negative offset signals that audio playback has finished because it reached
            // the end of the data.
            Timber.d("Handling end of audio data: $position")
            stopAudioAndResetUi()
            model.rerender()
            return
        }

        // Update the visible cursor position:
        uiState.samplingRateHz.value?.let { samplingRate ->
            if (samplingRate > 0) {
                model.amplitudeBitmapHolder.cursorTime =
                    ((position + (uiState.rawPageRange.value?.start
                        ?: 0))).toFloat() / samplingRate.toFloat()

                // Timber.d("Audio playback cursor time is ${model.amplitudeBitmapHolder.cursorTime}")
            }
        }

        if (uiState.samplingRateHz.value?.let {
                model.settings.isAutoTunedHeterodynePlayback(it)
            } == true
        ) {
            model.updateAutoHeterodyneAtRawSample(position)
        }

        model.rerender()
    }

    private fun startAudio(appMode: MutableIntState) {
        val sampleRateHz = uiState.samplingRateHz.value
        if (sampleRateHz != null &&
            model.settings.requiresAudioModeReselection(sampleRateHz)
        ) {
            uiState.audioSettingsAlreadyShown.value = false
            uiState.showAudioConfig.value = true
            return
        }

        // Monitoring the internal microphone live risks acoustic feedback via the speaker,
        // so warn the user before starting. The warning's confirm path calls startAudioNow.
        if (appMode.intValue == AppMode.LIVE.value &&
            model.effectiveLiveInputSource() == Settings.LiveInputSourceOptions.PHONE_MIC.value &&
            !model.settings.suppressAudioFeedbackWarning
        ) {
            uiState.showAudioFeedbackWarning.value = true
            return
        }

        startAudioNow(appMode)
    }

    private fun startAudioNow(appMode: MutableIntState) {
        // Kick off live audio asynchronously. We will get notified later with the outcome:
        when (appMode.intValue) {
            AppMode.LIVE.value -> model.startLiveAudio()
            AppMode.VIEWER.value -> {
                uiState.samplingRateHz.value?.let {
                    model.startViewerAudio(it)
                }
            }
        }
    }

    @Composable
    fun ComposeButtonsGroup1(
        liveMode: MutableIntState,
        appMode: MutableIntState
    ) {
        val scope = rememberCoroutineScope()
        val context = LocalContext.current

        val manualRecordingChecked by buttonState.manualRecordingChecked
        val triggeredRecordingChecked by buttonState.triggeredRecordingChecked
        val autoTriggerMode by uiState.autoTriggerMode
        // model.settings is not Compose state; localAutoId updates when Settings closes.
        val detectorReady = triggerDetectorReady(
            autoTriggerMode,
            localAutoId.current,
            uiState.samplingRateHz.value,
        )
        val smartTriggerUnavailable =
            smartTriggerUnavailable(autoTriggerMode, uiState.samplingRateHz.value)
        // Set to the text of the error modal to show, when pressing the button cannot arm.
        var triggerErrorText by remember { mutableStateOf<String?>(null) }
        val liveRecordingAvailable =
            appMode.intValue == AppMode.LIVE.value &&
                liveMode.intValue == LiveMode.STREAMING.value
        // Keep the active recording mode clickable even if both checked states are briefly true.
        val manualRecordingButtonEnabled =
            liveRecordingAvailable && (!triggeredRecordingChecked || manualRecordingChecked)
        val triggeredRecordingButtonEnabled =
            liveRecordingAvailable &&
                (!manualRecordingChecked || triggeredRecordingChecked) &&
                (detectorReady || triggeredRecordingChecked || smartTriggerUnavailable)

        triggerErrorText?.let { text ->
            ErrorDialog(onDismiss = { triggerErrorText = null }, errorText = text)
        }

        LaunchedEffect(detectorReady, triggeredRecordingChecked) {
            disarmTriggeredRecordingIfNotReady(detectorReady)
        }
        val isViewer = appMode.intValue == AppMode.VIEWER.value
        val audioChecked by buttonState.audioChecked
        // Keep Play while the first-run audio modal is open; switch to Pause only after Start
        // (or immediately when settings were already chosen and playback starts).
        val viewerAudioPlaying =
            audioChecked &&
                (uiState.audioMode.intValue == AudioMode.ON.value ||
                    !uiState.showAudioConfig.value)

        MyLatchingButton(
            buttonState.acquisitionChecked, buttonState.acquisitionEnabled.value,
            ImageVector.vectorResource(R.drawable.baseline_mic_24_filled),
            "Toggle acquisition",
            onSelectionChanged = { checked ->
                if (!checked) {
                    // Stop any file writing in progress.
                    model.fileWriter?.configureTrigger(FileWriter.TriggerConfig(triggerType = TriggerType.OFF))
                    buttonState.manualRecordingChecked.value = false
                    buttonState.triggeredRecordingChecked.value = false
                    stopAudioAndResetUi()
                }

                // Start/stop acquisition as required:
                liveSession.acquisitionButtonHandler(appMode, liveMode, checked)
            }
        )

        MyLatchingButton(
            buttonState.audioChecked, buttonState.audioEnabled.value,
            when {
                isViewer && viewerAudioPlaying -> Icons.Filled.Pause
                isViewer -> Icons.Filled.PlayArrow
                else -> ImageVector.vectorResource(R.drawable.baseline_volume_up_24_filled)
            },
            when {
                isViewer && viewerAudioPlaying -> "Pause audio"
                isViewer -> "Play audio"
                else -> "Toggle audio"
            },
            onSelectionChanged = { checked: Boolean ->
                if (checked) {
                    // Provide instant UI feedback:
                    uiState.audioMode.intValue = AudioMode.CONNECTING.value

                    // The first time, we route them via the audio config dialog:
                    if (!uiState.audioSettingsAlreadyShown.value)
                        uiState.showAudioConfig.value = true
                    else
                        startAudio(appMode)
                }
                else {
                    // Stop live or viewer audio and reset UI. Fire and forget.
                    stopAudioAndResetUi()
                    scope.launch {
                        model.rerender()
                    }
                }
            },
            onLongPress = { checked: Boolean ->
                // Route them via the audio config dialog:
                // uiState.audioMode.intValue = AudioMode.CONNECTING.value
                uiState.showAudioConfig.value = true
            }
        )

        if (appMode.intValue == AppMode.LIVE.value) {

            val currentlyWriting by model.currentlyWritingFlow.collectAsStateWithLifecycle()
            val currentlyWritingManual = manualRecordingChecked && currentlyWriting

            MyLatchingButton(
                buttonState.manualRecordingChecked, manualRecordingButtonEnabled,
                if (currentlyWritingManual) Icons.Filled.Stop else Icons.Filled.FiberManualRecord,
                if (currentlyWritingManual) "Stop manual recording" else "Start manual recording",
                iconTint = if (currentlyWritingManual) null else manualRecordDotColour,
                onSelectionChanged = { checked: Boolean ->
                    // Start or stop manual recording:
                    when (checked) {
                        true -> {
                            // Mutually exclusive trigger modes:
                            buttonState.triggeredRecordingChecked.value = false
                            model.fileWriter?.configureTrigger(FileWriter.TriggerConfig(triggerType = TriggerType.MANUAL))
                        }

                        false -> {
                            model.fileWriter?.configureTrigger(FileWriter.TriggerConfig(triggerType = TriggerType.OFF))
                        }
                    }
                })

            MyLatchingButton(
                buttonState.triggeredRecordingChecked, triggeredRecordingButtonEnabled,
                if (triggeredRecordingChecked) Icons.Filled.Stop else Icons.Filled.FiberManualRecord,
                if (triggeredRecordingChecked) "Stop triggered recording" else "Start triggered recording",
                iconTint = if (triggeredRecordingChecked) null else manualRecordDotColour,
                overlayImage = if (triggeredRecordingChecked) null
                    else ImageVector.vectorResource(R.drawable.ic_bat_24),
                onSelectionChanged = { checked: Boolean ->
                    // Start or stop triggered recording:
                    when (checked) {
                        true -> if (smartTriggerUnavailable) {
                            // Don't arm: undo the press and say why.
                            buttonState.triggeredRecordingChecked.value = false
                            triggerErrorText = smartTriggerUnavailableMessage()
                        } else {
                            // Mutually exclusive trigger modes:
                            buttonState.manualRecordingChecked.value = false
                            model.fileWriter?.configureTrigger(
                                FileWriter.TriggerConfig(
                                    triggerType = FileWriter.autoTriggerType(model.settings)
                                )
                            )
                        }

                        false -> {
                            model.fileWriter?.configureTrigger(FileWriter.TriggerConfig(triggerType = TriggerType.OFF))
                        }
                    }
                })
        }
        else {
            fun gotoFile(uriData: DocumentHelper.UriData) {
                stopAudioAndResetUi()
                val filename = DocumentHelper.getFileName(context, uriData.uri)
                model.closePipeline()
                openFile(uriData.uri, filename ?: uriData.uri.toString())
                buttonState.previousFileEnabled.value = uriData.previousAvailable
                buttonState.nextFileEnabled.value = uriData.nextAvailable
            }
            MyButton(
                Icons.Filled.KeyboardArrowUp, "Previous file",
                buttonState.previousFileEnabled.value)  {
                    val uriData = model.documentHelper.getPreviousFile()
                    uriData?.let { it ->
                        gotoFile(it)
                    }
                }
            MyButton(
                Icons.Filled.KeyboardArrowDown, "Next file",
                buttonState.nextFileEnabled.value)  {
                val uriData = model.documentHelper.getNextFile()
                uriData?.let { it ->
                    gotoFile(it)
                }
            }
        }

        MyLatchingButton(
            buttonState.screenOrientationLocked, buttonState.screenOrientationEnabled.value,
            Icons.Filled.ScreenLockRotation,
            "Lock screen rotation",
            onSelectionChanged = { checked: Boolean ->
                val activity = context as Activity
                if (checked)
                    ScreenOrientationLocker.lockCurrentRotation(activity)
                else
                    ScreenOrientationLocker.unlock(activity)
            }
        )
    }

    @Composable
    fun ComposeButtonsGroup2(
        liveMode: MutableIntState,
        appMode: MutableIntState,
        onShowMetadata: () -> Unit
    ) {
        if (appMode.value == AppMode.VIEWER.value) {
            MyButton(
                Icons.Filled.Info, "Metadata",
                buttonState.showMetadataEnabled.value, onShowMetadata
            )
        }
    }

    private fun viewUri(context: Context, viewModel: UIModel, uriData: DocumentHelper.UriData) {
        stopAudioAndResetUi()
        val filename = DocumentHelper.getFileName(context, uriData.uri)

        openFile(uriData.uri, filename ?: "(unknown)", waitForPaneSizesToSettle = true)

        buttonState.previousFileEnabled.value = uriData.previousAvailable
        buttonState.nextFileEnabled.value = uriData.nextAvailable
    }

    private fun openFile(uri: Uri, filename: String, waitForPaneSizesToSettle: Boolean = false) {
        uiState.processingFlag.value = true
        uiState.rawPageRange.value = null
        uiState.pagingState.value = null
        model.openFile(uri, filename, waitForPaneSizesToSettle)
    }

    private fun onViewingFileOpened(
        owfr: OpenWavFileResult,
        appMode: MutableIntState
    ) {
        uiState.processingFlag.value = false

        Timber.i("onViewingFileOpened called: ${owfr.wfi?.fileName}")

        if (owfr.wfi != null) {
            val wfi = owfr.wfi
            // Put the UI into a suitable state to view a URI:
            uiState.menuExpanded.value = false
            appMode.intValue = AppMode.VIEWER.value
            val title = wfi.fileName
            uiState.title.value = title
            uiState.fileIsOpen.value = true
            uiState.samplingRateHz.value = wfi.sampleRate
            onAudioPlaybackModeReselectionRequired(wfi.sampleRate)

            // Paging data is constant for the data file, it doesn't
            // change when the page sized is changed:
            val pd = owfr.pagingData
            pd?.let {
                uiState.pagingState.value = PagingController(
                    pd,
                    model.settings,
                    uiState.rawPageRange,
                    uiState.pagingEnabled,
                    uiState.pageRightEnabled,
                    uiState.pageLeftEnabled
                )
            }

            // buttonState.slidersButtonEnabled.value = true
            uiState.dataPresent.value = true
            buttonState.showMetadataEnabled.value = true
            buttonState.closeFileEnabled.value = true

        } else if (owfr.errorMessage != null) {
            val msg = owfr.errorMessage
            uiState.errorMessage.value = "Unable to open data file.\n\n$msg"
            uiState.showErrorDialog.value = true
            uiState.resetUIOnErrorDialogDismissed.value = true
            uiState.samplingRateHz.value = null

            // Clean up. An error results in a file open or partly open to be closed:
            model.closePipeline()
        }
    }

    private fun onLiveAudioStarted(
        asr: LiveAudioStartResult,
        appMode: MutableIntState
    ) {
        Timber.i("onLiveAudioStarted called: $asr")

        if (asr.startedOK) {
            uiState.audioMode.intValue = AudioMode.ON.value
        } else {
            // Connected failed so revert the UI state:
            uiState.audioMode.intValue = AudioMode.OFF.value
        }
    }

    fun onSettingsUpdate(newSettings: Settings, previousSettings: Settings?) {
        var resetPaging = false
        previousSettings?.let {
            if (newSettings.pageOverlapPercent != previousSettings.pageOverlapPercent
                || newSettings.pipelineParameters.dataPageTimeSpanS != previousSettings.pageOverlapPercent
            )
                resetPaging = true
        }

        if (resetPaging) {
            // Something related to paging changed so we need to reset to take that into account:
            uiState.pagingState.value?.reset(newSettings)
        }

        uiState.autoTriggerMode.intValue = newSettings.autoTriggerMode

        if (buttonState.triggeredRecordingChecked.value) {
            val autoIdEnabled = newSettings.isAutoIdEnabled()
            val detectorReady = triggerDetectorReady(
                newSettings.autoTriggerMode,
                autoIdEnabled,
                uiState.samplingRateHz.value,
            )
            if (!disarmTriggeredRecordingIfNotReady(detectorReady)) {
                val triggerModeChanged = previousSettings == null ||
                    FileWriter.autoTriggerType(previousSettings) !=
                        FileWriter.autoTriggerType(newSettings)
                val autoIdChanged = previousSettings == null ||
                    previousSettings.isAutoIdEnabled() != autoIdEnabled
                if (triggerModeChanged || autoIdChanged) {
                    model.fileWriter?.configureTrigger(
                        FileWriter.TriggerConfig(
                            triggerType = FileWriter.autoTriggerType(newSettings)
                        )
                    )
                }
            }
        }

        previousSettings?.let { prev ->
            if (newSettings.liveInputSource != prev.liveInputSource &&
                uiState.liveMode.intValue in setOf(LiveMode.STREAMING.value, LiveMode.PAUSED.value)
            ) {
                liveSession.updateAudioButtonEnabled(AppMode.LIVE.value)
            }
            if (newSettings.autoHeterodyneLoMinKhz != prev.autoHeterodyneLoMinKhz ||
                newSettings.autoHeterodyneLoMaxKhz != prev.autoHeterodyneLoMaxKhz ||
                newSettings.audioPlaybackMode != prev.audioPlaybackMode ||
                newSettings.autoTriggerRangeMinkHz != prev.autoTriggerRangeMinkHz ||
                newSettings.autoTriggerRangeMaxkHz != prev.autoTriggerRangeMaxkHz ||
                newSettings.autoTriggerMode != prev.autoTriggerMode
            ) {
                uiState.autoHetAxisHighlightKey.intValue++
            }
        }

        // model.settings is a plain var (not observed by Compose), so the auto BnC LaunchedEffect
        // does not re-run when the auto BnC toggles change. Refresh the required state here, before
        // reload, so both the manual slider's enabled state and the render use the new value.
        model.setAutoBnCRequired(
            autoBnCRequired(model.topLevelUIState.appMode.intValue, newSettings)
        )

        model.onSettingsUpdate(newSettings, previousSettings, uiState.rawPageRange.value)
    }

    private fun autoBnCRequired(appModeInt: Int, settings: Settings): Boolean =
        if (appModeInt == AppMode.LIVE.value)
            settings.autoBnCEnabledLive
        else
            settings.autoBnCEnabledViewer

    private fun closeViewer() {
        // Timber.d("closeViewer called")
        stopAudioAndResetUi()
        model.closePipeline()   // Idempotent.

        uiState.fileIsOpen.value = false
        uiState.title.value = null
        uiState.menuExpanded.value = false
        uiState.pagingState.value = null
        uiState.pagingEnabled.value = false
        uiState.dataPresent.value = false

        buttonState.slidersButtonChecked.value = false
    }

    private fun resetUI() {
        buttonState.reset()
        uiState.reset()
    }

    /**
     * Responds to an event to change the UI to a viewer in reset state, whatever state it is in
     * currently.
     */
    fun resetToViewer(context: Context, previousMode: Int, uriData: DocumentHelper.UriData?) {

        resetUI()

        if (previousMode == AppMode.LIVE.value) {
            liveSession.closeLive()
        }

        if (previousMode == AppMode.VIEWER.value) {
            closeViewer()
        }

        if (uriData != null) {
            viewUri(context, model, uriData)
        }

        // Stop periodic location updates when we are in viewer mode:
        model.locationTracker.stopPeriodicUpdates()
    }

    fun resetToLive(context: Context, previousMode: Int, streaming: Boolean) {

        resetUI()

        if (previousMode == AppMode.VIEWER.value) {
            closeViewer()
        }

        if (previousMode == AppMode.LIVE.value) {
            liveSession.closeLive()
        }

        buttonState.acquisitionEnabled.value = true
        buttonState.showMetadataEnabled.value = false
        buttonState.closeFileEnabled.value = false

        // Fresh location now, then periodic updates while in live mode:
        model.locationTracker.startPeriodicUpdates()

        if (streaming)
            liveSession.openLiveCheckingPermissions()
    }
}

/**
 * A dialog that displays the app release notes by rendering the bundled HTML asset in a WebView.
 */
@Composable
fun ReleaseNotesDialog(onDismiss: () -> Unit) {
    val isLandscape =
        LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = if (isLandscape) Modifier.fillMaxWidth(0.92f) else Modifier,
        properties = DialogProperties(usePlatformDefaultWidth = !isLandscape),
        title = { Text("Release Notes") },
        text = {
            AndroidView(
                factory = { ctx ->
                    // Load the release notes HTML from assets into a WebView.
                    WebView(ctx).apply {
                        setBackgroundColor(android.graphics.Color.TRANSPARENT)
                        loadUrl("file:///android_asset/releases.html")
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 400.dp)
            )
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Close")
            }
        }
    )
}


/**
 * Draws a [thicknessPx]-pixel frame around the edge: opaque for the outer
 * (thickness − fade) pixels, then fading to transparent over [fadePx].
 */
private fun Modifier.liveStatusEdgeFade(
    colour: Color,
    thicknessPx: Float = 20f,
    fadePx: Float = 17f,
): Modifier = drawWithContent {
    drawContent()
    val transparent = colour.copy(alpha = 0f)
    val opaqueFraction = ((thicknessPx - fadePx) / thicknessPx).coerceIn(0f, 1f)
    // Outer edge → hold opaque, then fade inward to transparent.
    val fadeOutStops = arrayOf(
        0.0f to colour,
        opaqueFraction to colour,
        1.0f to transparent,
    )
    // Inward edge of a bottom/right strip → transparent, then opaque at the outer edge.
    val fadeInStops = arrayOf(
        0.0f to transparent,
        (1f - opaqueFraction) to colour,
        1.0f to colour,
    )

    // Top edge (opaque at y=0, transparent inward)
    drawRect(
        brush = Brush.verticalGradient(
            colorStops = fadeOutStops,
            startY = 0f,
            endY = thicknessPx,
        ),
        size = Size(size.width, thicknessPx),
    )
    // Bottom edge
    drawRect(
        brush = Brush.verticalGradient(
            colorStops = fadeInStops,
            startY = size.height - thicknessPx,
            endY = size.height,
        ),
        topLeft = Offset(0f, size.height - thicknessPx),
        size = Size(size.width, thicknessPx),
    )
    // Left edge
    drawRect(
        brush = Brush.horizontalGradient(
            colorStops = fadeOutStops,
            startX = 0f,
            endX = thicknessPx,
        ),
        size = Size(thicknessPx, size.height),
    )
    // Right edge
    drawRect(
        brush = Brush.horizontalGradient(
            colorStops = fadeInStops,
            startX = size.width - thicknessPx,
            endX = size.width,
        ),
        topLeft = Offset(size.width - thicknessPx, 0f),
        size = Size(thicknessPx, size.height),
    )
}
