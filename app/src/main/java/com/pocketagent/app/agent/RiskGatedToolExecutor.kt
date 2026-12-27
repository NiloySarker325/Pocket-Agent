package com.pocketagent.app.agent

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.provider.MediaStore
import android.provider.Settings
import com.pocketagent.app.data.AgentRuntimeState
import com.pocketagent.app.data.MemoryEntry
import com.pocketagent.app.data.MemoryVaultDb
import com.pocketagent.app.service.AgentNotificationListener
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

interface DeviceActionBridge {
    fun getForegroundPackage(): String
    fun clickNodeById(tempId: Int): Boolean
    fun clickNodeByText(query: String): Boolean
    fun injectTextIntoFocusedField(text: String): Boolean
    fun scrollDown(): Boolean
    fun scrollUp(): Boolean
    fun triggerPixelCameraShutter(): Boolean
    fun goHome(): Boolean
    fun goBack(): Boolean
    fun openRecents(): Boolean
    fun openNotificationsShade(): Boolean
    fun openQuickSettings(): Boolean
    fun takeSystemScreenshot(): Boolean
    fun lockScreen(): Boolean
    fun sendInlineNotificationReply(senderKey: String, replyText: String): Boolean
}

/**
 * Executes tool calls according to their risk tier. Read-only and reversible
 * actions run immediately; higher-risk actions pause for user confirmation.
 */
