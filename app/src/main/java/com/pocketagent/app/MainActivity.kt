package com.pocketagent.app

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.provider.Settings
import android.speech.SpeechRecognizer
import android.view.accessibility.AccessibilityManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.pocketagent.app.agent.AgentLogEntry
import com.pocketagent.app.agent.BrainResult
import com.pocketagent.app.agent.DeviceActionBridge
import com.pocketagent.app.agent.LocalCommandParser
import com.pocketagent.app.agent.RiskGatedToolExecutor
import com.pocketagent.app.ai.AgentBrainRouter
import com.pocketagent.app.ai.CatalogModel
import com.pocketagent.app.ai.CloudRestClients
import com.pocketagent.app.ai.CompatibilityLevel
import com.pocketagent.app.ai.DeviceHardwareSpecs
import com.pocketagent.app.ai.LocalLiteRtEngine
import com.pocketagent.app.ai.ModelCatalog
import com.pocketagent.app.ai.ModelCompatibility
import com.pocketagent.app.ai.ModelDownloadManager
import com.pocketagent.app.ai.ModelDownloadState
import com.pocketagent.app.ai.ModelProvider
import com.pocketagent.app.data.AgentPreferences
import com.pocketagent.app.data.AgentRuntimeState
import com.pocketagent.app.data.AgentSettings
import com.pocketagent.app.data.MemoryEntry
import com.pocketagent.app.data.MemoryVaultDb
import com.pocketagent.app.security.SecretVault
import com.pocketagent.app.service.AgentAccessibilityService
import com.pocketagent.app.service.AgentNotificationListener
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class DashboardTab(val label: String) {
    HOME("Home"),
    MODELS("Models"),
    SETTINGS("Settings"),
    LOGS("Logs"),
}

private enum class LogFilter(val label: String) {
    ALL("All"),
    ERRORS("Errors"),
    VOICE("Voice"),
    MODEL("Model"),
    ACTIONS("Actions"),
}

/**
 * Main dashboard activity organized into Home, Models, Settings, and Logs tabs.
 * Shares a single LocalLiteRtEngine instance with AgentAccessibilityService so
 * model warm-up persists for the floating overlay.
 */
class MainActivity : ComponentActivity() {

    private lateinit var secretVault: SecretVault
    private lateinit var memoryDb: MemoryVaultDb
    private lateinit var preferences: AgentPreferences
    private lateinit var localEngine: LocalLiteRtEngine
    private lateinit var brainRouter: AgentBrainRouter

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        secretVault = SecretVault(this)
        memoryDb = MemoryVaultDb.get(this)
        preferences = AgentPreferences(this)
        localEngine = LocalLiteRtEngine.getShared(this)
        brainRouter = AgentBrainRouter(localEngine, CloudRestClients(), secretVault, preferences)

