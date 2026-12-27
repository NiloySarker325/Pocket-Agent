package com.pocketagent.app.agent

/**
 * Regex-based offline command parser for common device actions.
 * Runs instantly without network access or a loaded LLM.
 */
object LocalCommandParser {

    private val numberWords = mapOf(
        "one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5,
        "six" to 6, "seven" to 7, "eight" to 8, "nine" to 9, "ten" to 10,
        "fifteen" to 15, "twenty" to 20, "thirty" to 30, "forty" to 40,
        "forty five" to 45, "sixty" to 60,
    )

    private val dismissRegex = Regex("""^(?:close|dismiss|hide|go away|never mind|nevermind|cancel)(?:\s+(?:overlay|bubble|nexus|this|it))?$""", RegexOption.IGNORE_CASE)
    private val takePhotoRegex = Regex("""(?:take|snap|capture|click)\s+(?:a\s+)?(?:picture|photo|selfie|pic)(?:\s+in\s+(\d+|one|two|three|four|five|six|seven|eight|nine|ten)\s*(?:seconds?|secs?|s))?""", RegexOption.IGNORE_CASE)
    private val closeCamRegex = Regex("""(?:shut\s+off|close|exit)\s+(?:the\s+)?camera(?:\s+in\s+(\d+|one|two|three|four|five|six|seven|eight|nine|ten)\s*(?:seconds?|secs?|s))?""", RegexOption.IGNORE_CASE)
    private val keepNoteRegex = Regex("""^(?:open\s+(?:google\s+)?keep(?:\s+note)?|create\s+(?:a\s+)?note|take\s+(?:a\s+)?notes?|write\s+(?:a\s+)?note|note\s+down)[:\s]+(.+)$""", RegexOption.IGNORE_CASE)
    private val saveMemoryRegex = Regex("""^(?:remember(?:\s+that|\s+this)?|save\s+(?:to\s+)?(?:memory|vault))[:\s]+(.+)$""", RegexOption.IGNORE_CASE)
    private val searchMemoryRegex = Regex("""^(?:search\s+(?:my\s+)?(?:memory|notes?|vault)(?:\s+for)?|what\s+did\s+i\s+(?:save|remember)\s+about|find\s+note(?:\s+about)?)\s+(.+)$""", RegexOption.IGNORE_CASE)
    private val listMemoryRegex = Regex("""^(?:show|list|read|view)\s+(?:my\s+)?(?:memories|memory|saved\s+notes?|vault)$""", RegexOption.IGNORE_CASE)
    private val mapsRegex = Regex("""^(?:navigate\s+to|directions\s+to|find\s+on\s+maps?|open\s+maps?(?:\s+for|\s+to)?|where\s+is)\s+(.+)$""", RegexOption.IGNORE_CASE)
    private val webSearchRegex = Regex("""^(?:search\s+(?:the\s+web|google|online)(?:\s+for)?|google|look\s+up)\s+(.+)$""", RegexOption.IGNORE_CASE)
    private val dialRegex = Regex("""^(?:call|dial|phone)\s+([\d+\-\s()]{3,})$""", RegexOption.IGNORE_CASE)
    private val typeRegex = Regex("""^(?:type|write|enter|insert)\s+(.+)$""", RegexOption.IGNORE_CASE)
    private val clickTextRegex = Regex("""^(?:tap|click|press)\s+(?:on\s+|the\s+)?(.+?)(?:\s+button)?$""", RegexOption.IGNORE_CASE)
    private val timerRegex = Regex("""^(?:set\s+(?:a\s+)?)?timer\s+(?:for\s+)?(\d+|one|two|three|four|five|ten|fifteen|twenty|thirty)\s*(seconds?|secs?|s|minutes?|mins?|m|hours?|hrs?|h)(?:\s+(?:called|named|for)\s+(.+))?$""", RegexOption.IGNORE_CASE)
    private val alarmRegex = Regex("""^set\s+(?:an\s+)?alarm\s+(?:for\s+|at\s+)?(\d{1,2})(?::(\d{2}))?\s*(am|pm)?(?:\s+(?:called|named|for)\s+(.+))?$""", RegexOption.IGNORE_CASE)
    private val openAppRegex = Regex("""^(?:open|launch|start)\s+(?:the\s+)?(.+?)(?:\s+app)?$""", RegexOption.IGNORE_CASE)
    private val flashlightOnRegex = Regex("""^(?:turn\s+on|enable|switch\s+on)\s+(?:the\s+)?(?:flashlight|torch|light)$|^flashlight\s+on$|^torch\s+on$""", RegexOption.IGNORE_CASE)
    private val flashlightOffRegex = Regex("""^(?:turn\s+off|disable|switch\s+off)\s+(?:the\s+)?(?:flashlight|torch|light)$|^flashlight\s+off$|^torch\s+off$""", RegexOption.IGNORE_CASE)
    private val volumeUpRegex = Regex("""^(?:turn\s+up|increase|raise)\s+(?:the\s+)?volume$|^volume\s+up$|^louder$""", RegexOption.IGNORE_CASE)
    private val volumeDownRegex = Regex("""^(?:turn\s+down|decrease|lower)\s+(?:the\s+)?volume$|^volume\s+down$|^quieter$""", RegexOption.IGNORE_CASE)
    private val muteRegex = Regex("""^(?:mute|silence)(?:\s+(?:the\s+)?(?:phone|volume|audio|sound))?$""", RegexOption.IGNORE_CASE)
    private val unmuteRegex = Regex("""^unmute(?:\s+(?:the\s+)?(?:phone|volume|audio|sound))?$""", RegexOption.IGNORE_CASE)
    private val lockRegex = Regex("""^lock\s+(?:the\s+|my\s+)?(?:screen|phone|device)(?:\s+in\s+(\d+)\s*(?:seconds?|secs?|s))?$""", RegexOption.IGNORE_CASE)
    private val goHomeRegex = Regex("""^(?:go\s+home|home\s+screen|go\s+to\s+home)$""", RegexOption.IGNORE_CASE)
    private val goBackRegex = Regex("""^(?:go\s+back|back)$""", RegexOption.IGNORE_CASE)
    private val recentsRegex = Regex("""^(?:show|open)\s+(?:recents?|recent\s+apps|app\s+switcher)$""", RegexOption.IGNORE_CASE)
    private val openNotificationsRegex = Regex("""^(?:open|pull\s+down|show)\s+(?:the\s+)?notification\s+(?:shade|panel|bar)$""", RegexOption.IGNORE_CASE)
    private val quickSettingsRegex = Regex("""^(?:open|show)\s+(?:the\s+)?quick\s+settings$""", RegexOption.IGNORE_CASE)
    private val readNotificationsRegex = Regex("""^(?:read|check|list|show|what\s+are)\s+(?:my\s+)?notifications?$""", RegexOption.IGNORE_CASE)
    private val otpRegex = Regex("""^(?:what(?:'s|\s+is)\s+(?:my|the)\s+(?:latest\s+)?(?:otp|code|verification\s+code)|(?:get|read|copy)\s+(?:the\s+|my\s+)?(?:latest\s+)?(?:otp|verification\s+code|code))$""", RegexOption.IGNORE_CASE)
    private val scrollDownRegex = Regex("""^scroll\s+down(?:\s+a\s+bit)?$|^page\s+down$""", RegexOption.IGNORE_CASE)
    private val scrollUpRegex = Regex("""^scroll\s+up(?:\s+a\s+bit)?$|^page\s+up$""", RegexOption.IGNORE_CASE)
    private val screenshotRegex = Regex("""^(?:take|capture)\s+(?:a\s+)?screenshot$|^screenshot$""", RegexOption.IGNORE_CASE)
    private val calendarRegex = Regex("""^(?:create|add|schedule|draft)\s+(?:a\s+)?(?:calendar\s+)?event(?:\s+(?:called|titled|for))?\s+(.+)$""", RegexOption.IGNORE_CASE)
    private val replyNotifRegex = Regex("""^reply\s+to\s+(.+?)\s+(?:saying|with|that)\s+(.+)$""", RegexOption.IGNORE_CASE)
    private val copyClipboardRegex = Regex("""^copy\s+(.+?)(?:\s+to\s+clipboard)?$""", RegexOption.IGNORE_CASE)
    private val readClipboardRegex = Regex("""^(?:what(?:'s|\s+is)\s+(?:in|on)\s+(?:my\s+)?clipboard|read\s+(?:my\s+)?clipboard)$""", RegexOption.IGNORE_CASE)
    private val statusRegex = Regex("""^(?:battery(?:\s+level|\s+status)?|what(?:'s|\s+is)\s+(?:my\s+)?battery|device\s+status|what\s+time\s+is\s+it|what(?:'s|\s+is)\s+the\s+(?:time|date)|current\s+(?:time|date))$""", RegexOption.IGNORE_CASE)
    private val settingsShortcutRegex = Regex("""^(?:open\s+|turn\s+(?:on|off)\s+|toggle\s+)?(wifi|wi-fi|bluetooth|display|sound|battery|location|storage|airplane\s+mode|settings)(?:\s+settings)?$""", RegexOption.IGNORE_CASE)

