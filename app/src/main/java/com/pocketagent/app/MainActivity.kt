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
import android.widget.Toast
import android.view.accessibility.AccessibilityManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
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

/**
 * Main dashboard activity for setup checks, testing commands, downloading or
 * importing local models, managing API keys, and viewing memory/logs.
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
        localEngine = LocalLiteRtEngine(this)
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

    override fun onDestroy() {
        super.onDestroy()
        Thread {
            kotlinx.coroutines.runBlocking {
                runCatching { localEngine.shutdown() }
            }
        }.start()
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
    val serviceConnected by AgentRuntimeState.serviceConnected.collectAsState()
    val notifConnected by AgentRuntimeState.notificationListenerConnected.collectAsState()
    val logs by AgentRuntimeState.logs.collectAsState()
    val memoryVersion by AgentRuntimeState.memoryVersion.collectAsState()
    val downloadState by ModelDownloadManager.state.collectAsState()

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
                    refreshTick++
                    Toast.makeText(context, "Imported $fileName", Toast.LENGTH_LONG).show()
                }.onFailure { err ->
                    Toast.makeText(context, "Import failed: ${err.localizedMessage}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    // Refresh status whenever returning from Settings or accessibility state changes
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
            "No .litertlm model installed (offline commands still work!)"
        }
    }

    fun activateAndWarmUp(modelId: String, fileName: String) {
        coroutineScope.launch {
            preferences.setLocalModelFileName(fileName)
            preferences.setActiveProvider(ModelProvider.LOCAL)
            warmingUpModelId = modelId
            warmupStatusText = "Loading $fileName..."
            val loaded = runCatching {
                localEngine.ensureLoaded(fileName, settings.preferGpuForLocalModel)
            }.getOrDefault(false)
            val info = localEngine.getModelInfo(fileName)
            warmingUpModelId = null
            if (loaded) {
                val backend = info?.backendName ?: "CPU"
                warmupStatusText = "$fileName ready on $backend"
                AgentRuntimeState.recordLog("ModelStore", "Warm up $fileName", "Ready on $backend")
                Toast.makeText(context, "Model ready on $backend!", Toast.LENGTH_SHORT).show()
            } else {
                val err = localEngine.lastError ?: "Could not initialize model on this device."
                warmupStatusText = err
                AgentRuntimeState.recordLog("ModelStore", "Warm up $fileName", err, isError = true)
                Toast.makeText(context, err, Toast.LENGTH_LONG).show()
            }
            refreshTick++
        }
    }

    // Local executor for testing commands right inside the Dashboard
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
        )
    }

    fun runDashboardCommand(raw: String) {
        val cmd = raw.trim()
        if (cmd.isEmpty()) return
        // Prefer routing through the live AccessibilityService if it's running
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

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Nexus Local Agent") },
                actions = {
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
                },
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // 1. Live System Health Status Card
            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text("System Readiness", style = MaterialTheme.typography.titleMedium)
                        StatusRow("Microphone Permission", micGranted)
                        StatusRow("Accessibility Overlay", accessibilityEnabled || serviceConnected)
                        StatusRow("Notification Listener", notifListenerEnabled || notifConnected)
                        StatusRow("On-Device Speech Pack", onDeviceSpeechAvailable, falseLabel = "Uses default fallback")
                        Text(
                            text = "Local Model: $modelInfoText",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )

                        Spacer(modifier = Modifier.height(4.dp))
                        if (!micGranted || !notifPostGranted) {
                            Button(
                                onClick = {
                                    val perms = buildList {
                                        add(Manifest.permission.RECORD_AUDIO)
                                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                            add(Manifest.permission.POST_NOTIFICATIONS)
                                        }
                                    }.toTypedArray()
                                    micPermissionLauncher.launch(perms)
                                },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text("Grant Microphone & Notification Permissions")
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Button(
                                onClick = onOpenAccessibilitySettings,
                                modifier = Modifier.weight(1f),
                            ) {
                                Text("Accessibility")
                            }
                            Button(
                                onClick = onOpenNotificationSettings,
                                modifier = Modifier.weight(1f),
                            ) {
                                Text("Notifications")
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

            // 2. Quick Test Command Runner
            item {
                Text("Quick Test Console", style = MaterialTheme.typography.titleMedium)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedTextField(
                        value = testCommand,
                        onValueChange = { testCommand = it },
                        modifier = Modifier.weight(1f),
                        placeholder = { Text("Try: device status, open settings", maxLines = 1) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                        keyboardActions = KeyboardActions(
                            onSend = {
                                runDashboardCommand(testCommand)
                                testCommand = ""
                            },
                        ),
                    )
                    Button(
                        onClick = {
                            runDashboardCommand(testCommand)
                            testCommand = ""
                        },
                        enabled = !isTesting,
                    ) {
                        Text("Run")
                    }
                }
                if (isTesting) {
                    Spacer(modifier = Modifier.height(6.dp))
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                } else if (testOutput.isNotBlank()) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = testOutput,
                            modifier = Modifier.padding(10.dp),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }

            // 3. AI Engine Provider & Local Model Importer
            item {
                HorizontalDivider()
                Spacer(modifier = Modifier.height(8.dp))
                Text("AI Engine Provider", style = MaterialTheme.typography.titleMedium)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ModelProvider.entries.forEach { provider ->
                        FilterChip(
                            selected = settings.activeProvider == provider,
                            onClick = {
                                coroutineScope.launch { preferences.setActiveProvider(provider) }
                            },
                            label = { Text(provider.name) },
                        )
                    }
                }

                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedButton(
                        onClick = { modelPickerLauncher.launch(arrayOf("*/*")) },
                        enabled = !isImportingModel,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(if (isImportingModel) "Importing..." else "Import Local .litertlm File")
                    }
                }
                Text(
                    text = "Offline tips: tap bubble once to speak, double-tap or long-press to open full panel. Drag bubble to reposition (auto-snaps to edge).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            // 3b. On-Device Model Store (Hugging Face direct downloads + compatibility check)
            item {
                HorizontalDivider()
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("On-Device Model Store", style = MaterialTheme.typography.titleMedium)
                    TextButton(onClick = { refreshTick++ }) {
                        Text("Refresh Specs")
                    }
                }
                Text(
                    text = "Direct public Hugging Face .litertlm downloads compared against this phone's RAM, storage, and CPU. Downloads activate automatically.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(modifier = Modifier.height(8.dp))
                DeviceSpecsCard(specs = deviceSpecs)
                if (warmupStatusText.isNotBlank()) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = warmupStatusText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }

            items(sortedCatalog, key = { it.first.id }) { (model, compatibility) ->
                val installedFile = remember(refreshTick, downloadState) {
                    ModelDownloadManager.getInstalledFile(context, model.fileName)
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
                    onDownload = {
                        ModelDownloadManager.startDownload(context, model) { file ->
                            // Persist selection FIRST so AccessibilityService picks it up even if Activity closes
                            preferences.setLocalModelFileName(file.name)
                            preferences.setActiveProvider(ModelProvider.LOCAL)
                            AgentRuntimeState.recordLog(
                                "ModelStore",
                                "Downloaded ${model.name}",
                                "Saved ${file.name} (${ModelCatalog.formatBytes(file.length())}) and set as active local model.",
                            )
                            val loaded = runCatching {
                                localEngine.ensureLoaded(file.name, settings.preferGpuForLocalModel)
                            }.getOrDefault(false)
                            val backend = localEngine.getModelInfo(file.name)?.backendName
                            withContext(Dispatchers.Main) {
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
                    onClearError = { ModelDownloadManager.clearError() },
                    onActivateOrWarmUp = { activateAndWarmUp(model.id, model.fileName) },
                    onDelete = {
                        coroutineScope.launch {
                            if (isActive) {
                                localEngine.unload()
                                preferences.setLocalModelFileName("")
                            }
                            ModelDownloadManager.deleteModel(context, model.fileName)
                            if (warmupStatusText.contains(model.fileName) || warmupStatusText.contains(model.name)) {
                                warmupStatusText = ""
                            }
                            refreshTick++
                            Toast.makeText(context, "Deleted ${model.name}", Toast.LENGTH_SHORT).show()
                        }
                    },
                    onCopyLink = {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        cm?.setPrimaryClip(ClipData.newPlainText(model.name, model.downloadUrl))
                        Toast.makeText(context, "Direct download link copied", Toast.LENGTH_SHORT).show()
                    },
                    onOpenModelCard = {
                        runCatching {
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(model.modelCardUrl)))
                        }.onFailure {
                            Toast.makeText(context, "No browser available", Toast.LENGTH_SHORT).show()
                        }
                    },
                )
            }

            // 4. Behavior & Privacy Toggles
            item {
                HorizontalDivider()
                Spacer(modifier = Modifier.height(8.dp))
                Text("Voice, Performance & Privacy", style = MaterialTheme.typography.titleMedium)
                ToggleRow("Speak responses (TTS)", settings.ttsEnabled) {
                    coroutineScope.launch { preferences.setTtsEnabled(it) }
                }
                ToggleRow("Prefer offline speech recognition", settings.preferOfflineSpeech) {
                    coroutineScope.launch { preferences.setPreferOfflineSpeech(it) }
                }
                ToggleRow("Use GPU for local LLM (auto CPU fallback)", settings.preferGpuForLocalModel) {
                    coroutineScope.launch { preferences.setPreferGpu(it) }
                }
                ToggleRow("Scrub PII before cloud calls", settings.scrubPiiForCloud) {
                    coroutineScope.launch { preferences.setScrubPii(it) }
                }
                ToggleRow("Cloud fallback if local model missing", settings.cloudFallbackEnabled) {
                    coroutineScope.launch { preferences.setCloudFallback(it) }
                }
            }

            // 5. Encrypted API Keys (BYOK)
            item {
                HorizontalDivider()
                Spacer(modifier = Modifier.height(8.dp))
                Text("API Keys (Optional Cloud Backup - Tink Encrypted)", style = MaterialTheme.typography.titleMedium)
                Spacer(modifier = Modifier.height(6.dp))
                OutlinedTextField(
                    value = geminiKey,
                    onValueChange = { geminiKey = it },
                    label = { Text("Gemini API Key") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                )
                Spacer(modifier = Modifier.height(8.dp))
                OutlinedTextField(
                    value = openAiKey,
                    onValueChange = { openAiKey = it },
                    label = { Text("OpenAI API Key") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                )
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Button(
                        onClick = {
                            coroutineScope.launch {
                                secretVault.saveSecret(SecretVault.KEY_GEMINI, geminiKey)
                                secretVault.saveSecret(SecretVault.KEY_OPENAI, openAiKey)
                                Toast.makeText(context, "Keys updated in encrypted vault", Toast.LENGTH_SHORT).show()
                            }
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("Save Keys")
                    }
                    OutlinedButton(
                        onClick = {
                            coroutineScope.launch {
                                secretVault.clearSecret(SecretVault.KEY_GEMINI)
                                secretVault.clearSecret(SecretVault.KEY_OPENAI)
                                geminiKey = ""
                                openAiKey = ""
                                Toast.makeText(context, "Keys cleared", Toast.LENGTH_SHORT).show()
                            }
                        },
                    ) {
                        Text("Clear")
                    }
                }
            }

            // 6. Local Memory Vault
            item {
                HorizontalDivider()
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Local Memory Vault (${recentNotes.size})", style = MaterialTheme.typography.titleMedium)
                    if (recentNotes.isNotEmpty()) {
                        TextButton(
                            onClick = {
                                coroutineScope.launch {
                                    memoryDb.memoryDao().deleteAll()
                                    AgentRuntimeState.notifyMemoryChanged()
                                }
                            },
                        ) {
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
                        onValueChange = { newNoteText = it },
                        modifier = Modifier.weight(1f),
                        placeholder = { Text("Add a local memory note...") },
                        singleLine = true,
                    )
                    Button(
                        onClick = {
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
                    ) {
                        Text("Save")
                    }
                }
            }

            if (recentNotes.isEmpty()) {
                item {
                    Text(
                        text = "No saved memory entries yet.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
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
                            TextButton(
                                onClick = {
                                    coroutineScope.launch {
                                        memoryDb.memoryDao().deleteById(note.id)
                                        AgentRuntimeState.notifyMemoryChanged()
                                    }
                                },
                            ) {
                                Text("Delete")
                            }
                        }
                    }
                }
            }

            // 7. Recent Activity Log
            item {
                HorizontalDivider()
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Recent Activity (${logs.size})", style = MaterialTheme.typography.titleMedium)
                    if (logs.isNotEmpty()) {
                        TextButton(onClick = { AgentRuntimeState.clearLogs() }) {
                            Text("Clear")
                        }
                    }
                }
            }

            if (logs.isEmpty()) {
                item {
                    Text(
                        text = "Commands and voice errors will appear here for easy debugging.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                items(logs.take(15), key = { it.id }) { entry ->
                    val timeStr = remember(entry.timestamp) {
                        SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(entry.timestamp))
                    }
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(
                            containerColor = if (entry.isError) {
                                MaterialTheme.colorScheme.errorContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant
                            },
                        ),
                    ) {
                        Column(modifier = Modifier.padding(10.dp)) {
                            Text(
                                text = "$timeStr • ${entry.source} • ${entry.command}",
                                style = MaterialTheme.typography.labelSmall,
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(text = entry.result, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }

            item { Spacer(modifier = Modifier.height(24.dp)) }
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
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text = label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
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
                Spacer(modifier = Modifier.size(8.dp))
                Surface(
                    color = badgeBg,
                    shape = RoundedCornerShape(8.dp),
                ) {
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
            Text(
                text = model.notes,
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                text = compatibility.summary,
                style = MaterialTheme.typography.bodySmall,
                color = if (compatibility.level == CompatibilityLevel.INCOMPATIBLE) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            )

            // Storage comparison against current phone free space
            val storagePct = (compatibility.storagePercentOfFree * 100f).toInt()
            Text(
                text = if (installedSizeBytes != null) {
                    "Installed in app storage (${ModelCatalog.formatBytes(installedSizeBytes)})"
                } else {
                    "Storage impact: ${ModelCatalog.formatBytes(model.sizeBytes)} of ${ModelCatalog.formatBytes(specs.availableStorageBytes)} free (${storagePct}%)"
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

            // Active download progress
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

            // Error display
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

            // Warm-up indicator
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

            // Actions row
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
