package com.pocketagent.app.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.util.Log
import android.view.Display
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.Toast
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.pocketagent.app.R
import com.pocketagent.app.agent.AgentToolCall
import com.pocketagent.app.agent.BrainResult
import com.pocketagent.app.agent.DeviceActionBridge
import com.pocketagent.app.agent.LocalCommandParser
import com.pocketagent.app.agent.PendingApproval
import com.pocketagent.app.agent.RiskGatedToolExecutor
import com.pocketagent.app.agent.ToolCallParser
import com.pocketagent.app.agent.VoiceState
import com.pocketagent.app.ai.AgentBrainRouter
import com.pocketagent.app.ai.CloudRestClients
import com.pocketagent.app.ai.LocalLiteRtEngine
import com.pocketagent.app.ai.ModelProvider
import com.pocketagent.app.data.AgentPreferences
import com.pocketagent.app.data.AgentRuntimeState
import com.pocketagent.app.data.AgentSettings
import com.pocketagent.app.data.MemoryEntry
import com.pocketagent.app.data.MemoryVaultDb
import com.pocketagent.app.security.SecretVault
import com.pocketagent.app.voice.VoiceController
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import java.lang.ref.WeakReference
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.math.abs

/**
 * Hosts the floating bubble and expandable overlay panel, bridges voice/text
 * commands to the agent pipeline, and performs approved screen actions.
 */
class AgentAccessibilityService : AccessibilityService(), DeviceActionBridge {

    private lateinit var windowManager: WindowManager
    private var bubbleContainerView: FrameLayout? = null
    private var bubbleImageView: ImageView? = null
    private var bubbleRingDrawable: GradientDrawable? = null
    private var overlayComposeView: ComposeView? = null
    private var summaryComposeView: ComposeView? = null
    private var serviceLifecycleOwner: ServiceLifecycleOwner? = null

    private lateinit var bubbleParams: WindowManager.LayoutParams
    private lateinit var overlayParams: WindowManager.LayoutParams
    private lateinit var summaryParams: WindowManager.LayoutParams

    private val indexedNodes = mutableMapOf<Int, AccessibilityNodeInfo>()
    @Volatile private var currentPackage: String = ""
    @Volatile private var currentSettings: AgentSettings = AgentSettings()