        setContent {
            val darkTheme = isSystemInDarkTheme()
            MaterialTheme(colorScheme = if (darkTheme) darkColorScheme() else lightColorScheme()) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background,
                ) {
                    PocketAgentHomeScreen(
                        secretVault = secretVault,
                        memoryDb = memoryDb,
                        preferences = preferences,
                        localEngine = localEngine,
                        brainRouter = brainRouter,
                        onOpenAccessibilitySettings = {
                            runCatching {
                                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                            }
                        },
                        onOpenNotificationSettings = {
                            runCatching {
                                startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                            }
                        },
                        onOpenAppSettings = {
                            runCatching {
                                startActivity(
                                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                                        data = Uri.fromParts("package", packageName, null)
                                    },
                                )
                            }
                        },
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PocketAgentHomeScreen(
    secretVault: SecretVault,
    memoryDb: MemoryVaultDb,
    preferences: AgentPreferences,
    localEngine: LocalLiteRtEngine,
    brainRouter: AgentBrainRouter,
    onOpenAccessibilitySettings: () -> Unit,
    onOpenNotificationSettings: () -> Unit,
    onOpenAppSettings: () -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val coroutineScope = rememberCoroutineScope()

    val settings by preferences.settingsFlow.collectAsState(initial = AgentSettings())
    val requireApprovalState = rememberUpdatedState(settings.requireSensitiveApproval)
    val serviceConnected by AgentRuntimeState.serviceConnected.collectAsState()
    val notifConnected by AgentRuntimeState.notificationListenerConnected.collectAsState()
    val logs by AgentRuntimeState.logs.collectAsState()
    val memoryVersion by AgentRuntimeState.memoryVersion.collectAsState()
    val downloadState by ModelDownloadManager.state.collectAsState()

    var selectedTab by rememberSaveable { mutableStateOf(DashboardTab.HOME) }
    var refreshTick by remember { mutableIntStateOf(0) }
    var micGranted by remember { mutableStateOf(hasPermission(context, Manifest.permission.RECORD_AUDIO)) }
    var notifPostGranted by remember {
        mutableStateOf(
            Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                hasPermission(context, Manifest.permission.POST_NOTIFICATIONS),
        )
    }
    var accessibilityEnabled by remember { mutableStateOf(isAccessibilityEnabled(context)) }
    var notifListenerEnabled by remember { mutableStateOf(isNotificationListenerEnabled(context)) }
    var onDeviceSpeechAvailable by remember {
        mutableStateOf(runCatching { SpeechRecognizer.isOnDeviceRecognitionAvailable(context) }.getOrDefault(false))
    }

    var geminiKey by remember { mutableStateOf("") }
    var openAiKey by remember { mutableStateOf("") }
    var recentNotes by remember { mutableStateOf<List<MemoryEntry>>(emptyList()) }
    var newNoteText by remember { mutableStateOf("") }
    var testCommand by remember { mutableStateOf("") }
    var testOutput by remember { mutableStateOf("") }
    var isTesting by remember { mutableStateOf(false) }
    var isImportingModel by remember { mutableStateOf(false) }
    var modelInfoText by remember { mutableStateOf("Checking...") }
    var warmingUpModelId by remember { mutableStateOf<String?>(null) }
    var warmupStatusText by remember { mutableStateOf("") }
    var warmupIsError by remember { mutableStateOf(false) }
    var selectedLogFilter by rememberSaveable { mutableStateOf(LogFilter.ALL) }
    var logSearchQuery by rememberSaveable { mutableStateOf("") }

    val errorCount = remember(logs) { logs.count { it.isError } }

    val deviceSpecs = remember(refreshTick) { DeviceHardwareSpecs.inspect(context) }
    val sortedCatalog = remember(deviceSpecs) {
        ModelCatalog.models
            .map { model -> model to ModelCatalog.evaluateCompatibility(model, deviceSpecs) }
            .sortedWith(compareBy({ it.second.level.ordinal }, { it.first.sizeBytes }))
    }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) { grants ->
        micGranted = grants[Manifest.permission.RECORD_AUDIO] == true ||
            hasPermission(context, Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notifPostGranted = grants[Manifest.permission.POST_NOTIFICATIONS] == true ||
                hasPermission(context, Manifest.permission.POST_NOTIFICATIONS)
        }
        Toast.makeText(
            context,
            if (micGranted) "Microphone ready!" else "Mic permission denied. Voice commands need it.",
            Toast.LENGTH_SHORT,
        ).show()
    }

    val modelPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            isImportingModel = true
            coroutineScope.launch {
                val importResult = importModelFile(context, uri)
                isImportingModel = false
                importResult.onSuccess { fileName ->
                    preferences.setLocalModelFileName(fileName)
                    AgentRuntimeState.recordLog("Model", "Import $fileName", "Imported to local app storage.")
                    refreshTick++
                    Toast.makeText(context, "Imported $fileName", Toast.LENGTH_LONG).show()
                }.onFailure { err ->
                    val msg = err.localizedMessage ?: "Import failed"
                    AgentRuntimeState.recordLog("Model", "Import file", msg, isError = true)
                    Toast.makeText(context, "Import failed: $msg", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                micGranted = hasPermission(context, Manifest.permission.RECORD_AUDIO)
                accessibilityEnabled = isAccessibilityEnabled(context)
                notifListenerEnabled = isNotificationListenerEnabled(context)
                onDeviceSpeechAvailable = runCatching {
                    SpeechRecognizer.isOnDeviceRecognitionAvailable(context)
                }.getOrDefault(false)
                refreshTick++
            }
        }
        val a11yManager = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
        val a11yListener = AccessibilityManager.AccessibilityStateChangeListener {
            accessibilityEnabled = isAccessibilityEnabled(context)
            refreshTick++
        }
        a11yManager?.addAccessibilityStateChangeListener(a11yListener)
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            a11yManager?.removeAccessibilityStateChangeListener(a11yListener)
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    LaunchedEffect(refreshTick, memoryVersion, settings.localModelFileName) {
        geminiKey = secretVault.getSecret(SecretVault.KEY_GEMINI).orEmpty()
        openAiKey = secretVault.getSecret(SecretVault.KEY_OPENAI).orEmpty()
        recentNotes = memoryDb.memoryDao().recent()
        val info = localEngine.getModelInfo(settings.localModelFileName)
        modelInfoText = if (info != null) {
            val backend = info.backendName?.let { " • Loaded on $it" }.orEmpty()
            "${info.name} (${ModelCatalog.formatBytes(info.sizeBytes)})$backend"
        } else {
            "No .litertlm model installed (offline commands still work)"
        }
    }

    fun activateAndWarmUp(modelId: String, fileName: String) {
        coroutineScope.launch {
            preferences.setLocalModelFileName(fileName)
            preferences.setActiveProvider(ModelProvider.LOCAL)
            warmingUpModelId = modelId
            warmupIsError = false
            warmupStatusText = "Loading $fileName..."
            val loaded = runCatching {
                localEngine.ensureLoaded(fileName, settings.preferGpuForLocalModel)
            }.getOrDefault(false)
            val info = localEngine.getModelInfo(fileName)
            warmingUpModelId = null
            if (loaded) {
                val backend = info?.backendName ?: "CPU"
                warmupIsError = false
                warmupStatusText = "$fileName ready on $backend"
                AgentRuntimeState.recordLog("Model", "Warm up $fileName", "Ready on $backend")
                Toast.makeText(context, "Model ready on $backend!", Toast.LENGTH_SHORT).show()
            } else {
                val err = localEngine.lastError ?: "Could not initialize model on this device."
                warmupIsError = true
                warmupStatusText = err
                Toast.makeText(
                    context,
                    err.lineSequence().firstOrNull() ?: "Model load failed",
                    Toast.LENGTH_LONG,
                ).show()
            }
            refreshTick++
        }
    }

    val dashboardExecutor = remember {
        val noopBridge = object : DeviceActionBridge {
            override fun getForegroundPackage(): String = context.packageName
            override fun clickNodeById(tempId: Int): Boolean = false
            override fun clickNodeByText(query: String): Boolean = false
            override fun injectTextIntoFocusedField(text: String): Boolean = false
            override fun scrollDown(): Boolean = false
            override fun scrollUp(): Boolean = false
            override fun triggerPixelCameraShutter(): Boolean = false
            override fun goHome(): Boolean = false
            override fun goBack(): Boolean = false
            override fun openRecents(): Boolean = false
            override fun openNotificationsShade(): Boolean = false
            override fun openQuickSettings(): Boolean = false
            override fun takeSystemScreenshot(): Boolean = false
            override fun lockScreen(): Boolean = false
            override fun sendInlineNotificationReply(senderKey: String, replyText: String): Boolean =
                AgentNotificationListener.replyToSender(senderKey, replyText)
        }
        RiskGatedToolExecutor(
            context = context,
            bridge = noopBridge,
            memoryDb = memoryDb,
            onSpeak = {},
            onRequestApproval = { approval ->
                testOutput = "Requires live overlay approval: ${approval.summary}"
            },
            requireSensitiveApproval = { requireApprovalState.value },
        )
    }

    fun runDashboardCommand(raw: String) {
        val cmd = raw.trim()
        if (cmd.isEmpty()) return
        if (AgentAccessibilityService.dispatchExternalCommand(cmd)) {
            testOutput = "Sent to active Nexus Overlay: \"$cmd\""
            return
        }
        isTesting = true
        coroutineScope.launch {
            try {
                val localCall = LocalCommandParser.parse(cmd)
                if (localCall != null) {
                    val res = dashboardExecutor.dispatch(localCall)
                    testOutput = "[Local] $res"
                    AgentRuntimeState.recordLog("Dashboard-Local", cmd, res)
                } else {
                    when (val brain = brainRouter.generateResult("You are Nexus, a concise Android assistant.", cmd)) {
                        is BrainResult.Success -> {
                            testOutput = "[${brain.providerUsed}] ${brain.text}"
                            AgentRuntimeState.recordLog("Dashboard-${brain.providerUsed}", cmd, brain.text)
                        }
                        is BrainResult.Error -> {
                            testOutput = brain.message
                            AgentRuntimeState.recordLog("Dashboard", cmd, brain.message, isError = true)
                        }
                    }
                }
            } finally {
                isTesting = false
            }
        }
    }

    val overlayOk = accessibilityEnabled || serviceConnected
    val notifOk = notifListenerEnabled || notifConnected
    val readyCount = listOf(micGranted, overlayOk, notifOk, onDeviceSpeechAvailable).count { it }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Nexus", style = MaterialTheme.typography.titleLarge)
                        Text(
                            text = when (selectedTab) {
                                DashboardTab.HOME -> "$readyCount/4 checks ready • ${settings.activeProvider.name}"
                                DashboardTab.MODELS -> "Local Model Store"
                                DashboardTab.SETTINGS -> "Preferences & Security"
                                DashboardTab.LOGS -> if (errorCount > 0) "$errorCount error(s) recorded" else "Activity & Diagnostics"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                actions = {
                    if (selectedTab == DashboardTab.MODELS) {
                        TextButton(onClick = { refreshTick++ }) {
                            Text("Refresh")
                        }
                    } else {
                        TextButton(
                            onClick = {
                                if (!AgentAccessibilityService.resetBubblePosition()) {
                                    Toast.makeText(context, "Enable Accessibility Service first", Toast.LENGTH_SHORT).show()
                                } else {
                                    Toast.makeText(context, "Bubble reset", Toast.LENGTH_SHORT).show()
                                }
                            },
                        ) {
                            Text("Reset Bubble")
                        }
                    }
                },
            )
        },
        bottomBar = {
            NavigationBar {
                DashboardTab.entries.forEach { tab ->
                    NavigationBarItem(
                        selected = selectedTab == tab,
                        onClick = { selectedTab = tab },
                        icon = {
                            if (tab == DashboardTab.LOGS && errorCount > 0) {
                                BadgedBox(
                                    badge = {
                                        Badge {
                                            Text(if (errorCount > 99) "99+" else errorCount.toString())
                                        }
                                    },
                                ) {
                                    NavTabIcon(tab)
                                }
                            } else {
                                NavTabIcon(tab)
                            }
                        },
                        label = { Text(tab.label, maxLines = 1) },
                    )
                }
            }
        },
    ) { padding ->
        when (selectedTab) {
            DashboardTab.HOME -> HomeTabContent(
                padding = padding,
                readyCount = readyCount,
                micGranted = micGranted,
                notifPostGranted = notifPostGranted,
                overlayOk = overlayOk,
                notifOk = notifOk,
                onDeviceSpeechAvailable = onDeviceSpeechAvailable,
                modelInfoText = modelInfoText,
                testCommand = testCommand,
                onTestCommandChange = { testCommand = it },
                testOutput = testOutput,
                isTesting = isTesting,
                logs = logs,
                onGrantPermissions = {
                    val perms = buildList {
                        add(Manifest.permission.RECORD_AUDIO)
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            add(Manifest.permission.POST_NOTIFICATIONS)
                        }
                    }.toTypedArray()
                    micPermissionLauncher.launch(perms)
                },
                onOpenAccessibilitySettings = onOpenAccessibilitySettings,
                onOpenNotificationSettings = onOpenNotificationSettings,
                onOpenAppSettings = onOpenAppSettings,
                onRunCommand = { cmd ->
                    runDashboardCommand(cmd)
                    testCommand = ""
                },
                onOpenModels = { selectedTab = DashboardTab.MODELS },
                onOpenLogs = {
                    selectedLogFilter = LogFilter.ALL
                    selectedTab = DashboardTab.LOGS
                },
            )

            DashboardTab.MODELS -> ModelsTabContent(
                padding = padding,
                settings = settings,
                deviceSpecs = deviceSpecs,
                sortedCatalog = sortedCatalog,
                downloadState = downloadState,
                isImportingModel = isImportingModel,
                warmingUpModelId = warmingUpModelId,
                warmupStatusText = warmupStatusText,
                warmupIsError = warmupIsError,
                refreshTick = refreshTick,
                onSelectProvider = { provider ->
                    coroutineScope.launch { preferences.setActiveProvider(provider) }
                },
                onImportModel = { modelPickerLauncher.launch(arrayOf("*/*")) },
                onDismissWarmup = {
                    warmupStatusText = ""
                    warmupIsError = false
                },
                onOpenErrorLogs = {
                    selectedLogFilter = LogFilter.ERRORS
                    selectedTab = DashboardTab.LOGS
                },
                onDownloadModel = { model ->
                    ModelDownloadManager.startDownload(context, model) { file ->
                        preferences.setLocalModelFileName(file.name)
                        preferences.setActiveProvider(ModelProvider.LOCAL)
                        val loaded = runCatching {
                            localEngine.ensureLoaded(file.name, settings.preferGpuForLocalModel)
                        }.getOrDefault(false)
                        val backend = localEngine.getModelInfo(file.name)?.backendName
                        withContext(Dispatchers.Main) {
                            warmupIsError = !loaded
                            warmupStatusText = if (loaded) {
                                "${model.name} downloaded & ready on ${backend ?: "CPU"}!"
                            } else {
                                "${model.name} downloaded & activated. ${localEngine.lastError ?: "Will load on next prompt."}"
                            }
                            refreshTick++
                            Toast.makeText(
                                context,
                                if (loaded) "${model.name} is ready!" else "${model.name} downloaded & activated",
                                Toast.LENGTH_LONG,
                            ).show()
                        }
                    }
                },
                onCancelDownload = {
                    ModelDownloadManager.cancel()
                    refreshTick++
                },
                onClearDownloadError = { ModelDownloadManager.clearError() },
                onActivateOrWarmUp = { modelId, fileName -> activateAndWarmUp(modelId, fileName) },
                onDeleteModel = { model, isActive ->
                    coroutineScope.launch {
                        if (isActive) {
                            localEngine.unload()
                            preferences.setLocalModelFileName("")
                        }
                        ModelDownloadManager.deleteModel(context, model.fileName)
                        if (warmupStatusText.contains(model.fileName) || warmupStatusText.contains(model.name)) {
                            warmupStatusText = ""
                            warmupIsError = false
                        }
                        refreshTick++
                        Toast.makeText(context, "Deleted ${model.name}", Toast.LENGTH_SHORT).show()
                    }
                },
                onCopyLink = { model ->
                    copyToClipboard(context, model.name, model.downloadUrl, "Direct download link copied")
                },
                onOpenModelCard = { model ->
                    runCatching {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(model.modelCardUrl)))
                    }.onFailure {
                        Toast.makeText(context, "No browser available", Toast.LENGTH_SHORT).show()
                    }
                },
            )