class RiskGatedToolExecutor(
    private val context: Context,
    private val bridge: DeviceActionBridge,
    private val memoryDb: MemoryVaultDb,
    private val onSpeak: (String) -> Unit,
    private val onRequestApproval: (PendingApproval) -> Unit,
    private val requireSensitiveApproval: () -> Boolean = { true },
) {
    private val sensitiveActionKeywords = Regex(
        """\b(pay|buy|purchase|checkout|place order|send money|transfer|wire|delete|erase|remove account|uninstall|factory reset|format|wipe|confirm payment|authorize)\b""",
        RegexOption.IGNORE_CASE,
    )

    private val riskPolicy = mapOf(
        // Tier 0: Read-only / non-destructive
        "search_memory" to RiskTier.TIER_0_READ_ONLY,
        "list_memories" to RiskTier.TIER_0_READ_ONLY,
        "read_notifications" to RiskTier.TIER_0_READ_ONLY,
        "get_latest_otp" to RiskTier.TIER_0_READ_ONLY,
        "get_device_status" to RiskTier.TIER_0_READ_ONLY,
        "read_clipboard" to RiskTier.TIER_0_READ_ONLY,
        "dismiss_overlay" to RiskTier.TIER_0_READ_ONLY,
        // Tier 1: Autonomous actions (no prompt needed)
        "save_memory" to RiskTier.TIER_1_REVERSIBLE,
        "open_app" to RiskTier.TIER_1_REVERSIBLE,
        "open_settings" to RiskTier.TIER_1_REVERSIBLE,
        "create_keep_note" to RiskTier.TIER_1_REVERSIBLE,
        "open_maps" to RiskTier.TIER_1_REVERSIBLE,
        "web_search" to RiskTier.TIER_1_REVERSIBLE,
        "dial_number" to RiskTier.TIER_1_REVERSIBLE,
        "draft_calendar_event" to RiskTier.TIER_1_REVERSIBLE,
        "set_timer" to RiskTier.TIER_1_REVERSIBLE,
        "set_alarm" to RiskTier.TIER_1_REVERSIBLE,
        "toggle_flashlight" to RiskTier.TIER_1_REVERSIBLE,
        "adjust_volume" to RiskTier.TIER_1_REVERSIBLE,
        "copy_to_clipboard" to RiskTier.TIER_1_REVERSIBLE,
        "scroll_down" to RiskTier.TIER_1_REVERSIBLE,
        "scroll_up" to RiskTier.TIER_1_REVERSIBLE,
        "go_home" to RiskTier.TIER_1_REVERSIBLE,
        "go_back" to RiskTier.TIER_1_REVERSIBLE,
        "open_recents" to RiskTier.TIER_1_REVERSIBLE,
        "open_notifications" to RiskTier.TIER_1_REVERSIBLE,
        "open_quick_settings" to RiskTier.TIER_1_REVERSIBLE,
        "take_screenshot" to RiskTier.TIER_1_REVERSIBLE,
        "inject_text" to RiskTier.TIER_1_REVERSIBLE,
        "take_photo_timer" to RiskTier.TIER_1_REVERSIBLE,
        "close_camera_timer" to RiskTier.TIER_1_REVERSIBLE,
        "click_node" to RiskTier.TIER_1_REVERSIBLE,
        "click_text" to RiskTier.TIER_1_REVERSIBLE,
        "lock_screen_timer" to RiskTier.TIER_1_REVERSIBLE,
        // Tier 2: Sensitive outbound actions only
        "send_notification_reply" to RiskTier.TIER_2_REQUIRES_OK,
    )

    private fun needsApproval(call: AgentToolCall): Boolean {
        val baseTier = riskPolicy[call.tool] ?: RiskTier.TIER_2_REQUIRES_OK
        if (baseTier == RiskTier.TIER_2_REQUIRES_OK) {
            return if (call.tool == "send_notification_reply") requireSensitiveApproval() else true
        }
        // Still pause if a UI tap specifically targets a payment or destructive button
        if (call.tool == "click_text" && requireSensitiveApproval()) {
            val target = call.args["text"].orEmpty()
            if (sensitiveActionKeywords.containsMatchIn(target)) return true
        }
        return false
    }

    suspend fun dispatch(call: AgentToolCall): String {
        if (needsApproval(call)) {
            val summary = formatApprovalSummary(call)
            onRequestApproval(
                PendingApproval(
                    call = call,
                    summary = summary,
                    onApprove = { executeSafely(call) },
                    onDeny = { onSpeak("Cancelled.") },
                ),
            )
            return "Awaiting your approval for ${call.tool}."
        }
        return executeSafely(call)
    }

    private suspend fun executeSafely(call: AgentToolCall): String {
        return runCatching {
            executeInternal(call)
        }.getOrElse { err ->
            val msg = "Action '${call.tool}' failed: ${err.localizedMessage ?: err::class.java.simpleName}"
            AgentRuntimeState.recordLog("Action", call.tool, msg, isError = true)
            msg
        }
    }

    private fun formatApprovalSummary(call: AgentToolCall): String = when (call.tool) {
        "click_node" -> "Tap UI element #${call.args["node_id"]}?"
        "click_text" -> "Tap \"${call.args["text"]}\" on screen?"
        "send_notification_reply" -> "Send reply \"${call.args["message"]}\" to \"${call.args["sender_key"]}\"?"
        "lock_screen_timer" -> {
            val sec = call.args["seconds"]?.toIntOrNull() ?: 0
            if (sec > 0) "Lock your screen in $sec seconds?" else "Lock your screen now?"
        }
        else -> "Allow '${call.tool}' with ${call.args}?"
    }

    private suspend fun executeInternal(call: AgentToolCall): String {
        return when (call.tool) {
        "dismiss_overlay" -> "Dismissed."
        "go_home" -> if (bridge.goHome()) "Returned Home." else "Could not go Home."
        "go_back" -> if (bridge.goBack()) "Navigated back." else "Could not go back."
        "open_recents" -> if (bridge.openRecents()) "Opened recent apps." else "Could not open recents."
        "open_notifications" -> if (bridge.openNotificationsShade()) "Opened notification shade." else "Could not open notifications."
        "open_quick_settings" -> if (bridge.openQuickSettings()) "Opened Quick Settings." else "Could not open Quick Settings."
        "take_screenshot" -> if (bridge.takeSystemScreenshot()) "Screenshot captured." else "Screenshot failed."

        "save_memory" -> {
            val content = call.args["content"].orEmpty().trim()
            if (content.isBlank()) return "Nothing to save."
            memoryDb.memoryDao().insert(
                MemoryEntry(
                    tag = call.args["tag"]?.ifBlank { "general" } ?: "general",
                    content = content,
                    sourceApp = bridge.getForegroundPackage().ifBlank { "Nexus" },
                ),
            )
            AgentRuntimeState.notifyMemoryChanged()
            "Saved to local vault: \"$content\""
        }

        "search_memory" -> {
            val q = call.args["query"].orEmpty().trim()
            val hits = memoryDb.memoryDao().search(q)
            if (hits.isEmpty()) "No matching local notes found for \"$q\"."
            else hits.joinToString("\n") { "• [${it.tag}] ${it.content}" }
        }

        "list_memories" -> {
            val items = memoryDb.memoryDao().recent().take(10)
            if (items.isEmpty()) "Your local memory vault is empty."
            else items.joinToString("\n") { "• [${it.tag}] ${it.content}" }
        }

        "read_notifications" -> {
            val items = AgentNotificationListener.getRecentNotifications(8)
            if (items.isEmpty()) "No active notifications captured. Ensure Notification Listener is enabled."
            else items.joinToString("\n") { n ->
                val replyHint = if (n.hasReplyAction) " [Replyable]" else ""
                "• ${n.title}: ${n.text.take(90)}$replyHint"
            }
        }

        "get_latest_otp" -> {
            val code = AgentNotificationListener.getLatestOtp()
            if (code == null) {
                "No recent OTP/verification code found."
            } else {
                copyTextToClipboard("Nexus OTP", code)
                "Latest code: $code (copied to clipboard)."
            }
        }

        "get_device_status" -> buildDeviceStatus()

        "copy_to_clipboard" -> {
            val text = call.args["text"].orEmpty()
            if (text.isBlank()) "Nothing to copy."
            else {
                copyTextToClipboard("Nexus", text)
                "Copied to clipboard."
            }
        }

        "read_clipboard" -> {
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val clipText = clipboard.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()
            if (clipText.isNullOrBlank()) "Clipboard is empty." else "Clipboard: $clipText"
        }

        "open_app" -> launchAppByName(call.args["name"].orEmpty())
        "open_settings" -> openSettingsSection(call.args["section"].orEmpty())

        "create_keep_note" -> createNote(
            title = call.args["title"].orEmpty().ifBlank { "Voice Note" },
            body = call.args["content"].orEmpty(),
        )

        "open_maps" -> {
            val q = Uri.encode(call.args["query"].orEmpty())
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=$q"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivitySafe(intent, "Opened Maps for \"${call.args["query"]}\".") {
                val web = Intent(Intent.ACTION_VIEW, Uri.parse("https://maps.google.com/?q=$q"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                startActivitySafe(web, "Opened Maps in browser.") { "No maps or browser app found." }
            }
        }

        "web_search" -> {
            val query = call.args["query"].orEmpty()
            val searchIntent = Intent(Intent.ACTION_WEB_SEARCH).apply {
                putExtra("query", query)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivitySafe(searchIntent, "Searching web for \"$query\".") {
                val browser = Intent(
                    Intent.ACTION_VIEW,
                    Uri.parse("https://www.google.com/search?q=${Uri.encode(query)}"),
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                startActivitySafe(browser, "Opened web search for \"$query\".") { "No browser available." }
            }
        }

        "dial_number" -> {
            val num = call.args["number"].orEmpty().trim()
            val dialIntent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:${Uri.encode(num)}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivitySafe(dialIntent, "Opened dialer for $num.") { "No phone dialer app found." }
        }

        "draft_calendar_event" -> {
            val intent = Intent(Intent.ACTION_INSERT).apply {
                data = CalendarContract.Events.CONTENT_URI
                putExtra(CalendarContract.Events.TITLE, call.args["title"].orEmpty())
                putExtra(CalendarContract.Events.EVENT_LOCATION, call.args["location"].orEmpty())
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivitySafe(intent, "Opened Calendar event draft.") { "No Calendar app installed." }
        }

        "set_timer" -> {
            val seconds = (call.args["seconds"]?.toIntOrNull() ?: 60).coerceIn(1, 86400)
            val label = call.args["label"]?.ifBlank { "Nexus Timer" } ?: "Nexus Timer"
            val intent = Intent(AlarmClock.ACTION_SET_TIMER).apply {
                putExtra(AlarmClock.EXTRA_LENGTH, seconds)
                putExtra(AlarmClock.EXTRA_MESSAGE, label)
                putExtra(AlarmClock.EXTRA_SKIP_UI, false)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivitySafe(intent, "Timer set for ${formatDuration(seconds)}.") { "No Clock app supports timers." }
        }

        "set_alarm" -> {
            val hour = (call.args["hour"]?.toIntOrNull() ?: return "Invalid alarm hour.").coerceIn(0, 23)
            val minute = (call.args["minute"]?.toIntOrNull() ?: 0).coerceIn(0, 59)
            val label = call.args["label"]?.ifBlank { "Nexus Alarm" } ?: "Nexus Alarm"
            val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
                putExtra(AlarmClock.EXTRA_HOUR, hour)
                putExtra(AlarmClock.EXTRA_MINUTES, minute)
                putExtra(AlarmClock.EXTRA_MESSAGE, label)
                putExtra(AlarmClock.EXTRA_SKIP_UI, false)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivitySafe(intent, "Alarm set for %02d:%02d.".format(hour, minute)) { "No Clock app available." }
        }

        "toggle_flashlight" -> {
            val enable = call.args["enabled"]?.toBooleanStrictOrNull() ?: true
            toggleTorch(enable)
        }

        "adjust_volume" -> adjustDeviceVolume(call.args["direction"].orEmpty())

        "inject_text" -> {
            val ok = bridge.injectTextIntoFocusedField(call.args["text"].orEmpty())
            if (ok) "Inserted text into field." else "No editable input field focused."
        }

        "scroll_down" -> if (bridge.scrollDown()) "Scrolled down." else "Cannot scroll further."
        "scroll_up" -> if (bridge.scrollUp()) "Scrolled up." else "Cannot scroll further."

        "click_node" -> {
            val id = call.args["node_id"]?.toIntOrNull() ?: return "Invalid node_id."
            if (bridge.clickNodeById(id)) "Clicked element #$id." else "Element #$id not found."
        }

        "click_text" -> {
            val label = call.args["text"].orEmpty()
            if (bridge.clickNodeByText(label)) "Tapped \"$label\"." else "Could not find \"$label\" on screen."
        }

        "take_photo_timer" -> {
            val sec = (call.args["seconds"]?.toIntOrNull() ?: 3).coerceIn(0, 30)
            val fg = bridge.getForegroundPackage()
            if (!fg.contains("camera", ignoreCase = true)) {
                val cam = context.packageManager.getLaunchIntentForPackage("com.google.android.GoogleCamera")
                    ?: Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)
                cam.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                val opened = runCatching { context.startActivity(cam) }.isSuccess
                if (!opened) return "No camera app found."
                delay(1400)
            }
            for (i in sec downTo 1) {
                onSpeak(i.toString())
                delay(1000)
            }
            val snapped = bridge.triggerPixelCameraShutter()
            if (snapped) "Photo taken." else "Could not locate shutter button."
        }

        "close_camera_timer" -> {
            val sec = (call.args["seconds"]?.toIntOrNull() ?: 0).coerceIn(0, 30)
            if (sec > 0) delay(sec * 1000L)
            bridge.goHome()
            onSpeak("Camera closed.")
            "Closed camera."
        }

        "lock_screen_timer" -> {
            val sec = (call.args["seconds"]?.toIntOrNull() ?: 0).coerceIn(0, 30)
            if (sec > 0) delay(sec * 1000L)
            if (bridge.lockScreen()) "Locked screen." else "Could not lock screen."
        }

        "send_notification_reply" -> {
            val key = call.args["sender_key"].orEmpty()
            val msg = call.args["message"].orEmpty()
            if (bridge.sendInlineNotificationReply(key, msg)) "Reply sent to $key." else "No active reply action for \"$key\"."
        }

        else -> "Unknown tool: ${call.tool}"
        }
    }

    private fun startActivitySafe(
        intent: Intent,
        successMessage: String,
        onFailure: () -> String,
    ): String {
        return runCatching {
            context.startActivity(intent)
            successMessage
        }.getOrElse { onFailure() }
    }

    private fun launchAppByName(targetName: String): String {
        val cleaned = targetName.trim()
        if (cleaned.isBlank()) return "Please specify an app name."

        val pm = context.packageManager
        val mainIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = pm.queryIntentActivities(mainIntent, 0)

        // Exact match first, then startsWith, then contains
        val exact = apps.firstOrNull {
            it.loadLabel(pm).toString().equals(cleaned, ignoreCase = true)
        }
        val prefix = apps.firstOrNull {
            it.loadLabel(pm).toString().startsWith(cleaned, ignoreCase = true)
        }
        val contains = apps.firstOrNull {
            it.loadLabel(pm).toString().contains(cleaned, ignoreCase = true) ||
                it.activityInfo.packageName.contains(cleaned, ignoreCase = true)
        }
        val match = exact ?: prefix ?: contains ?: return "App '$cleaned' not found."

        val launch = pm.getLaunchIntentForPackage(match.activityInfo.packageName)
            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ?: return "Cannot launch ${match.activityInfo.packageName}."

        return startActivitySafe(launch, "Opened ${match.loadLabel(pm)}.") {
            "Failed to open ${match.loadLabel(pm)}."
        }
    }

    private fun openSettingsSection(section: String): String {
        val action = when (section.lowercase()) {
            "wifi", "wi-fi" -> Settings.ACTION_WIFI_SETTINGS
            "bluetooth" -> Settings.ACTION_BLUETOOTH_SETTINGS
            "display" -> Settings.ACTION_DISPLAY_SETTINGS
            "sound" -> Settings.ACTION_SOUND_SETTINGS
            "battery" -> Intent.ACTION_POWER_USAGE_SUMMARY
            "location" -> Settings.ACTION_LOCATION_SOURCE_SETTINGS
            "storage" -> Settings.ACTION_INTERNAL_STORAGE_SETTINGS
            "airplane mode" -> Settings.ACTION_AIRPLANE_MODE_SETTINGS
            else -> Settings.ACTION_SETTINGS
        }
        val intent = Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return startActivitySafe(intent, "Opened ${section.ifBlank { "system" }} settings.") {
            startActivitySafe(
                Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                "Opened Settings.",
            ) { "Could not open Settings." }
        }
    }

    private suspend fun createNote(title: String, body: String): String {
        if (body.isBlank()) return "Note text was empty."
        val keepIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            `package` = "com.google.android.keep"
            putExtra(Intent.EXTRA_SUBJECT, title)
            putExtra(Intent.EXTRA_TEXT, body)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val openedKeep = runCatching { context.startActivity(keepIntent) }.isSuccess
        // Always mirror into local memory vault so notes are never lost even without Keep
        memoryDb.memoryDao().insert(
            MemoryEntry(
                tag = if (openedKeep) "keep" else "note",
                content = body,
                sourceApp = if (openedKeep) "Google Keep" else "Nexus",
            ),
        )
        AgentRuntimeState.notifyMemoryChanged()
        return if (openedKeep) {
            "Opened Google Keep and saved copy locally."
        } else {
            "Saved note locally (Google Keep not installed)."
        }
    }

    private fun toggleTorch(enable: Boolean): String {
        val cm = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val cameraId = cm.cameraIdList.firstOrNull { id ->
            cm.getCameraCharacteristics(id).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        } ?: return "No flashlight available on this device."
        return runCatching {
            cm.setTorchMode(cameraId, enable)
            if (enable) "Flashlight turned on." else "Flashlight turned off."
        }.getOrElse { "Could not toggle flashlight: ${it.localizedMessage}" }
    }

    private fun adjustDeviceVolume(direction: String): String {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val stream = AudioManager.STREAM_MUSIC
        return when (direction.lowercase()) {
            "up" -> {
                am.adjustStreamVolume(stream, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
                "Volume turned up."
            }
            "down" -> {
                am.adjustStreamVolume(stream, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
                "Volume turned down."
            }
            "mute" -> {
                am.adjustStreamVolume(stream, AudioManager.ADJUST_MUTE, AudioManager.FLAG_SHOW_UI)
                "Audio muted."
            }
            "unmute" -> {
                am.adjustStreamVolume(stream, AudioManager.ADJUST_UNMUTE, AudioManager.FLAG_SHOW_UI)
                "Audio unmuted."
            }
            else -> "Unknown volume direction: $direction"
        }
    }

    private fun buildDeviceStatus(): String {
        val batteryIntent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = batteryIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = batteryIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val status = batteryIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL
        val pct = if (level >= 0 && scale > 0) (level * 100) / scale else -1

        val now = SimpleDateFormat("EEE, MMM d • h:mm a", Locale.getDefault()).format(Date())
        val batteryLine = if (pct >= 0) "$pct%${if (charging) " (charging)" else ""}" else "Unknown"
        return "$now\nBattery: $batteryLine\nForeground app: ${bridge.getForegroundPackage().ifBlank { "Unknown" }}"
    }

    private fun copyTextToClipboard(label: String, text: String) {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
    }

    private fun formatDuration(totalSeconds: Int): String {
        val h = totalSeconds / 3600
        val m = (totalSeconds % 3600) / 60
        val s = totalSeconds % 60
        return buildString {
            if (h > 0) append("${h}h ")
            if (m > 0) append("${m}m ")
            if (s > 0 || isEmpty()) append("${s}s")
        }.trim()
    }
}
