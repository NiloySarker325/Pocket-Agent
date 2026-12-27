package com.pocketagent.app.service

import android.app.Notification
import android.app.RemoteInput
import android.content.Intent
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.pocketagent.app.data.AgentRuntimeState
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

data class CapturedNotification(
    val key: String,
    val packageName: String,
    val title: String,
    val text: String,
    val timestamp: Long,
    val hasReplyAction: Boolean,
)

/**
 * Listens for notifications to cache recent items, capture short-lived OTP codes
 * in memory, and keep inline reply hooks for confirmation-gated replies.
 */
class AgentNotificationListener : NotificationListenerService() {

    data class ReplyHook(
        val notificationKey: String,
        val senderLabel: String,
        val action: Notification.Action,
        val remoteInput: RemoteInput,
    )

    companion object {
        private const val MAX_RECENT_NOTIFICATIONS = 25

        @Volatile var latestOtpCode: String? = null
            private set
        @Volatile var latestOtpTimestamp: Long = 0L
            private set

        private val replyHooks = ConcurrentHashMap<String, ReplyHook>()
        private val recentNotifications = CopyOnWriteArrayList<CapturedNotification>()
        private val otpKeywordRegex = Regex("""\b(otp|code|verify|verification|passcode|pin|2fa|one[- ]time)\b""", RegexOption.IGNORE_CASE)
        private val otpDigitsRegex = Regex("""\b(\d{4,8})\b""")

        /** Exposed for deterministic unit testing. */
        fun extractOtp(text: String): String? {
            if (!otpKeywordRegex.containsMatchIn(text)) return null
            return otpDigitsRegex.findAll(text)
                .map { it.groupValues[1] }
                .firstOrNull { candidate ->
                    // Skip obvious years like 2025/2026 when preceded by nothing else
                    !(candidate.length == 4 && candidate.toIntOrNull() in 1990..2035 &&
                        text.contains("©"))
                }
        }

        fun getRecentNotifications(limit: Int = 10): List<CapturedNotification> =
            recentNotifications.take(limit.coerceAtLeast(1))

        fun getLatestOtp(): String? {
            val code = latestOtpCode ?: return null
            // Expire OTPs older than 15 minutes
            if (System.currentTimeMillis() - latestOtpTimestamp > 15 * 60 * 1000L) {
                latestOtpCode = null
                return null
            }
            return code
        }

        fun clearOtp() {
            latestOtpCode = null
            latestOtpTimestamp = 0L
        }

        fun replyToSender(senderKey: String, message: String): Boolean {
            val query = senderKey.trim().lowercase()
            if (query.isEmpty() || message.isBlank()) return false

            val hook = replyHooks[query]
                ?: replyHooks.entries.firstOrNull { it.key.contains(query) }?.value
                ?: return false

            val fillIn = Intent()
            val results = Bundle().apply {
                putCharSequence(hook.remoteInput.resultKey, message)
            }
            RemoteInput.addResultsToIntent(arrayOf(hook.remoteInput), fillIn, results)
            return runCatching {
                hook.action.actionIntent.send(null, 0, fillIn)
                true
            }.getOrDefault(false)
        }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        AgentRuntimeState.setNotificationListenerConnected(true)
    }

    override fun onListenerDisconnected() {
        AgentRuntimeState.setNotificationListenerConnected(false)
        super.onListenerDisconnected()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (sbn.packageName == packageName) return

        val extras = sbn.notification.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val text = (extras.getCharSequence(Notification.EXTRA_BIG_TEXT)
            ?: extras.getCharSequence(Notification.EXTRA_TEXT))
            ?.toString()
            ?.trim()
            .orEmpty()

        if (title.isBlank() && text.isBlank()) return

        // 1. Auto-capture 4-8 digit OTP codes in volatile memory (never written to disk)
        extractOtp("$title $text")?.let { code ->
            latestOtpCode = code
            latestOtpTimestamp = System.currentTimeMillis()
        }

        // 2. Cache RemoteInput actions for Tier-2 gated inline replies
        var hasReply = false
        sbn.notification.actions?.forEach { action ->
            val ri = action.remoteInputs?.firstOrNull()
            if (ri != null && title.isNotBlank()) {
                replyHooks[title.lowercase()] = ReplyHook(sbn.key, title, action, ri)
                hasReply = true
            }
        }

        // 3. Keep bounded recent notification feed in memory
        val captured = CapturedNotification(
            key = sbn.key,
            packageName = sbn.packageName,
            title = title.ifBlank { sbn.packageName.substringAfterLast('.') },
            text = text,
            timestamp = sbn.postTime,
            hasReplyAction = hasReply,
        )
        recentNotifications.removeAll { it.key == sbn.key }
        recentNotifications.add(0, captured)
        while (recentNotifications.size > MAX_RECENT_NOTIFICATIONS) {
            recentNotifications.removeAt(recentNotifications.lastIndex)
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        replyHooks.entries.removeIf { it.value.notificationKey == sbn.key }
        recentNotifications.removeAll { it.key == sbn.key }
    }
}