            DashboardTab.SETTINGS -> SettingsTabContent(
                padding = padding,
                settings = settings,
                geminiKey = geminiKey,
                openAiKey = openAiKey,
                recentNotes = recentNotes,
                newNoteText = newNoteText,
                onGeminiKeyChange = { geminiKey = it },
                onOpenAiKeyChange = { openAiKey = it },
                onNewNoteChange = { newNoteText = it },
                onToggleRequireSensitiveApproval = {
                    coroutineScope.launch { preferences.setRequireSensitiveApproval(it) }
                },
                onToggleTts = { coroutineScope.launch { preferences.setTtsEnabled(it) } },
                onToggleOfflineSpeech = { coroutineScope.launch { preferences.setPreferOfflineSpeech(it) } },
                onToggleGpu = { coroutineScope.launch { preferences.setPreferGpu(it) } },
                onToggleScrubPii = { coroutineScope.launch { preferences.setScrubPii(it) } },
                onToggleCloudFallback = { coroutineScope.launch { preferences.setCloudFallback(it) } },
                onSaveKeys = {
                    coroutineScope.launch {
                        secretVault.saveSecret(SecretVault.KEY_GEMINI, geminiKey)
                        secretVault.saveSecret(SecretVault.KEY_OPENAI, openAiKey)
                        Toast.makeText(context, "Keys updated in encrypted vault", Toast.LENGTH_SHORT).show()
                    }
                },
                onClearKeys = {
                    coroutineScope.launch {
                        secretVault.clearSecret(SecretVault.KEY_GEMINI)
                        secretVault.clearSecret(SecretVault.KEY_OPENAI)
                        geminiKey = ""
                        openAiKey = ""
                        Toast.makeText(context, "Keys cleared", Toast.LENGTH_SHORT).show()
                    }
                },
                onSaveNote = {
                    val trimmed = newNoteText.trim()
                    if (trimmed.isNotEmpty()) {
                        coroutineScope.launch {
                            memoryDb.memoryDao().insert(
                                MemoryEntry(tag = "manual", content = trimmed, sourceApp = "Nexus"),
                            )
                            newNoteText = ""
                            AgentRuntimeState.notifyMemoryChanged()
                        }
                    }
                },
                onClearNotes = {
                    coroutineScope.launch {
                        memoryDb.memoryDao().deleteAll()
                        AgentRuntimeState.notifyMemoryChanged()
                    }
                },
                onDeleteNote = { id ->
                    coroutineScope.launch {
                        memoryDb.memoryDao().deleteById(id)
                        AgentRuntimeState.notifyMemoryChanged()
                    }
                },
            )

