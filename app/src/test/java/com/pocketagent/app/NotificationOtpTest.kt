package com.pocketagent.app

import com.pocketagent.app.service.AgentNotificationListener
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NotificationOtpTest {

    @Test
    fun `extracts 4 6 and 8 digit otp codes`() {
        assertEquals("482910", AgentNotificationListener.extractOtp("Your verification code is 482910."))
        assertEquals("7392", AgentNotificationListener.extractOtp("Use OTP 7392 to sign in"))
        assertEquals("12345678", AgentNotificationListener.extractOtp("Your 2FA passcode: 12345678"))
    }

    @Test
    fun `ignores messages without otp keywords`() {
        assertNull(AgentNotificationListener.extractOtp("Meet me at room 482910 tomorrow"))
        assertNull(AgentNotificationListener.extractOtp("Your order #123456 shipped!"))
    }
}