    private val politePrefixRegex = Regex(
        """^(?:(?:hey|ok|okay|yo)\s+)?(?:nexus[,\s]+)?(?:(?:can|could|would|will)\s+you\s+|please\s+|just\s+|help\s+me\s+|go\s+ahead\s+and\s+)*""",
        RegexOption.IGNORE_CASE,
    )
    private val politeSuffixRegex = Regex("""[,\s]+please$""", RegexOption.IGNORE_CASE)

    fun parse(rawTranscript: String): AgentToolCall? {
        val text = rawTranscript.trim()
            .replaceFirst(politePrefixRegex, "")
            .trim()
            .trimEnd('.', '!', '?')
            .replace(politeSuffixRegex, "")
            .trim()

        if (text.isBlank()) return null

        dismissRegex.find(text)?.let {
            return AgentToolCall("dismiss_overlay")
        }
        otpRegex.find(text)?.let {
            return AgentToolCall("get_latest_otp")
        }
        readNotificationsRegex.find(text)?.let {
            return AgentToolCall("read_notifications")
        }
        openNotificationsRegex.find(text)?.let {
            return AgentToolCall("open_notifications")
        }
        quickSettingsRegex.find(text)?.let {
            return AgentToolCall("open_quick_settings")
        }
        goHomeRegex.find(text)?.let {
            return AgentToolCall("go_home")
        }
        goBackRegex.find(text)?.let {
            return AgentToolCall("go_back")
        }
        recentsRegex.find(text)?.let {
            return AgentToolCall("open_recents")
        }
        scrollDownRegex.find(text)?.let {
            return AgentToolCall("scroll_down")
        }
        scrollUpRegex.find(text)?.let {
            return AgentToolCall("scroll_up")
        }
        flashlightOnRegex.find(text)?.let {
            return AgentToolCall("toggle_flashlight", mapOf("enabled" to "true"))
        }
        flashlightOffRegex.find(text)?.let {
            return AgentToolCall("toggle_flashlight", mapOf("enabled" to "false"))
        }
        volumeUpRegex.find(text)?.let {
            return AgentToolCall("adjust_volume", mapOf("direction" to "up"))
        }
        volumeDownRegex.find(text)?.let {
            return AgentToolCall("adjust_volume", mapOf("direction" to "down"))
        }
        muteRegex.find(text)?.let {
            return AgentToolCall("adjust_volume", mapOf("direction" to "mute"))
        }
        unmuteRegex.find(text)?.let {
            return AgentToolCall("adjust_volume", mapOf("direction" to "unmute"))
        }
        screenshotRegex.find(text)?.let {
            return AgentToolCall("take_screenshot")
        }
        statusRegex.find(text)?.let {
            return AgentToolCall("get_device_status")
        }
        readClipboardRegex.find(text)?.let {
            return AgentToolCall("read_clipboard")
        }
        listMemoryRegex.find(text)?.let {
            return AgentToolCall("list_memories")
        }
        settingsShortcutRegex.find(text)?.let { m ->
            return AgentToolCall("open_settings", mapOf("section" to m.groupValues[1].lowercase()))
        }
        takePhotoRegex.find(text)?.let { m ->
            val seconds = parseNumber(m.groupValues[1], default = 3).coerceIn(0, 30)
            return AgentToolCall("take_photo_timer", mapOf("seconds" to seconds.toString()))
        }
        closeCamRegex.find(text)?.let { m ->
            val seconds = parseNumber(m.groupValues[1], default = 0).coerceIn(0, 30)
            return AgentToolCall("close_camera_timer", mapOf("seconds" to seconds.toString()))
        }
        lockRegex.find(text)?.let { m ->
            val seconds = parseNumber(m.groupValues[1], default = 0).coerceIn(0, 30)
            return AgentToolCall("lock_screen_timer", mapOf("seconds" to seconds.toString()))
        }
        timerRegex.find(text)?.let { m ->
            val value = parseNumber(m.groupValues[1], default = 60).coerceAtLeast(1)
            val unit = m.groupValues[2].lowercase()
            val seconds = when {
                unit.startsWith("h") -> value * 3600
                unit.startsWith("m") -> value * 60
                else -> value
            }
            val label = m.groupValues[3].trim().ifBlank { "Nexus Timer" }
            return AgentToolCall("set_timer", mapOf("seconds" to seconds.toString(), "label" to label))
        }
        alarmRegex.find(text)?.let { m ->
            var hour = m.groupValues[1].toIntOrNull() ?: return@let
            val minute = m.groupValues[2].toIntOrNull() ?: 0
            val ampm = m.groupValues[3].lowercase()
            if (ampm == "pm" && hour in 1..11) hour += 12
            if (ampm == "am" && hour == 12) hour = 0
            if (hour in 0..23 && minute in 0..59) {
                val label = m.groupValues[4].trim().ifBlank { "Nexus Alarm" }
                return AgentToolCall(
                    "set_alarm",
                    mapOf("hour" to hour.toString(), "minute" to minute.toString(), "label" to label),
                )
            }
        }
        saveMemoryRegex.find(text)?.let { m ->
            val content = m.groupValues[1].trim()
            if (content.isNotBlank()) {
                return AgentToolCall("save_memory", mapOf("tag" to "voice", "content" to content))
            }
        }
        searchMemoryRegex.find(text)?.let { m ->
            val query = m.groupValues[1].trim()
            if (query.isNotBlank()) {
                return AgentToolCall("search_memory", mapOf("query" to query))
            }
        }
        keepNoteRegex.find(text)?.let { m ->
            val content = m.groupValues[1].trim()
            if (content.isNotBlank()) {
                return AgentToolCall("create_keep_note", mapOf("title" to "Voice Note", "content" to content))
            }
        }
        calendarRegex.find(text)?.let { m ->
            val title = m.groupValues[1].trim()
            if (title.isNotBlank()) {
                return AgentToolCall("draft_calendar_event", mapOf("title" to title))
            }
        }
        mapsRegex.find(text)?.let { m ->
            val query = m.groupValues[1].trim()
            if (query.isNotBlank()) {
                return AgentToolCall("open_maps", mapOf("query" to query))
            }
        }
        webSearchRegex.find(text)?.let { m ->
            val query = m.groupValues[1].trim()
            if (query.isNotBlank()) {
                return AgentToolCall("web_search", mapOf("query" to query))
            }
        }
        dialRegex.find(text)?.let { m ->
            val number = m.groupValues[1].trim()
            if (number.any { it.isDigit() }) {
                return AgentToolCall("dial_number", mapOf("number" to number))
            }
        }
        replyNotifRegex.find(text)?.let { m ->
            val sender = m.groupValues[1].trim()
            val message = m.groupValues[2].trim()
            if (sender.isNotBlank() && message.isNotBlank()) {
                return AgentToolCall(
                    "send_notification_reply",
                    mapOf("sender_key" to sender.lowercase(), "message" to message),
                )
            }
        }
        typeRegex.find(text)?.let { m ->
            val content = m.groupValues[1].trim()
            if (content.isNotBlank()) {
                return AgentToolCall("inject_text", mapOf("text" to content))
            }
        }
        clickTextRegex.find(text)?.let { m ->
            val target = m.groupValues[1].trim()
            if (target.isNotBlank()) {
                return AgentToolCall("click_text", mapOf("text" to target))
            }
        }
        copyClipboardRegex.find(text)?.let { m ->
            val content = m.groupValues[1].trim()
            if (content.isNotBlank()) {
                return AgentToolCall("copy_to_clipboard", mapOf("text" to content))
            }
        }
        openAppRegex.find(text)?.let { m ->
            val appName = m.groupValues[1].trim()
            // Avoid stealing compound questions like "open a note about X" or "open maps for X"
            if (appName.isNotBlank() && appName.split(" ").size <= 4) {
                return AgentToolCall("open_app", mapOf("name" to appName))
            }
        }

        return null
    }

    private fun parseNumber(raw: String, default: Int): Int {
        val cleaned = raw.trim().lowercase()
        if (cleaned.isBlank()) return default
        return cleaned.toIntOrNull() ?: numberWords[cleaned] ?: default
    }
}