            DashboardTab.LOGS -> LogsTabContent(
                padding = padding,
                logs = logs,
                selectedFilter = selectedLogFilter,
                searchQuery = logSearchQuery,
                onFilterChange = { selectedLogFilter = it },
                onSearchChange = { logSearchQuery = it },
                onCopyAll = { text ->
                    copyToClipboard(context, "Nexus Logs", text, "Copied logs to clipboard")
                },
                onCopyEntry = { entry ->
                    copyToClipboard(context, "Nexus Log", formatLogEntry(entry), "Entry copied")
                },
                onClearLogs = {
                    AgentRuntimeState.clearLogs()
                    Toast.makeText(context, "Logs cleared", Toast.LENGTH_SHORT).show()
                },
            )
        }
    }
}

@Composable
private fun HomeTabContent(
    padding: PaddingValues,
    readyCount: Int,
    micGranted: Boolean,
    notifPostGranted: Boolean,
    overlayOk: Boolean,
    notifOk: Boolean,
    onDeviceSpeechAvailable: Boolean,
    modelInfoText: String,
    testCommand: String,
    onTestCommandChange: (String) -> Unit,
    testOutput: String,
    isTesting: Boolean,
    logs: List<AgentLogEntry>,
    onGrantPermissions: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onOpenNotificationSettings: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onRunCommand: (String) -> Unit,
    onOpenModels: () -> Unit,
    onOpenLogs: () -> Unit,
) {
    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(padding)
            .padding(horizontal = 16.dp),
        contentPadding = PaddingValues(vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Readiness summary card
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("System Readiness", style = MaterialTheme.typography.titleMedium)
                        Surface(
                            color = if (readyCount == 4) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.secondaryContainer
                            },
                            shape = RoundedCornerShape(8.dp),
                        ) {
                            Text(
                                text = "$readyCount/4 Ready",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (readyCount == 4) {
                                    MaterialTheme.colorScheme.onPrimaryContainer
                                } else {
                                    MaterialTheme.colorScheme.onSecondaryContainer
                                },
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            )
                        }
                    }

                    StatusRow("Microphone", micGranted)
                    StatusRow("Accessibility Overlay", overlayOk)
                    StatusRow("Notification Listener", notifOk)
                    StatusRow("On-Device Speech", onDeviceSpeechAvailable, falseLabel = "Fallback")

                    HorizontalDivider(modifier = Modifier.padding(vertical = 2.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = modelInfoText,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = onOpenModels) {
                            Text("Models")
                        }
                    }

                    if (!micGranted || !notifPostGranted) {
                        Button(onClick = onGrantPermissions, modifier = Modifier.fillMaxWidth()) {
                            Text("Grant Mic & Notification Permissions")
                        }
                    }
                    if (!overlayOk || !notifOk) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            if (!overlayOk) {
                                Button(
                                    onClick = onOpenAccessibilitySettings,
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text("Enable Overlay")
                                }
                            }
                            if (!notifOk) {
                                Button(
                                    onClick = onOpenNotificationSettings,
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text("Enable Notifs")
                                }
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(
                            onClick = {
                                if (!AgentAccessibilityService.expandOverlayIfRunning()) {
                                    onOpenAccessibilitySettings()
                                }
                            },
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("Open Overlay")
                        }
                        OutlinedButton(
                            onClick = onOpenAppSettings,
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("App Info")
                        }
                    }
                }
            }
        }

        // Quick Test Console
        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text("Quick Test Console", style = MaterialTheme.typography.titleMedium)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OutlinedTextField(
                            value = testCommand,
                            onValueChange = onTestCommandChange,
                            modifier = Modifier.weight(1f),
                            placeholder = { Text("Try: device status, open wifi", maxLines = 1) },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                            keyboardActions = KeyboardActions(onSend = { onRunCommand(testCommand) }),
                        )
                        Button(
                            onClick = { onRunCommand(testCommand) },
                            enabled = !isTesting,
                        ) {
                            Text("Run")
                        }
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        listOf(
                            "Status" to "device status",
                            "Latest OTP" to "latest otp",
                            "Notifs" to "read notifications",
                            "Wi-Fi" to "open wifi settings",
                            "Timer 5m" to "set timer for 5 minutes",
                            "Settings" to "open settings",
                        ).forEach { (label, cmd) ->
                            SuggestionChip(
                                onClick = { onRunCommand(cmd) },
                                label = { Text(label) },
                            )
                        }
                    }
                    if (isTesting) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                            Text("Running...", style = MaterialTheme.typography.bodySmall)
                        }
                    } else if (testOutput.isNotBlank()) {
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = testOutput,
                                modifier = Modifier.padding(10.dp),
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                }
            }
        }

        // Recent Activity preview
        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Recent Activity", style = MaterialTheme.typography.titleMedium)
                        TextButton(onClick = onOpenLogs) {
                            Text(if (logs.isEmpty()) "Open Logs" else "View All (${logs.size})")
                        }
                    }
                    if (logs.isEmpty()) {
                        Text(
                            text = "Commands, model events, and errors will appear here and in the Logs tab.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        logs.take(3).forEach { entry ->
                            LogEntryCompactRow(entry)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ModelsTabContent(
    padding: PaddingValues,
    settings: AgentSettings,
    deviceSpecs: DeviceHardwareSpecs,
    sortedCatalog: List<Pair<CatalogModel, ModelCompatibility>>,
    downloadState: ModelDownloadState,
    isImportingModel: Boolean,
    warmingUpModelId: String?,
    warmupStatusText: String,
    warmupIsError: Boolean,
    refreshTick: Int,
    onSelectProvider: (ModelProvider) -> Unit,
    onImportModel: () -> Unit,
    onDismissWarmup: () -> Unit,
    onOpenErrorLogs: () -> Unit,
    onDownloadModel: (CatalogModel) -> Unit,
    onCancelDownload: () -> Unit,
    onClearDownloadError: () -> Unit,
    onActivateOrWarmUp: (String, String) -> Unit,
    onDeleteModel: (CatalogModel, Boolean) -> Unit,
    onCopyLink: (CatalogModel) -> Unit,
    onOpenModelCard: (CatalogModel) -> Unit,
) {
    val context = LocalContext.current

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(padding)
            .padding(horizontal = 16.dp),
        contentPadding = PaddingValues(vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text("Active AI Engine", style = MaterialTheme.typography.titleMedium)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        ModelProvider.entries.forEach { provider ->
                            FilterChip(
                                selected = settings.activeProvider == provider,
                                onClick = { onSelectProvider(provider) },
                                label = { Text(provider.name) },
                            )
                        }
                    }
                    OutlinedButton(
                        onClick = onImportModel,
                        enabled = !isImportingModel,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(if (isImportingModel) "Importing..." else "Import Local .litertlm File")
                    }
                }
            }
        }

        item {
            DeviceSpecsCard(specs = deviceSpecs)
        }

        if (warmupStatusText.isNotBlank()) {
            item {
                Surface(
                    color = if (warmupIsError) {
                        MaterialTheme.colorScheme.errorContainer
                    } else {
                        MaterialTheme.colorScheme.primaryContainer
                    },
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = warmupStatusText,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (warmupIsError) {
                                MaterialTheme.colorScheme.onErrorContainer
                            } else {
                                MaterialTheme.colorScheme.onPrimaryContainer
                            },
                            maxLines = 4,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                        ) {
                            if (warmupIsError) {
                                TextButton(onClick = onOpenErrorLogs) {
                                    Text("View Full Error")
                                }
                            }
                            TextButton(onClick = onDismissWarmup) {
                                Text("Dismiss")
                            }
                        }
                    }
                }
            }
        }

        items(sortedCatalog, key = { it.first.id }) { (model, baseCompatibility) ->
            val installedFile = remember(refreshTick, downloadState) {
                ModelDownloadManager.getInstalledFile(context, model.fileName)
            }
            val isInstalled = installedFile != null
            val compatibility = remember(model, deviceSpecs, isInstalled, baseCompatibility) {
                if (isInstalled) {
                    ModelCatalog.evaluateCompatibility(model, deviceSpecs, isInstalled = true)
                } else {
                    baseCompatibility
                }
            }
            val partialBytes = remember(refreshTick, downloadState) {
                ModelDownloadManager.getPartialBytes(context, model.fileName)
            }
            val isActive = installedFile != null &&
                settings.localModelFileName.equals(model.fileName, ignoreCase = true)

            CatalogModelCard(
                model = model,
                compatibility = compatibility,
                specs = deviceSpecs,
                installedSizeBytes = installedFile?.length(),
                partialBytes = partialBytes,
                isActive = isActive,
                downloadState = downloadState,
                isWarmingUp = warmingUpModelId == model.id,
                onDownload = { onDownloadModel(model) },
                onCancelDownload = onCancelDownload,
                onClearError = onClearDownloadError,
                onActivateOrWarmUp = { onActivateOrWarmUp(model.id, model.fileName) },
                onDelete = { onDeleteModel(model, isActive) },
                onCopyLink = { onCopyLink(model) },
                onOpenModelCard = { onOpenModelCard(model) },
            )
        }
    }
}