    private val screenshotExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "Nexus-Screenshot").apply { isDaemon = true }
    }

    private val exceptionHandler = CoroutineExceptionHandler { _, throwable ->
        Log.e(TAG, "Uncaught coroutine exception handled safely", throwable)
        AgentRuntimeState.recordLog("Service", "internal", throwable.localizedMessage ?: "Error", isError = true)
    }

    private val serviceJob = SupervisorJob()
    private val serviceScope = CoroutineScope(Dispatchers.Main + serviceJob + exceptionHandler)

    private lateinit var preferences: AgentPreferences
    private lateinit var secretVault: SecretVault
    private lateinit var localEngine: LocalLiteRtEngine
    private lateinit var cloudRestClients: CloudRestClients
    private lateinit var brainRouter: AgentBrainRouter
    private lateinit var memoryDb: MemoryVaultDb
    private lateinit var toolExecutor: RiskGatedToolExecutor
    private var voiceController: VoiceController? = null

    private var onSingleTapHandler: (() -> Unit)? = null
    private var onDoubleTapHandler: (() -> Unit)? = null
    private var onExternalCommandHandler: ((String) -> Unit)? = null
    private var onVoiceStateHandler: ((VoiceState, String) -> Unit)? = null

    companion object {
        private const val TAG = "NexusAccessibility"
        private var serviceRef: WeakReference<AgentAccessibilityService>? = null

        fun isRunning(): Boolean = serviceRef?.get() != null

        fun dispatchExternalCommand(command: String): Boolean {
            val svc = serviceRef?.get() ?: return false
            svc.onExternalCommandHandler?.invoke(command) ?: return false
            return true
        }

        fun expandOverlayIfRunning(): Boolean {
            val svc = serviceRef?.get() ?: return false
            svc.triggerExpandOverlay()
            return true
        }

        fun resetBubblePosition(): Boolean {
            val svc = serviceRef?.get() ?: return false
            svc.resetBubbleToDefault()
            return true
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        serviceRef = WeakReference(this)
        AgentRuntimeState.setServiceConnected(true)

        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        preferences = AgentPreferences(this)
        secretVault = SecretVault(this)
        localEngine = LocalLiteRtEngine(this)
        cloudRestClients = CloudRestClients()
        brainRouter = AgentBrainRouter(localEngine, cloudRestClients, secretVault, preferences)
        memoryDb = MemoryVaultDb.get(this)

        serviceScope.launch {
            preferences.settingsFlow.collect { settings ->
                currentSettings = settings
                brainRouter.activeProvider = settings.activeProvider
                bubbleImageView?.alpha = settings.bubbleAlpha
            }
        }

        serviceLifecycleOwner = ServiceLifecycleOwner().apply {
            onCreate()
            onStart()
        }

        attachOverlayView()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val pkg = event?.packageName?.toString() ?: return
        if (pkg.isBlank() || pkg == packageName) return
        // Ignore soft keyboards & system chrome so currentPackage stays the real foreground app
        if (pkg == "com.android.systemui" || pkg.contains("inputmethod", ignoreCase = true) || pkg.endsWith(".ime")) {
            return
        }
        currentPackage = pkg
    }

    override fun onInterrupt() {
        voiceController?.stopListening()
    }

    override fun onDestroy() {
        serviceRef?.clear()
        serviceRef = null
        AgentRuntimeState.setServiceConnected(false)

        bubbleContainerView?.let { runCatching { windowManager.removeView(it) } }
        overlayComposeView?.let { runCatching { windowManager.removeView(it) } }
        summaryComposeView?.let { runCatching { windowManager.removeView(it) } }
        bubbleContainerView = null
        overlayComposeView = null
        summaryComposeView = null

        runCatching { voiceController?.destroy() }
        voiceController = null

        runCatching { screenshotExecutor.shutdownNow() }
        val engineToShutdown = if (::localEngine.isInitialized) localEngine else null
        if (engineToShutdown != null) {
            Thread({
                kotlinx.coroutines.runBlocking {
                    runCatching { engineToShutdown.shutdown() }
                }
            }, "Nexus-Engine-Shutdown").start()
        }

        serviceScope.cancel()
        serviceLifecycleOwner?.onDestroy()
        serviceLifecycleOwner = null
        super.onDestroy()
    }

    private fun attachOverlayView() {
        val owner = serviceLifecycleOwner ?: return
        val density = resources.displayMetrics.density
        val sizePx = (56 * density).toInt()
        val padPx = (4 * density).toInt()
        val touchSlop = ViewConfiguration.get(this).scaledTouchSlop

        var requestApprovalHandler: ((PendingApproval) -> Unit)? = null
        toolExecutor = RiskGatedToolExecutor(
            context = this,
            bridge = this,
            memoryDb = memoryDb,
            onSpeak = { text -> voiceController?.speak(text) },
            onRequestApproval = { approval ->
                // Always expand overlay so Tier-2 confirmation card is visible to the user
                triggerExpandOverlay()
                requestApprovalHandler?.invoke(approval)
            },
        )

        // 1. Floating Bubble (NO FLAG_KEEP_SCREEN_ON so battery isn't drained while idle)
        bubbleParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 24
            y = (resources.displayMetrics.heightPixels * 0.30f).toInt()
        }

        // 2. Expanded Overlay Panel
        overlayParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0
            y = (48 * density).toInt()
        }

        // 3. Compact Floating Status / Summary Card
        summaryParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            x = 0
            y = (52 * density).toInt()
        }

        val ringDrawable = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.argb(180, 18, 22, 34))
            setStroke((2.5f * density).toInt(), Color.argb(160, 99, 179, 237))
        }
        bubbleRingDrawable = ringDrawable

        val imgView = ImageView(this).apply {
            setImageResource(R.drawable.ic_nexus_logo)
            scaleType = ImageView.ScaleType.FIT_CENTER
            alpha = currentSettings.bubbleAlpha
            isClickable = false
            isFocusable = false
        }
        bubbleImageView = imgView

        val bubbleContainer = object : FrameLayout(this) {
            override fun performClick(): Boolean {
                super.performClick()
                return true
            }
        }.apply {
            background = ringDrawable
            setPadding(padPx, padPx, padPx, padPx)
            addView(imgView, FrameLayout.LayoutParams(sizePx, sizePx))
            isClickable = true
            isFocusable = true
            contentDescription = "Nexus Assistant bubble. Tap to speak, double-tap or long-press to open panel."
        }
        bubbleContainerView = bubbleContainer

        val gestureDetector = GestureDetector(
            this,
            object : GestureDetector.SimpleOnGestureListener() {
                override fun onDown(e: MotionEvent): Boolean = true

                override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                    onSingleTapHandler?.invoke()
                    return true
                }

                override fun onDoubleTap(e: MotionEvent): Boolean {
                    triggerExpandOverlay()
                    onDoubleTapHandler?.invoke()
                    return true
                }

                override fun onLongPress(e: MotionEvent) {
                    triggerExpandOverlay()
                    onDoubleTapHandler?.invoke()
                }
            },
        )

        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f
        var isDragging = false

        bubbleContainer.setOnTouchListener { v, event ->
            gestureDetector.onTouchEvent(event)
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = bubbleParams.x
                    initialY = bubbleParams.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    isDragging = false
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - initialTouchX
                    val dy = event.rawY - initialTouchY
                    if (!isDragging && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                        isDragging = true
                    }
                    if (isDragging) {
                        val maxX = (resources.displayMetrics.widthPixels - sizePx - padPx * 2).coerceAtLeast(0)
                        val maxY = (resources.displayMetrics.heightPixels - sizePx - padPx * 2).coerceAtLeast(0)
                        bubbleParams.x = (initialX + dx.toInt()).coerceIn(0, maxX)
                        bubbleParams.y = (initialY + dy.toInt()).coerceIn(0, maxY)
                        safeUpdateViewLayout(bubbleContainer, bubbleParams)
                    }
                    true
                }

                MotionEvent.ACTION_UP -> {
                    if (isDragging) {
                        // Snap softly to nearest horizontal edge for one-handed usability
                        val screenW = resources.displayMetrics.widthPixels
                        val bubbleW = sizePx + padPx * 2
                        val margin = (10 * density).toInt()
                        bubbleParams.x = if (bubbleParams.x + bubbleW / 2 < screenW / 2) {
                            margin
                        } else {
                            (screenW - bubbleW - margin).coerceAtLeast(0)
                        }
                        safeUpdateViewLayout(bubbleContainer, bubbleParams)
                        v.performClick()
                    }
                    isDragging = false
                    true
                }

                MotionEvent.ACTION_CANCEL -> {
                    isDragging = false
                    true
                }

                else -> false
            }
        }

        // Floating Summary / Status Card ComposeView
        var showSummaryCard: ((title: String, body: String, showActions: Boolean, autoHideMs: Long) -> Unit)? = null
        var hideSummaryCard: (() -> Unit)? = null

        val summaryView = ComposeView(this).apply {
            setViewTreeLifecycleOwner(owner)
            setViewTreeSavedStateRegistryOwner(owner)
            setViewTreeViewModelStoreOwner(owner)
            visibility = View.GONE

            setContent {
                val darkTheme = isSystemInDarkTheme()
                MaterialTheme(colorScheme = if (darkTheme) darkColorScheme() else lightColorScheme()) {
                    FloatingSummaryCard(
                        onClose = { visibility = View.GONE },
                        onInjectText = { text -> injectTextIntoFocusedField(text) },
                        onRegisterControls = { showFn, hideFn ->
                            showSummaryCard = showFn
                            hideSummaryCard = hideFn
                        },
                    )
                }
            }
        }
        summaryComposeView = summaryView

        onVoiceStateHandler = { state, message ->
            updateBubbleAppearance(state)
            AgentRuntimeState.setStatus(message)
            when (state) {
                VoiceState.IDLE -> {
                    summaryView.visibility = View.GONE
                    hideSummaryCard?.invoke()
                }
                VoiceState.LISTENING -> {
                    showSummaryCard?.invoke("Listening", message, false, 0L)
                    summaryView.visibility = View.VISIBLE
                }
                VoiceState.PROCESSING -> {
                    showSummaryCard?.invoke("Nexus", message, false, 0L)
                    summaryView.visibility = View.VISIBLE
                }
                VoiceState.ERROR -> {
                    showSummaryCard?.invoke("Voice Status", message, false, 4000L)
                    summaryView.visibility = View.VISIBLE
                    AgentRuntimeState.recordLog("Voice", "listen", message, isError = true)
                }
            }
        }

        // Full Overlay ComposeView
        val composeView = ComposeView(this).apply {
            setViewTreeLifecycleOwner(owner)
            setViewTreeSavedStateRegistryOwner(owner)
            setViewTreeViewModelStoreOwner(owner)
            visibility = View.GONE

            setContent {
                val darkTheme = isSystemInDarkTheme()
                MaterialTheme(colorScheme = if (darkTheme) darkColorScheme() else lightColorScheme()) {
                    AgentOverlayPanel(
                        preferences = preferences,
                        brainRouter = brainRouter,
                        memoryDb = memoryDb,
                        toolExecutor = toolExecutor,
                        serviceScope = serviceScope,
                        onCollapse = { triggerCollapseOverlay() },
                        onUpdateAlpha = { newAlpha ->
                            bubbleImageView?.alpha = newAlpha
                            serviceScope.launch { preferences.setBubbleAlpha(newAlpha) }
                        },
                        onSetGestureHandlers = { onSingleTap, onDoubleTap ->
                            onSingleTapHandler = onSingleTap
                            onDoubleTapHandler = onDoubleTap
                        },
                        onRegisterExternalCommand = { handler ->
                            onExternalCommandHandler = handler
                        },
                        onRequestApprovalCallback = { handler ->
                            requestApprovalHandler = handler
                        },
                        onScrapeTranscript = { scrapeSpatialTranscript() },
                        onGetForegroundPackage = { getForegroundPackage() },
                        onCaptureScreen = { captureScreenBitmap() },
                        onInjectText = { text -> injectTextIntoFocusedField(text) },
                        onStartVoice = { onFastMatch, onComplex ->
                            if (voiceController == null) {
                                voiceController = VoiceController(
                                    context = this@AgentAccessibilityService,
                                    onFastToolMatch = onFastMatch,
                                    onComplexTranscript = onComplex,
                                    onStateChange = { state, msg -> onVoiceStateHandler?.invoke(state, msg) },
                                    isTtsEnabled = { currentSettings.ttsEnabled },
                                    preferOffline = { currentSettings.preferOfflineSpeech },
                                )
                            }
                            voiceController?.startListening()
                        },
                        onSpeak = { text -> voiceController?.speak(text) },
                        onHideOverlayTemporarily = {
                            overlayComposeView?.visibility = View.GONE
                        },
                        onShowOverlayAgain = {
                            overlayComposeView?.visibility = View.VISIBLE
                        },
                        onShowSummary = { title, text, showActions, autoHideMs ->
                            showSummaryCard?.invoke(title, text, showActions, autoHideMs)
                            summaryComposeView?.visibility = View.VISIBLE
                        },
                        onHideSummary = {
                            hideSummaryCard?.invoke()
                            summaryComposeView?.visibility = View.GONE
                        },
                        onSetBubbleState = { state -> updateBubbleAppearance(state) },
                    )
                }
            }
        }
        overlayComposeView = composeView

        runCatching { windowManager.addView(bubbleContainer, bubbleParams) }
            .onFailure { Log.e(TAG, "Failed adding bubble view: ${it.message}", it) }
        runCatching { windowManager.addView(summaryView, summaryParams) }
            .onFailure { Log.e(TAG, "Failed adding summary view: ${it.message}", it) }
        runCatching { windowManager.addView(composeView, overlayParams) }
            .onFailure { Log.e(TAG, "Failed adding overlay view: ${it.message}", it) }
    }

    private fun updateBubbleAppearance(state: VoiceState) {
        val density = resources.displayMetrics.density
        val strokePx = (3f * density).toInt()
        val ring = bubbleRingDrawable ?: return
        val color = when (state) {
            VoiceState.IDLE -> Color.argb(160, 99, 179, 237)      // Soft blue
            VoiceState.LISTENING -> Color.argb(245, 244, 67, 54)   // Active red
            VoiceState.PROCESSING -> Color.argb(245, 255, 193, 7)  // Thinking amber
            VoiceState.ERROR -> Color.argb(235, 255, 87, 34)       // Error orange
        }
        ring.setStroke(strokePx, color)
        bubbleImageView?.alpha = if (state == VoiceState.IDLE) currentSettings.bubbleAlpha else 1.0f
    }

    private fun safeUpdateViewLayout(view: View, params: WindowManager.LayoutParams) {
        runCatching {
            if (view.isAttachedToWindow) {
                windowManager.updateViewLayout(view, params)
            }
        }.onFailure {
            Log.w(TAG, "updateViewLayout failed safely: ${it.message}")
        }
    }

    private fun resetBubbleToDefault() {
        val container = bubbleContainerView ?: return
        bubbleParams.x = 24
        bubbleParams.y = (resources.displayMetrics.heightPixels * 0.30f).toInt()
        container.visibility = View.VISIBLE
        safeUpdateViewLayout(container, bubbleParams)
    }

    private fun triggerExpandOverlay() {
        overlayParams.flags = WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
        overlayComposeView?.visibility = View.VISIBLE
        overlayComposeView?.let { safeUpdateViewLayout(it, overlayParams) }
        summaryComposeView?.visibility = View.GONE
    }

    private fun triggerCollapseOverlay() {
        overlayParams.flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        overlayComposeView?.visibility = View.GONE
        overlayComposeView?.let { safeUpdateViewLayout(it, overlayParams) }
        bubbleContainerView?.visibility = View.VISIBLE
        updateBubbleAppearance(VoiceState.IDLE)
    }

    fun scrapeSpatialTranscript(): String {
        val root = runCatching { rootInActiveWindow }.getOrNull() ?: return ""
        indexedNodes.clear()
        val screenWidth = resources.displayMetrics.widthPixels.coerceAtLeast(1)
        val lines = mutableListOf<String>()
        var nodeId = 1
        var visited = 0
        val maxNodes = 450
        val maxDepth = 24

        fun walk(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > maxDepth || visited >= maxNodes) return
            visited++
            val visible = runCatching { node.isVisibleToUser }.getOrDefault(false)
            if (!visible) return

            val textLabel = runCatching { node.text?.toString()?.trim() }.getOrNull()?.takeIf { it.isNotBlank() }
            val descLabel = runCatching { node.contentDescription?.toString()?.trim() }.getOrNull()?.takeIf { it.isNotBlank() }
            val label = textLabel ?: descLabel
            val interactive = runCatching { node.isClickable || node.isEditable }.getOrDefault(false)

            if (interactive && !label.isNullOrBlank()) {
                indexedNodes[nodeId] = node
            }

            if (!label.isNullOrBlank() && lines.size < 120) {
                val bounds = Rect()
                runCatching { node.getBoundsInScreen(bounds) }
                val centerX = (bounds.left + bounds.right) / 2f
                val side = when {
                    centerX < screenWidth * 0.42f -> "[Left]"
                    centerX > screenWidth * 0.58f -> "[Right]"
                    else -> "[UI]"
                }
                val idTag = if (interactive) "{#$nodeId} " else ""
                lines.add("$idTag$side $label")
                if (interactive) nodeId++
            }

            val count = runCatching { node.childCount }.getOrDefault(0)
            for (i in 0 until count) {
                if (visited >= maxNodes) break
                val child = runCatching { node.getChild(i) }.getOrNull()
                walk(child, depth + 1)
            }
        }

        walk(root, 0)
        return "App: ${currentPackage.ifBlank { "unknown" }}\n" + lines.joinToString("\n")
    }

    suspend fun captureScreenBitmap(): Bitmap? = suspendCancellableCoroutine { cont ->
        val completed = AtomicBoolean(false)
        fun resumeOnce(bmp: Bitmap?) {
            if (completed.compareAndSet(false, true) && cont.isActive) {
                cont.resume(bmp)
            }
        }
        runCatching {
            takeScreenshot(
                Display.DEFAULT_DISPLAY,
                screenshotExecutor,
                object : TakeScreenshotCallback {
                    override fun onSuccess(result: ScreenshotResult) {
                        val bmp = runCatching {
                            Bitmap.wrapHardwareBuffer(result.hardwareBuffer, result.colorSpace)
                                ?.copy(Bitmap.Config.ARGB_8888, false)
                        }.getOrNull()
                        runCatching { result.hardwareBuffer.close() }
                        resumeOnce(bmp)
                    }

                    override fun onFailure(errorCode: Int) {
                        Log.w(TAG, "takeScreenshot failed with errorCode=$errorCode")
                        resumeOnce(null)
                    }
                },
            )
        }.onFailure {
            Log.w(TAG, "takeScreenshot threw: ${it.message}")
            resumeOnce(null)
        }
    }

    override fun getForegroundPackage(): String = currentPackage

    override fun clickNodeById(tempId: Int): Boolean {
        val node = indexedNodes[tempId] ?: return false
        return runCatching { performClickOnNodeOrParent(node) }.getOrDefault(false)
    }

    override fun clickNodeByText(query: String): Boolean {
        val trimmed = query.trim()
        if (trimmed.isBlank()) return false
        val root = runCatching { rootInActiveWindow }.getOrNull() ?: return false

        // 1. Fast framework text search
        val directMatches = runCatching { root.findAccessibilityNodeInfosByText(trimmed) }.getOrNull().orEmpty()
        for (node in directMatches) {
            if (runCatching { node.isVisibleToUser && performClickOnNodeOrParent(node) }.getOrDefault(false)) {
                return true
            }
        }

        // 2. Fallback: contentDescription / fuzzy match
        fun search(node: AccessibilityNodeInfo?, depth: Int): AccessibilityNodeInfo? {
            if (node == null || depth > 24) return null
            val visible = runCatching { node.isVisibleToUser }.getOrDefault(false)
            if (visible) {
                val text = runCatching { node.text?.toString() }.getOrNull().orEmpty()
                val desc = runCatching { node.contentDescription?.toString() }.getOrNull().orEmpty()
                if (text.contains(trimmed, ignoreCase = true) || desc.contains(trimmed, ignoreCase = true)) {
                    return node
                }
            }
            val count = runCatching { node.childCount }.getOrDefault(0)
            for (i in 0 until count) {
                search(runCatching { node.getChild(i) }.getOrNull(), depth + 1)?.let { return it }
            }
            return null
        }

        val hit = search(root, 0) ?: return false
        return runCatching { performClickOnNodeOrParent(hit) }.getOrDefault(false)
    }

    private fun performClickOnNodeOrParent(node: AccessibilityNodeInfo): Boolean {
        var current: AccessibilityNodeInfo? = node
        var hops = 0
        while (current != null && hops < 5) {
            if (current.isClickable && current.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                return true
            }
            current = current.parent
            hops++
        }
        return node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    }

    override fun injectTextIntoFocusedField(text: String): Boolean {
        val targetRoot = findActiveAppWindowRoot() ?: return false
        val target = runCatching { targetRoot.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }.getOrNull()
            ?: findFirstEditable(targetRoot)
            ?: return false
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        return runCatching { target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args) }.getOrDefault(false)
    }

    private fun findActiveAppWindowRoot(): AccessibilityNodeInfo? {
        val active = runCatching { rootInActiveWindow }.getOrNull()
        if (active != null && active.packageName?.toString() != packageName) {
            return active
        }
        val appWindow = runCatching { windows }.getOrNull()
            ?.firstOrNull { win ->
                win.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION &&
                    win.root?.packageName?.toString() != packageName
            }
        return appWindow?.root ?: active
    }

    override fun scrollDown(): Boolean = performVerticalSwipe(startYRatio = 0.76f, endYRatio = 0.24f)
    override fun scrollUp(): Boolean = performVerticalSwipe(startYRatio = 0.28f, endYRatio = 0.78f)

    private fun performVerticalSwipe(startYRatio: Float, endYRatio: Float): Boolean {
        val h = resources.displayMetrics.heightPixels.toFloat()
        val w = resources.displayMetrics.widthPixels.toFloat()
        val path = Path().apply {
            moveTo(w * 0.5f, h * startYRatio)
            lineTo(w * 0.5f, h * endYRatio)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 320))
            .build()
        return runCatching { dispatchGesture(gesture, null, null) }.getOrDefault(false)
    }

    override fun triggerPixelCameraShutter(): Boolean {
        val root = runCatching { rootInActiveWindow }.getOrNull()
        if (root != null) {
            val shutterLabels = listOf("Take photo", "Shutter", "Capture", "Take picture")
            for (label in shutterLabels) {
                val hits = runCatching { root.findAccessibilityNodeInfosByText(label) }.getOrNull().orEmpty()
                for (node in hits) {
                    if (runCatching { performClickOnNodeOrParent(node) }.getOrDefault(false)) {
                        return true
                    }
                }
            }
            // Fallback search by resource ID containing "shutter"
            fun findShutterById(node: AccessibilityNodeInfo?, depth: Int): AccessibilityNodeInfo? {
                if (node == null || depth > 18) return null
                val id = runCatching { node.viewIdResourceName }.getOrNull().orEmpty()
                if (id.contains("shutter", ignoreCase = true) && node.isClickable) return node
                val count = runCatching { node.childCount }.getOrDefault(0)
                for (i in 0 until count) {
                    findShutterById(runCatching { node.getChild(i) }.getOrNull(), depth + 1)?.let { return it }
                }
                return null
            }
            findShutterById(root, 0)?.let { node ->
                if (runCatching { node.performAction(AccessibilityNodeInfo.ACTION_CLICK) }.getOrDefault(false)) {
                    return true
                }
            }
        }

        // Last resort: tap bottom-center shutter position
        val w = resources.displayMetrics.widthPixels.toFloat()
        val h = resources.displayMetrics.heightPixels.toFloat()
        val tap = Path().apply { moveTo(w * 0.5f, h * 0.86f) }
        return runCatching {
            dispatchGesture(
                GestureDescription.Builder()
                    .addStroke(GestureDescription.StrokeDescription(tap, 0, 70))
                    .build(),
                null,
                null,
            )
        }.getOrDefault(false)
    }

    override fun goHome(): Boolean = performGlobalAction(GLOBAL_ACTION_HOME)
    override fun goBack(): Boolean = performGlobalAction(GLOBAL_ACTION_BACK)
    override fun openRecents(): Boolean = performGlobalAction(GLOBAL_ACTION_RECENTS)
    override fun openNotificationsShade(): Boolean = performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
    override fun openQuickSettings(): Boolean = performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)
    override fun takeSystemScreenshot(): Boolean = performGlobalAction(GLOBAL_ACTION_TAKE_SCREENSHOT)
    override fun lockScreen(): Boolean = performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)

    override fun sendInlineNotificationReply(senderKey: String, replyText: String): Boolean =
        AgentNotificationListener.replyToSender(senderKey, replyText)

    private fun findFirstEditable(node: AccessibilityNodeInfo?, depth: Int = 0): AccessibilityNodeInfo? {
        if (node == null || depth > 24) return null
        if (runCatching { node.isEditable && node.isVisibleToUser }.getOrDefault(false)) return node
        val count = runCatching { node.childCount }.getOrDefault(0)
        for (i in 0 until count) {
            findFirstEditable(runCatching { node.getChild(i) }.getOrNull(), depth + 1)?.let { return it }
        }
        return null
    }
}

