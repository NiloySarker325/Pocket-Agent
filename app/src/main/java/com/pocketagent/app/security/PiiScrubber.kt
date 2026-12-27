package com.pocketagent.app.security

data class RedactedPayload(
    val sanitizedText: String,
    val tokenMap: Map<String, String>,
) {
    fun restore(response: String): String {
        var out = response
        tokenMap.forEach { (placeholder, original) ->
            out = out.replace(placeholder, original)
        }
        return out
    }
}

/**
 * Replaces emails, phone numbers, card numbers, and SSNs with placeholders
 * before sending text to cloud models, then restores them in the response.
 */
object PiiScrubber {
    private val ssnRegex = Regex("""\b\d{3}-\d{2}-\d{4}\b""")
    private val cardOrAccountRegex = Regex("""\b(?:\d{4}[-\s]?){3}\d{4}\b""")
    private val emailRegex = Regex("""[a-zA-Z0-9._%+-]+@[a-zA-Z0-9.-]+\.[a-zA-Z]{2,}""")
    private val phoneRegex = Regex("""(?<!\w)(\+?1[-.\s]?)?\(?\d{3}\)?[-.\s]?\d{3}[-.\s]?\d{4}(?!\w)""")

    fun redact(input: String): RedactedPayload {
        val map = linkedMapOf<String, String>()
        var text = input

        fun replacePattern(regex: Regex, prefix: String) {
            var idx = 1
            text = regex.replace(text) { match ->
                val value = match.value
                val existing = map.entries.firstOrNull { it.value == value }?.key
                if (existing != null) {
                    existing
                } else {
                    val token = "[${prefix}_${idx++}]"
                    map[token] = value
                    token
                }
            }
        }

        replacePattern(cardOrAccountRegex, "CARD")
        replacePattern(ssnRegex, "SSN")
        replacePattern(emailRegex, "EMAIL")
        replacePattern(phoneRegex, "PHONE")
        return RedactedPayload(text, map)
    }
}