@Composable
private fun SettingsTabContent(
    padding: PaddingValues,
    settings: AgentSettings,
    geminiKey: String,
    openAiKey: String,
    recentNotes: List<MemoryEntry>,
    newNoteText: String,
    onGeminiKeyChange: (String) -> Unit,
    onOpenAiKeyChange: (String) -> Unit,
    onNewNoteChange: (String) -> Unit,
    onToggleRequireSensitiveApproval: (Boolean) -> Unit,
    onToggleTts: (Boolean) -> Unit,
    onToggleOfflineSpeech: (Boolean) -> Unit,
    onToggleGpu: (Boolean) -> Unit,
    onToggleScrubPii: (Boolean) -> Unit,
    onToggleCloudFallback: (Boolean) -> Unit,
    onSaveKeys: () -> Unit,
    onClearKeys: () -> Unit,
    onSaveNote: () -> Unit,
    onClearNotes: () -> Unit,
    onDeleteNote: (Long) -> Unit,
) {
    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(padding)
            .padding(horizontal = 16.dp),
        contentPadding = PaddingValues(vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Behavior & Privacy
        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text("Behavior & Privacy", style = MaterialTheme.typography.titleMedium)
                    ToggleRow(
                        label = "Require approval for replies & destructive taps",
                        subtitle = "Everyday taps, apps, timers, and controls run immediately.",
                        checked = settings.requireSensitiveApproval,
                        onCheckedChange = onToggleRequireSensitiveApproval,
                    )
                    HorizontalDivider()
                    ToggleRow("Speak responses (TTS)", settings.ttsEnabled, onToggleTts)
                    ToggleRow("Prefer offline speech recognition", settings.preferOfflineSpeech, onToggleOfflineSpeech)
                    ToggleRow("Use GPU for local LLM (auto CPU fallback)", settings.preferGpuForLocalModel, onToggleGpu)
                    ToggleRow("Scrub PII before cloud calls", settings.scrubPiiForCloud, onToggleScrubPii)
                    ToggleRow("Cloud fallback if local model missing", settings.cloudFallbackEnabled, onToggleCloudFallback)
                }
            }
        }

        // Encrypted API Keys
        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text("API Keys (Tink Encrypted)", style = MaterialTheme.typography.titleMedium)
                    Text(
                        text = "Optional cloud backup keys stored locally with Android Keystore encryption.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = geminiKey,
                        onValueChange = onGeminiKeyChange,
                        label = { Text("Gemini API Key") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                    )
                    OutlinedTextField(
                        value = openAiKey,
                        onValueChange = onOpenAiKeyChange,
                        label = { Text("OpenAI API Key") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Button(onClick = onSaveKeys, modifier = Modifier.weight(1f)) {
                            Text("Save Keys")
                        }
                        OutlinedButton(onClick = onClearKeys) {
                            Text("Clear")
                        }
                    }
                }
            }
        }

        // Local Memory Vault header
        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Local Memory Vault (${recentNotes.size})", style = MaterialTheme.typography.titleMedium)
                        if (recentNotes.isNotEmpty()) {
                            TextButton(onClick = onClearNotes) {
                                Text("Clear All")
                            }
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OutlinedTextField(
                            value = newNoteText,
                            onValueChange = onNewNoteChange,
                            modifier = Modifier.weight(1f),
                            placeholder = { Text("Add a local memory note...") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                            keyboardActions = KeyboardActions(onDone = { onSaveNote() }),
                        )
                        Button(onClick = onSaveNote) {
                            Text("Save")
                        }
                    }
                    if (recentNotes.isEmpty()) {
                        Text(
                            text = "No saved memory entries yet.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }

        items(recentNotes, key = { it.id }) { note ->
            Card(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "[${note.tag}] ${note.sourceApp}",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(text = note.content, style = MaterialTheme.typography.bodyMedium)
                    }
                    TextButton(onClick = { onDeleteNote(note.id) }) {
                        Text("Delete")
                    }
                }
            }
        }

        // Gesture Tips
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text("Floating Bubble Gestures", style = MaterialTheme.typography.titleSmall)
                    Text(
                        text = "• Single tap: Start voice command\n• Double tap or long-press: Open full panel\n• Drag: Move anywhere (snaps cleanly to edge)",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun LogsTabContent(
    padding: PaddingValues,
    logs: List<AgentLogEntry>,
    selectedFilter: LogFilter,
    searchQuery: String,
    onFilterChange: (LogFilter) -> Unit,
    onSearchChange: (String) -> Unit,
    onCopyAll: (String) -> Unit,
    onCopyEntry: (AgentLogEntry) -> Unit,
    onClearLogs: () -> Unit,
) {
    val errorCount = remember(logs) { logs.count { it.isError } }
    val filteredLogs = remember(logs, selectedFilter, searchQuery) {
        val q = searchQuery.trim()
        logs.filter { entry ->
            val matchesFilter = when (selectedFilter) {
                LogFilter.ALL -> true
                LogFilter.ERRORS -> entry.isError
                LogFilter.VOICE -> entry.source.contains("Voice", ignoreCase = true)
                LogFilter.MODEL -> entry.source.contains("Model", ignoreCase = true) ||
                    entry.source.contains("LOCAL", ignoreCase = true) ||
                    entry.source.contains("GEMINI", ignoreCase = true) ||
                    entry.source.contains("OPENAI", ignoreCase = true)
                LogFilter.ACTIONS -> !entry.source.contains("Voice", ignoreCase = true) &&
                    !entry.source.contains("Model", ignoreCase = true)
            }
            val matchesQuery = q.isEmpty() ||
                entry.source.contains(q, ignoreCase = true) ||
                entry.command.contains(q, ignoreCase = true) ||
                entry.result.contains(q, ignoreCase = true)
            matchesFilter && matchesQuery
        }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(padding)
            .padding(horizontal = 16.dp),
        contentPadding = PaddingValues(vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // Stats & bulk actions
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column {
                        Text(
                            text = "${logs.size} Total • $errorCount Error(s)",
                            style = MaterialTheme.typography.titleSmall,
                        )
                        Text(
                            text = "Showing ${filteredLogs.size} entry(s)",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        OutlinedButton(
                            onClick = {
                                onCopyAll(filteredLogs.joinToString("\n\n") { formatLogEntry(it) })
                            },
                            enabled = filteredLogs.isNotEmpty(),
                        ) {
                            Text("Copy All")
                        }
                        TextButton(
                            onClick = onClearLogs,
                            enabled = logs.isNotEmpty(),
                        ) {
                            Text("Clear")
                        }
                    }
                }
            }
        }

        // Filter chips + search bar
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    LogFilter.entries.forEach { filter ->
                        val label = if (filter == LogFilter.ERRORS && errorCount > 0) {
                            "Errors ($errorCount)"
                        } else {
                            filter.label
                        }
                        FilterChip(
                            selected = selectedFilter == filter,
                            onClick = { onFilterChange(filter) },
                            label = { Text(label) },
                        )
                    }
                }
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = onSearchChange,
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text("Search source, command, or error...") },
                    singleLine = true,
                    trailingIcon = {
                        if (searchQuery.isNotEmpty()) {
                            TextButton(onClick = { onSearchChange("") }) {
                                Text("Clear")
                            }
                        }
                    },
                )
            }
        }

        if (filteredLogs.isEmpty()) {
            item {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = if (logs.isEmpty()) {
                            "No logs recorded yet. Voice errors, model init failures, downloads, and actions will be captured here."
                        } else {
                            "No logs match the current filter."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(16.dp),
                    )
                }
            }
        } else {
            items(filteredLogs, key = { it.id }) { entry ->
                LogEntryDetailCard(entry = entry, onCopy = { onCopyEntry(entry) })
            }
        }
    }
}