@Composable
fun FloatingSummaryCard(
    onClose: () -> Unit,
    onInjectText: (String) -> Boolean,
    onRegisterControls: (
        show: (title: String, body: String, showActions: Boolean, autoHideMs: Long) -> Unit,
        hide: () -> Unit,
    ) -> Unit,
) {
    var titleState by remember { mutableStateOf("Nexus") }
    var textState by remember { mutableStateOf("") }
    var showActionsState by remember { mutableStateOf(true) }
    var autoHideJob by remember { mutableStateOf<Job?>(null) }

    val coroutineScope = rememberCoroutineScope()
    val context = LocalContext.current

    LaunchedEffect(Unit) {
        onRegisterControls(
            { title, body, showActions, autoHideMs ->
                autoHideJob?.cancel()
                titleState = title
                textState = body
                showActionsState = showActions
                if (autoHideMs > 0L) {
                    autoHideJob = coroutineScope.launch {
                        delay(autoHideMs)
                        textState = ""
                        onClose()
                    }
                }
            },
            {
                autoHideJob?.cancel()
                textState = ""
                onClose()
            },
        )
    }

    if (textState.isNotBlank()) {
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp),
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.96f),
            ),
            elevation = CardDefaults.cardElevation(defaultElevation = 8.dp),
        ) {
            Column(modifier = Modifier.padding(12.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = titleState,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    IconButton(
                        onClick = {
                            autoHideJob?.cancel()
                            textState = ""
                            onClose()
                        },
                        modifier = Modifier.size(28.dp),
                    ) {
                        Text("✕", style = MaterialTheme.typography.titleSmall)
                    }
                }
                Spacer(modifier = Modifier.height(4.dp))
                Box(
                    modifier = Modifier
                        .heightIn(max = 160.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    Text(
                        text = textState,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                if (showActionsState) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TextButton(
                            onClick = {
                                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                clipboard.setPrimaryClip(ClipData.newPlainText("Nexus", textState))
                                Toast.makeText(context, "Copied", Toast.LENGTH_SHORT).show()
                            },
                        ) {
                            Text("Copy")
                        }
                        Spacer(modifier = Modifier.width(4.dp))
                        Button(
                            onClick = {
                                coroutineScope.launch {
                                    autoHideJob?.cancel()
                                    val copyToInject = textState
                                    textState = ""
                                    onClose()
                                    delay(220)
                                    val injected = onInjectText(copyToInject)
                                    Toast.makeText(
                                        context,
                                        if (injected) "Injected into field" else "No editable field focused",
                                        Toast.LENGTH_SHORT,
                                    ).show()
                                }
                            },
                        ) {
                            Text("Inject")
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun AgentOverlayPanel(
    preferences: AgentPreferences,
    brainRouter: AgentBrainRouter,
    memoryDb: MemoryVaultDb,
    toolExecutor: RiskGatedToolExecutor,
    serviceScope: CoroutineScope,
    onCollapse: () -> Unit,
    onUpdateAlpha: (Float) -> Unit,
    onSetGestureHandlers: (() -> Unit, () -> Unit) -> Unit,
    onRegisterExternalCommand: ((String) -> Unit) -> Unit,
    onRequestApprovalCallback: ((PendingApproval) -> Unit) -> Unit,
    onScrapeTranscript: () -> String,
    onGetForegroundPackage: () -> String,
    onCaptureScreen: suspend () -> Bitmap?,
    onInjectText: (String) -> Boolean,
    onStartVoice: ((AgentToolCall, String) -> Unit, (String) -> Unit) -> Unit,
    onSpeak: (String) -> Unit,
    onHideOverlayTemporarily: () -> Unit,
    onShowOverlayAgain: () -> Unit,
    onShowSummary: (title: String, body: String, showActions: Boolean, autoHideMs: Long) -> Unit,
    onHideSummary: () -> Unit,
    onSetBubbleState: (VoiceState) -> Unit,
) {
    val settings by preferences.settingsFlow.collectAsState(initial = AgentSettings())
    var bubbleAlpha by remember(settings.bubbleAlpha) { mutableFloatStateOf(settings.bubbleAlpha) }
    var userPrompt by remember { mutableStateOf("") }
    var responseText by remember { mutableStateOf("") }
    var isLoading by remember { mutableStateOf(false) }
    var activeJob by remember { mutableStateOf<Job?>(null) }
    var pendingApproval by remember { mutableStateOf<PendingApproval?>(null) }

    var cachedTranscript by remember { mutableStateOf("") }
    var cachedPackage by remember { mutableStateOf("") }

    val context = LocalContext.current

    val executeToolAndReport: suspend (AgentToolCall, String, Boolean) -> Unit = { call, spokenSource, fromVoice ->
        if (call.tool == "dismiss_overlay") {
            onHideSummary()
            onCollapse()
            onSetBubbleState(VoiceState.IDLE)
        } else {
            onSetBubbleState(VoiceState.PROCESSING)
            val result = toolExecutor.dispatch(call)
            val clean = result.replace("**", "")
            responseText = clean
            AgentRuntimeState.recordLog(
                source = if (fromVoice) "Voice-Fast" else "Local",
                command = spokenSource,
                result = clean,
            )

            val autoCollapseTools = setOf(
                "open_app", "open_settings", "take_photo_timer", "close_camera_timer",
                "open_maps", "web_search", "dial_number", "draft_calendar_event",
                "set_timer", "set_alarm", "create_keep_note", "go_home", "go_back",
                "open_recents", "open_notifications", "open_quick_settings", "take_screenshot",
            )
            val awaitingApproval = call.tool in setOf("click_node", "click_text", "send_notification_reply", "lock_screen_timer")

            if (!awaitingApproval) {
                if (call.tool in autoCollapseTools) {
                    onCollapse()
                }
                val isShortFeedback = clean.length < 90 &&
                    call.tool !in setOf("search_memory", "list_memories", "read_notifications", "get_latest_otp", "get_device_status", "read_clipboard")
                onShowSummary(
                    "Nexus",
                    clean,
                    !isShortFeedback,
                    if (isShortFeedback) 4500L else 0L,
                )
                onSpeak(clean)
                onSetBubbleState(VoiceState.IDLE)
            }
        }
    }

    val runAutonomousAgentLoop: (String, Boolean) -> Unit = { rawGoal, fromVoice ->
        val userGoal = rawGoal.trim()
        if (userGoal.isNotEmpty()) {
            // Fast 100% offline path FIRST — works with zero model & zero network
            val localMatch = LocalCommandParser.parse(userGoal)
            if (localMatch != null) {
                activeJob?.cancel()
                activeJob = serviceScope.launch {
                    isLoading = true
                    try {
                        executeToolAndReport(localMatch, userGoal, fromVoice)
                    } finally {
                        isLoading = false
                    }
                }
            } else {
                activeJob?.cancel()
                isLoading = true
                onHideSummary()
                onSetBubbleState(VoiceState.PROCESSING)
                onShowSummary("Nexus", "Thinking...", false, 0L)

                activeJob = serviceScope.launch {
                    try {
                        val history = mutableListOf<String>()
                        val maxSteps = 5
                        var step = 1
                        var finalSummary = ""
                        var hadError = false

                        val sysPrompt = """
                            You are Nexus, an autonomous Android on-device assistant.
                            Available tools (output ONLY JSON when calling a tool):
                            {"tool": "<name>", "args": {"<arg>": "<value>"}}
                            Tools:
                            - open_app(name)
                            - open_settings(section)
                            - create_keep_note(title, content)
                            - open_maps(query)
                            - web_search(query)
                            - dial_number(number)
                            - draft_calendar_event(title, location)
                            - set_timer(seconds, label)
                            - set_alarm(hour, minute, label)
                            - toggle_flashlight(enabled)
                            - adjust_volume(direction: up|down|mute|unmute)
                            - take_photo_timer(seconds)
                            - close_camera_timer(seconds)
                            - take_screenshot()
                            - get_device_status()
                            - read_notifications()
                            - get_latest_otp()
                            - send_notification_reply(sender_key, message)
                            - save_memory(tag, content)
                            - search_memory(query)
                            - list_memories()
                            - copy_to_clipboard(text)
                            - read_clipboard()
                            - scroll_down(), scroll_up(), go_home(), go_back()
                            - click_node(node_id), click_text(text), inject_text(text)
                            - dismiss_overlay()
                            When done or if no tool is needed, output JSON:
                            {"tool": "finish", "args": {"summary": "<concise plain text answer>"}}
                        """.trimIndent()

                        while (step <= maxSteps) {
                            val freshTranscript = onScrapeTranscript()
                            val pkg = onGetForegroundPackage()
                            val fullPrompt = buildString {
                                appendLine("Goal: $userGoal")
                                appendLine("Foreground App: $pkg")
                                appendLine("Step $step of $maxSteps")
                                if (freshTranscript.isNotBlank()) {
                                    appendLine("Screen Context:")
                                    appendLine(freshTranscript)
                                }
                                if (history.isNotEmpty()) {
                                    appendLine("Action History:")
                                    history.forEach { appendLine(it) }
                                }
                            }

                            val brainResult = brainRouter.generateResult(sysPrompt, fullPrompt)
                            when (brainResult) {
                                is BrainResult.Error -> {
                                    finalSummary = brainResult.message
                                    hadError = true
                                    break
                                }

                                is BrainResult.Success -> {
                                    val parsedCall = ToolCallParser.extract(brainResult.text)
                                    if (parsedCall == null) {
                                        finalSummary = brainResult.text.replace("**", "")
                                        break
                                    }
                                    when (parsedCall.tool) {
                                        "finish" -> {
                                            finalSummary = parsedCall.args["summary"] ?: brainResult.text
                                            break
                                        }
                                        "dismiss_overlay" -> {
                                            onHideSummary()
                                            onCollapse()
                                            onSetBubbleState(VoiceState.IDLE)
                                            return@launch
                                        }
                                        else -> {
                                            val res = toolExecutor.dispatch(parsedCall)
                                            history.add("Step $step [${parsedCall.tool}]: $res")
                                            if (res.startsWith("Awaiting your approval")) {
                                                finalSummary = res
                                                break
                                            }
                                            if (step == maxSteps) {
                                                finalSummary = "Completed steps:\n${history.joinToString("\n")}"
                                            } else {
                                                delay(1100)
                                            }
                                            step++
                                        }
                                    }
                                }
                            }
                        }

                        val clean = finalSummary.replace("**", "").ifBlank { "Done." }
                        responseText = clean
                        AgentRuntimeState.recordLog(
                            source = if (fromVoice) "Voice-AI" else settings.activeProvider.name,
                            command = userGoal,
                            result = clean,
                            isError = hadError,
                        )
                        onShowSummary("Nexus", clean, !hadError, if (hadError) 6000L else 0L)
                        onSpeak(clean)
                        onSetBubbleState(if (hadError) VoiceState.ERROR else VoiceState.IDLE)
                    } catch (err: Exception) {
                        val msg = "Agent error: ${err.localizedMessage ?: err::class.java.simpleName}"
                        responseText = msg
                        AgentRuntimeState.recordLog("Agent", userGoal, msg, isError = true)
                        onShowSummary("Nexus Error", msg, false, 6000L)
                        onSetBubbleState(VoiceState.ERROR)
                    } finally {
                        isLoading = false
                    }
                }
            }
        }
    }

    LaunchedEffect(Unit) {
        onRequestApprovalCallback { approval ->
            pendingApproval = approval
        }

        onRegisterExternalCommand { cmd ->
            userPrompt = cmd
            runAutonomousAgentLoop(cmd, false)
        }

        onSetGestureHandlers(
            // Single Tap: Voice execution + live status pill
            {
                cachedTranscript = onScrapeTranscript()
                cachedPackage = onGetForegroundPackage()
                onStartVoice(
                    { fastToolCall, spoken ->
                        serviceScope.launch {
                            executeToolAndReport(fastToolCall, spoken, true)
                        }
                    },
                    { spokenText ->
                        userPrompt = spokenText
                        runAutonomousAgentLoop(spokenText, true)
                    },
                )
            },
            // Double Tap / Long Press: Expand overlay panel
            {
                cachedTranscript = onScrapeTranscript()
                cachedPackage = onGetForegroundPackage()
            },
        )
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(8.dp),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 10.dp),
    ) {
        Column(
            modifier = Modifier
                .padding(14.dp)
                .fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Nexus Agent",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (isLoading) {
                        TextButton(
                            onClick = {
                                activeJob?.cancel()
                                isLoading = false
                                onSetBubbleState(VoiceState.IDLE)
                                onHideSummary()
                            },
                        ) {
                            Text("Stop", color = MaterialTheme.colorScheme.error)
                        }
                    }
                    TextButton(onClick = onCollapse) {
                        Text("Close")
                    }
                }
            }

            // Provider switcher (persisted via DataStore)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ModelProvider.entries.forEach { provider ->
                    FilterChip(
                        selected = settings.activeProvider == provider,
                        onClick = {
                            serviceScope.launch { preferences.setActiveProvider(provider) }
                        },
                        label = { Text(provider.name) },
                    )
                }
            }

            // Bubble Opacity controls
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Bubble:", style = MaterialTheme.typography.labelSmall)
                listOf(0.35f to "35%", 0.72f to "72%", 1.0f to "100%").forEach { (alpha, label) ->
                    FilterChip(
                        selected = abs(bubbleAlpha - alpha) < 0.05f,
                        onClick = {
                            bubbleAlpha = alpha
                            onUpdateAlpha(alpha)
                        },
                        label = { Text(label) },
                    )
                }
            }

            // Prompt input + Mic + Send
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                OutlinedTextField(
                    value = userPrompt,
                    onValueChange = { userPrompt = it },
                    modifier = Modifier.weight(1f),
                    placeholder = { Text("Ask or command...") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(
                        onSend = {
                            val p = userPrompt
                            userPrompt = ""
                            runAutonomousAgentLoop(p, false)
                        },
                    ),
                )
                IconButton(
                    onClick = {
                        onStartVoice(
                            { fastToolCall, spoken ->
                                serviceScope.launch {
                                    executeToolAndReport(fastToolCall, spoken, true)
                                }
                            },
                            { transcript ->
                                userPrompt = transcript
                                runAutonomousAgentLoop(transcript, true)
                            },
                        )
                    },
                ) {
                    Text("🎤")
                }
                Button(
                    onClick = {
                        val p = userPrompt
                        userPrompt = ""
                        runAutonomousAgentLoop(p, false)
                    },
                ) {
                    Text("Go")
                }
            }

            // Scrollable quick-action chips
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                SuggestionChip(
                    onClick = { runAutonomousAgentLoop("Summarize the key information visible on screen.", false) },
                    label = { Text("Summarize") },
                )
                SuggestionChip(
                    onClick = { runAutonomousAgentLoop("Suggest 3 short, context-aware reply ideas for this screen.", false) },
                    label = { Text("Replies") },
                )
                SuggestionChip(
                    onClick = {
                        if (isLoading) return@SuggestionChip
                        isLoading = true
                        onSetBubbleState(VoiceState.PROCESSING)
                        activeJob = serviceScope.launch {
                            try {
                                onHideOverlayTemporarily()
                                delay(260)
                                val bitmap = onCaptureScreen()
                                onShowOverlayAgain()
                                if (bitmap == null) {
                                    responseText = "Could not capture screen right now. Try again."
                                    onSetBubbleState(VoiceState.ERROR)
                                    return@launch
                                }
                                val res = brainRouter.generateResult(
                                    "Analyze the provided screen image concisely and highlight actionable details.",
                                    "Analyze this screenshot.",
                                    screenshot = bitmap,
                                )
                                when (res) {
                                    is BrainResult.Success -> {
                                        responseText = res.text.replace("**", "")
                                        AgentRuntimeState.recordLog("Vision-${res.providerUsed}", "Visual Scan", responseText)
                                        onShowSummary("Visual Scan", responseText, true, 0L)
                                        onSetBubbleState(VoiceState.IDLE)
                                    }
                                    is BrainResult.Error -> {
                                        responseText = res.message
                                        AgentRuntimeState.recordLog("Vision", "Visual Scan", res.message, isError = true)
                                        onSetBubbleState(VoiceState.ERROR)
                                    }
                                }
                            } finally {
                                onShowOverlayAgain()
                                isLoading = false
                            }
                        }
                    },
                    label = { Text("Visual Scan") },
                )
                SuggestionChip(
                    onClick = {
                        serviceScope.launch {
                            val snippet = onScrapeTranscript().ifBlank { cachedTranscript }.take(600)
                            if (snippet.isBlank()) {
                                responseText = "Nothing readable on screen to save."
                            } else {
                                memoryDb.memoryDao().insert(
                                    MemoryEntry(
                                        tag = "screen",
                                        content = snippet,
                                        sourceApp = onGetForegroundPackage().ifBlank { cachedPackage.ifBlank { "Screen" } },
                                    ),
                                )
                                AgentRuntimeState.notifyMemoryChanged()
                                responseText = "Saved screen context to Local Memory Vault."
                            }
                            onShowSummary("Nexus", responseText, false, 3500L)
                        }
                    },
                    label = { Text("Remember") },
                )
                SuggestionChip(
                    onClick = { runAutonomousAgentLoop("device status", false) },
                    label = { Text("Status") },
                )
                SuggestionChip(
                    onClick = { runAutonomousAgentLoop("latest otp", false) },
                    label = { Text("OTP") },
                )
                SuggestionChip(
                    onClick = { runAutonomousAgentLoop("read notifications", false) },
                    label = { Text("Notifs") },
                )
                SuggestionChip(
                    onClick = { runAutonomousAgentLoop("go back", false) },
                    label = { Text("Back") },
                )
                SuggestionChip(
                    onClick = { runAutonomousAgentLoop("go home", false) },
                    label = { Text("Home") },
                )
                SuggestionChip(
                    onClick = { runAutonomousAgentLoop("take a photo in 3 seconds", false) },
                    label = { Text("Photo 3s") },
                )
                SuggestionChip(
                    onClick = { runAutonomousAgentLoop("set timer for 5 minutes", false) },
                    label = { Text("Timer 5m") },
                )
                SuggestionChip(
                    onClick = { runAutonomousAgentLoop("open wifi settings", false) },
                    label = { Text("Wi-Fi") },
                )
                SuggestionChip(
                    onClick = { runAutonomousAgentLoop("mute", false) },
                    label = { Text("Mute") },
                )
            }

            // Tier-2 Approval Gate Card
            pendingApproval?.let { approval ->
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = "Approval Required",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                        )
                        Text(
                            text = approval.summary,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            TextButton(
                                onClick = {
                                    approval.onDeny()
                                    pendingApproval = null
                                    onSetBubbleState(VoiceState.IDLE)
                                },
                            ) {
                                Text("Cancel")
                            }
                            Button(
                                onClick = {
                                    serviceScope.launch {
                                        val res = approval.onApprove()
                                        responseText = res.replace("**", "")
                                        AgentRuntimeState.recordLog("Approved", approval.call.tool, responseText)
                                        pendingApproval = null
                                        onShowSummary("Nexus", responseText, false, 3500L)
                                        onSetBubbleState(VoiceState.IDLE)
                                    }
                                },
                            ) {
                                Text("Approve")
                            }
                        }
                    }
                }
            }

            // Response / Progress Area
            if (isLoading) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.5.dp)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Working...", style = MaterialTheme.typography.bodySmall)
                }
            } else if (responseText.isNotBlank()) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                ) {
                    Column(
                        modifier = Modifier
                            .padding(12.dp)
                            .fillMaxWidth(),
                    ) {
                        Box(
                            modifier = Modifier
                                .heightIn(max = 160.dp)
                                .verticalScroll(rememberScrollState()),
                        ) {
                            Text(
                                text = responseText,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            TextButton(
                                onClick = {
                                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                    clipboard.setPrimaryClip(ClipData.newPlainText("Nexus", responseText))
                                    Toast.makeText(context, "Copied", Toast.LENGTH_SHORT).show()
                                },
                            ) {
                                Text("Copy")
                            }
                            Spacer(modifier = Modifier.width(6.dp))
                            Button(
                                onClick = {
                                    serviceScope.launch {
                                        val copyText = responseText
                                        onCollapse()
                                        delay(220)
                                        val injected = onInjectText(copyText)
                                        Toast.makeText(
                                            context,
                                            if (injected) "Injected into field" else "No editable field focused",
                                            Toast.LENGTH_SHORT,
                                        ).show()
                                    }
                                },
                            ) {
                                Text("Inject")
                            }
                        }
                    }
                }
            }
        }
    }
}

private class ServiceLifecycleOwner : LifecycleOwner, SavedStateRegistryOwner, ViewModelStoreOwner {
    private val lifecycleRegistry = LifecycleRegistry(this)
    private val savedStateRegistryController = SavedStateRegistryController.create(this)
    private val store = ViewModelStore()

    override val lifecycle: Lifecycle get() = lifecycleRegistry
    override val savedStateRegistry: SavedStateRegistry get() = savedStateRegistryController.savedStateRegistry
    override val viewModelStore: ViewModelStore get() = store

    fun onCreate() {
        savedStateRegistryController.performRestore(null)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
    }

    fun onStart() {
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
    }

    fun onDestroy() {
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
        store.clear()
    }
}
