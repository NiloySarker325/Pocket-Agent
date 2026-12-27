package com.pocketagent.app

import com.pocketagent.app.security.PiiScrubber
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PiiScrubberTest {

    @Test
    fun `redacts and restores email phone card and ssn`() {
        val original = "Email john@example.com or call (555) 123-4567. Card 4111-2222-3333-4444, SSN 123-45-6789."
        val redacted = PiiScrubber.redact(original)

        assertFalse(redacted.sanitizedText.contains("john@example.com"))
        assertFalse(redacted.sanitizedText.contains("555"))
        assertFalse(redacted.sanitizedText.contains("4111"))
        assertFalse(redacted.sanitizedText.contains("123-45-6789"))

        assertTrue(redacted.sanitizedText.contains("[EMAIL_1]"))
        assertTrue(redacted.sanitizedText.contains("[PHONE_1]"))
        assertTrue(redacted.sanitizedText.contains("[CARD_1]"))
        assertTrue(redacted.sanitizedText.contains("[SSN_1]"))

        assertEquals(original, redacted.restore(redacted.sanitizedText))
    }

    @Test
    fun `reuses same token for duplicate pii values`() {
        val input = "Send to a@b.com and cc a@b.com"
        val redacted = PiiScrubber.redact(input)
        assertEquals("Send to [EMAIL_1] and cc [EMAIL_1]", redacted.sanitizedText)
        assertEquals(1, redacted.tokenMap.size)
        assertEquals(input, redacted.restore(redacted.sanitizedText))
    }
}