@Composable
private fun LogEntryCompactRow(entry: AgentLogEntry) {
    val timeStr = remember(entry.timestamp) { formatTimestamp(entry.timestamp) }
    Surface(
        color = if (entry.isError) {
            MaterialTheme.colorScheme.errorContainer
        } else {
            MaterialTheme.colorScheme.surfaceVariant
        },
        shape = RoundedCornerShape(8.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
            Text(
                text = "$timeStr • ${entry.source} • ${entry.command}",
                style = MaterialTheme.typography.labelSmall,
                color = if (entry.isError) {
                    MaterialTheme.colorScheme.onErrorContainer
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = entry.result,
                style = MaterialTheme.typography.bodySmall,
                color = if (entry.isError) {
                    MaterialTheme.colorScheme.onErrorContainer
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun LogEntryDetailCard(entry: AgentLogEntry, onCopy: () -> Unit) {
    val timeStr = remember(entry.timestamp) { formatTimestamp(entry.timestamp) }
    val containerColor = if (entry.isError) {
        MaterialTheme.colorScheme.errorContainer
    } else {
        MaterialTheme.colorScheme.surfaceVariant
    }
    val contentColor = if (entry.isError) {
        MaterialTheme.colorScheme.onErrorContainer
    } else {
        MaterialTheme.colorScheme.onSurface
    }
    val badgeBg = if (entry.isError) {
        MaterialTheme.colorScheme.error
    } else {
        MaterialTheme.colorScheme.primaryContainer
    }
    val badgeFg = if (entry.isError) {
        MaterialTheme.colorScheme.onError
    } else {
        MaterialTheme.colorScheme.onPrimaryContainer
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = containerColor),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f),
                ) {
                    Surface(color = badgeBg, shape = RoundedCornerShape(6.dp)) {
                        Text(
                            text = if (entry.isError) "ERR • ${entry.source}" else entry.source,
                            style = MaterialTheme.typography.labelSmall,
                            color = badgeFg,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            maxLines = 1,
                        )
                    }
                    Text(
                        text = timeStr,
                        style = MaterialTheme.typography.labelSmall,
                        color = contentColor.copy(alpha = 0.78f),
                    )
                }
                TextButton(onClick = onCopy, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)) {
                    Text("Copy", color = contentColor)
                }
            }
            if (entry.command.isNotBlank()) {
                Text(
                    text = entry.command,
                    style = MaterialTheme.typography.labelMedium,
                    color = contentColor,
                )
            }
            SelectionContainer {
                Text(
                    text = entry.result,
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontFamily = if (entry.isError) FontFamily.Monospace else FontFamily.Default,
                    ),
                    color = contentColor,
                )
            }
        }
    }
}

@Composable
private fun NavTabIcon(tab: DashboardTab) {
    val color = LocalContentColor.current
    Canvas(modifier = Modifier.size(20.dp)) {
        val stroke = Stroke(width = 1.8.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        val w = size.width
        val h = size.height
        when (tab) {
            DashboardTab.HOME -> {
                val roof = Path().apply {
                    moveTo(w * 0.14f, h * 0.48f)
                    lineTo(w * 0.5f, h * 0.16f)
                    lineTo(w * 0.86f, h * 0.48f)
                }
                drawPath(roof, color = color, style = stroke)
                drawRoundRect(
                    color = color,
                    topLeft = Offset(w * 0.24f, h * 0.45f),
                    size = Size(w * 0.52f, h * 0.40f),
                    cornerRadius = CornerRadius(2.dp.toPx(), 2.dp.toPx()),
                    style = stroke,
                )
            }
            DashboardTab.MODELS -> {
                drawRoundRect(
                    color = color,
                    topLeft = Offset(w * 0.24f, h * 0.24f),
                    size = Size(w * 0.52f, h * 0.52f),
                    cornerRadius = CornerRadius(3.dp.toPx(), 3.dp.toPx()),
                    style = stroke,
                )
                listOf(0.36f, 0.64f).forEach { pos ->
                    drawLine(color, Offset(w * pos, h * 0.10f), Offset(w * pos, h * 0.24f), stroke.width, StrokeCap.Round)
                    drawLine(color, Offset(w * pos, h * 0.76f), Offset(w * pos, h * 0.90f), stroke.width, StrokeCap.Round)
                    drawLine(color, Offset(w * 0.10f, h * pos), Offset(w * 0.24f, h * pos), stroke.width, StrokeCap.Round)
                    drawLine(color, Offset(w * 0.76f, h * pos), Offset(w * 0.90f, h * pos), stroke.width, StrokeCap.Round)
                }
            }
            DashboardTab.SETTINGS -> {
                drawLine(color, Offset(w * 0.16f, h * 0.30f), Offset(w * 0.84f, h * 0.30f), stroke.width, StrokeCap.Round)
                drawCircle(color, radius = 2.6.dp.toPx(), center = Offset(w * 0.36f, h * 0.30f))
                drawLine(color, Offset(w * 0.16f, h * 0.70f), Offset(w * 0.84f, h * 0.70f), stroke.width, StrokeCap.Round)
                drawCircle(color, radius = 2.6.dp.toPx(), center = Offset(w * 0.64f, h * 0.70f))
            }
            DashboardTab.LOGS -> {
                drawRoundRect(
                    color = color,
                    topLeft = Offset(w * 0.18f, h * 0.14f),
                    size = Size(w * 0.64f, h * 0.72f),
                    cornerRadius = CornerRadius(3.dp.toPx(), 3.dp.toPx()),
                    style = stroke,
                )
                drawLine(color, Offset(w * 0.32f, h * 0.36f), Offset(w * 0.68f, h * 0.36f), stroke.width, StrokeCap.Round)
                drawLine(color, Offset(w * 0.32f, h * 0.52f), Offset(w * 0.68f, h * 0.52f), stroke.width, StrokeCap.Round)
                drawLine(color, Offset(w * 0.32f, h * 0.68f), Offset(w * 0.54f, h * 0.68f), stroke.width, StrokeCap.Round)
            }
        }
    }
}

@Composable
private fun StatusRow(
    label: String,
    ok: Boolean,
    trueLabel: String = "Active",
    falseLabel: String = "Needed",
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text = label, style = MaterialTheme.typography.bodyMedium)
        Text(
            text = if (ok) "● $trueLabel" else "○ $falseLabel",
            style = MaterialTheme.typography.labelMedium,
            color = if (ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
        )
    }
}

@Composable
private fun ToggleRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    subtitle: String? = null,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
            Text(text = label, style = MaterialTheme.typography.bodyMedium)
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

private fun formatTimestamp(millis: Long): String =
    SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(millis))

private fun formatLogEntry(entry: AgentLogEntry): String {
    val level = if (entry.isError) "ERROR" else "INFO"
    return "[${formatTimestamp(entry.timestamp)}] [$level] [${entry.source}] ${entry.command}\n${entry.result}"
}

private fun copyToClipboard(context: Context, label: String, text: String, toastMessage: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
    cm?.setPrimaryClip(ClipData.newPlainText(label, text))
    Toast.makeText(context, toastMessage, Toast.LENGTH_SHORT).show()
}

private fun hasPermission(context: Context, permission: String): Boolean =
    ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

private fun isAccessibilityEnabled(context: Context): Boolean {
    val expected = ComponentName(context, AgentAccessibilityService::class.java).flattenToString()
    val enabled = Settings.Secure.getString(
        context.contentResolver,
        Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
    ) ?: return false
    return enabled.split(':').any { it.equals(expected, ignoreCase = true) }
}

private fun isNotificationListenerEnabled(context: Context): Boolean {
    val expected = ComponentName(context, AgentNotificationListener::class.java).flattenToString()
    val enabled = Settings.Secure.getString(
        context.contentResolver,
        "enabled_notification_listeners",
    ) ?: return false
    return enabled.split(':').any { it.equals(expected, ignoreCase = true) }
}

private suspend fun importModelFile(context: Context, uri: Uri): Result<String> = withContext(Dispatchers.IO) {
    runCatching {
        val displayName = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            } ?: "local-model.litertlm"
        require(displayName.endsWith(".litertlm", ignoreCase = true)) {
            "Please select a .litertlm model file."
        }
        val dest = File(context.filesDir, displayName)
        context.contentResolver.openInputStream(uri)?.use { input ->
            dest.outputStream().use { output ->
                input.copyTo(output, bufferSize = 64 * 1024)
            }
        } ?: error("Cannot read selected file.")
        displayName
    }
}

@Composable
private fun DeviceSpecsCard(specs: DeviceHardwareSpecs) {
    val usedBytes = (specs.totalStorageBytes - specs.availableStorageBytes).coerceAtLeast(0L)
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = specs.deviceName,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                )
                Text(
                    text = "API ${specs.sdkInt} • ${specs.primaryAbi}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                )
            }
            Text(
                text = "RAM: ${ModelCatalog.formatRam(specs.totalRamGb)} total • ${ModelCatalog.formatRam(specs.availableRamGb)} free • ${if (specs.is64Bit) "64-bit" else "32-bit"}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
            )
            Text(
                text = "Storage: ${ModelCatalog.formatBytes(specs.availableStorageBytes)} free of ${ModelCatalog.formatBytes(specs.totalStorageBytes)} (${ModelCatalog.formatBytes(usedBytes)} used)",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
            )
            LinearProgressIndicator(
                progress = { specs.usedStorageFraction },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp),
            )
        }
    }
}

@Composable
private fun CatalogModelCard(
    model: CatalogModel,
    compatibility: ModelCompatibility,
    specs: DeviceHardwareSpecs,
    installedSizeBytes: Long?,
    partialBytes: Long,
    isActive: Boolean,
    downloadState: ModelDownloadState,
    isWarmingUp: Boolean,
    onDownload: () -> Unit,
    onCancelDownload: () -> Unit,
    onClearError: () -> Unit,
    onActivateOrWarmUp: () -> Unit,
    onDelete: () -> Unit,
    onCopyLink: () -> Unit,
    onOpenModelCard: () -> Unit,
) {
    val isInstalled = installedSizeBytes != null
    val activeDownload = (downloadState as? ModelDownloadState.Downloading)?.takeIf { it.modelId == model.id }
    val modelError = (downloadState as? ModelDownloadState.Error)?.takeIf { it.modelId == model.id }
    val anotherDownloading = downloadState is ModelDownloadState.Downloading && activeDownload == null

    val (badgeBg, badgeFg) = when (compatibility.level) {
        CompatibilityLevel.RECOMMENDED -> MaterialTheme.colorScheme.primaryContainer to MaterialTheme.colorScheme.onPrimaryContainer
        CompatibilityLevel.COMPATIBLE -> MaterialTheme.colorScheme.secondaryContainer to MaterialTheme.colorScheme.onSecondaryContainer
        CompatibilityLevel.TIGHT -> MaterialTheme.colorScheme.tertiaryContainer to MaterialTheme.colorScheme.onTertiaryContainer
        CompatibilityLevel.INCOMPATIBLE -> MaterialTheme.colorScheme.errorContainer to MaterialTheme.colorScheme.onErrorContainer
    }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (isActive) "${model.name} ●" else model.name,
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Text(
                        text = model.tagline,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                Surface(color = badgeBg, shape = RoundedCornerShape(8.dp)) {
                    Text(
                        text = compatibility.level.label,
                        style = MaterialTheme.typography.labelSmall,
                        color = badgeFg,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
            }

            Text(
                text = "${ModelCatalog.formatBytes(model.sizeBytes)} • ${model.quantization} • Min ${ModelCatalog.formatRam(model.minRamGb)} RAM",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
            )
            Text(text = model.notes, style = MaterialTheme.typography.bodySmall)
            Text(
                text = compatibility.summary,
                style = MaterialTheme.typography.bodySmall,
                color = if (compatibility.level == CompatibilityLevel.INCOMPATIBLE) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            )

            val storagePct = (compatibility.storagePercentOfFree * 100f).toInt()
            Text(
                text = if (installedSizeBytes != null) {
                    "Installed in app storage (${ModelCatalog.formatBytes(installedSizeBytes)})"
                } else {
                    "Storage impact: ${ModelCatalog.formatBytes(model.sizeBytes)} of ${ModelCatalog.formatBytes(specs.availableStorageBytes)} free ($storagePct%)"
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (!isInstalled) {
                LinearProgressIndicator(
                    progress = { compatibility.storagePercentOfFree.coerceIn(0f, 1f) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(4.dp),
                    color = if (compatibility.hasEnoughStorage) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.error
                    },
                )
            }

            if (activeDownload != null) {
                Spacer(modifier = Modifier.height(2.dp))
                LinearProgressIndicator(
                    progress = { activeDownload.progress },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(8.dp),
                )
                val pct = (activeDownload.progress * 100f).toInt()
                val speedText = if (activeDownload.bytesPerSec > 0L) {
                    String.format(Locale.US, "%.1f MB/s", activeDownload.bytesPerSec / (1000.0 * 1000.0))
                } else {
                    "Starting..."
                }
                val etaText = formatEta(activeDownload.etaSeconds)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "$pct% • ${ModelCatalog.formatBytes(activeDownload.downloadedBytes)} / ${ModelCatalog.formatBytes(activeDownload.totalBytes)}",
                        style = MaterialTheme.typography.labelSmall,
                    )
                    Text(
                        text = if (etaText.isNotEmpty()) "$speedText • ETA $etaText" else speedText,
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
            }

            if (modelError != null) {
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    shape = RoundedCornerShape(6.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = modelError.message,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = onClearError) {
                            Text("Dismiss")
                        }
                    }
                }
            }

            if (isWarmingUp) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    Text(
                        text = "Loading into memory (first load may take a moment)...",
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                when {
                    activeDownload != null -> {
                        OutlinedButton(onClick = onCancelDownload, modifier = Modifier.weight(1f)) {
                            Text("Cancel")
                        }
                    }
                    isInstalled -> {
                        Button(
                            onClick = onActivateOrWarmUp,
                            enabled = !isWarmingUp,
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(if (isActive) "Warm Up" else "Activate & Run")
                        }
                        TextButton(onClick = onDelete, enabled = !isWarmingUp) {
                            Text("Delete")
                        }
                    }
                    else -> {
                        val canAttempt = compatibility.hasEnoughStorage && specs.is64Bit && !anotherDownloading
                        val buttonLabel = when {
                            partialBytes > 0L -> "Resume (${ModelCatalog.formatBytes(partialBytes)})"
                            compatibility.level == CompatibilityLevel.INCOMPATIBLE && !compatibility.hasEnoughRam && compatibility.hasEnoughStorage && specs.is64Bit -> "Download Anyway"
                            else -> "Download & Use"
                        }
                        Button(
                            onClick = onDownload,
                            enabled = canAttempt,
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(buttonLabel, maxLines = 1)
                        }
                    }
                }
                if (activeDownload == null && !isInstalled) {
                    OutlinedButton(onClick = onCopyLink) {
                        Text("Link")
                    }
                }
                TextButton(onClick = onOpenModelCard) {
                    Text("HF")
                }
            }
        }
    }
}

private fun formatEta(seconds: Long): String = when {
    seconds <= 0L -> ""
    seconds < 60L -> "${seconds}s"
    seconds < 3600L -> "${seconds / 60}m ${seconds % 60}s"
    else -> "${seconds / 3600}h ${(seconds % 3600) / 60}m"
}
