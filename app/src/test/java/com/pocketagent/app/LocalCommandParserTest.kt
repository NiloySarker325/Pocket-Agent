package com.pocketagent.app

import com.pocketagent.app.agent.LocalCommandParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class LocalCommandParserTest {

    @Test
    fun `parses dismiss variations`() {
        for (phrase in listOf("close", "dismiss", "hide bubble", "close nexus", "never mind", "cancel")) {
            assertEquals("dismiss_overlay", LocalCommandParser.parse(phrase)?.tool)
        }
    }

    @Test
    fun `parses camera photo timer with numeric and word seconds`() {
        val c1 = LocalCommandParser.parse("take a photo in 5 seconds")
        assertEquals("take_photo_timer", c1?.tool)
        assertEquals("5", c1?.args?.get("seconds"))

        val c2 = LocalCommandParser.parse("Hey Nexus snap a picture in three secs")
        assertEquals("take_photo_timer", c2?.tool)
        assertEquals("3", c2?.args?.get("seconds"))

        val c3 = LocalCommandParser.parse("take a selfie")
        assertEquals("take_photo_timer", c3?.tool)
        assertEquals("3", c3?.args?.get("seconds"))
    }

    @Test
    fun `parses screenshot separately from photo`() {
        assertEquals("take_screenshot", LocalCommandParser.parse("take a screenshot")?.tool)
        assertEquals("take_screenshot", LocalCommandParser.parse("screenshot")?.tool)
    }

    @Test
    fun `parses close camera and lock screen timers`() {
        val close = LocalCommandParser.parse("close the camera in 10 seconds")
        assertEquals("close_camera_timer", close?.tool)
        assertEquals("10", close?.args?.get("seconds"))

        val lock = LocalCommandParser.parse("lock my phone in 5 seconds")
        assertEquals("lock_screen_timer", lock?.tool)
        assertEquals("5", lock?.args?.get("seconds"))
    }

    @Test
    fun `parses timers and alarms`() {
        val timer = LocalCommandParser.parse("set a timer for 5 minutes called tea")
        assertEquals("set_timer", timer?.tool)
        assertEquals("300", timer?.args?.get("seconds"))
        assertEquals("tea", timer?.args?.get("label"))

        val alarm = LocalCommandParser.parse("set an alarm for 7:30 am called gym")
        assertEquals("set_alarm", alarm?.tool)
        assertEquals("7", alarm?.args?.get("hour"))
        assertEquals("30", alarm?.args?.get("minute"))
        assertEquals("gym", alarm?.args?.get("label"))

        val pmAlarm = LocalCommandParser.parse("set alarm at 9 pm")
        assertEquals("set_alarm", pmAlarm?.tool)
        assertEquals("21", pmAlarm?.args?.get("hour"))
        assertEquals("0", pmAlarm?.args?.get("minute"))
    }

    @Test
    fun `parses memory vault commands`() {
        val save = LocalCommandParser.parse("remember that my parking spot is level 3B")
        assertEquals("save_memory", save?.tool)
        assertEquals("my parking spot is level 3B", save?.args?.get("content"))

        val search = LocalCommandParser.parse("search my memory for parking")
        assertEquals("search_memory", search?.tool)
        assertEquals("parking", search?.args?.get("query"))

        assertEquals("list_memories", LocalCommandParser.parse("show my memories")?.tool)
    }

    @Test
    fun `parses notes maps search dial and apps`() {
        val note = LocalCommandParser.parse("take a note buy oat milk and eggs")
        assertEquals("create_keep_note", note?.tool)
        assertEquals("buy oat milk and eggs", note?.args?.get("content"))

        val maps = LocalCommandParser.parse("open maps for coffee near me")
        assertEquals("open_maps", maps?.tool)
        assertEquals("coffee near me", maps?.args?.get("query"))

        val web = LocalCommandParser.parse("google best sushi nearby")
        assertEquals("web_search", web?.tool)
        assertEquals("best sushi nearby", web?.args?.get("query"))

        val dial = LocalCommandParser.parse("call 555-123-4567")
        assertEquals("dial_number", dial?.tool)
        assertEquals("555-123-4567", dial?.args?.get("number"))

        val app = LocalCommandParser.parse("open Chrome")
        assertEquals("open_app", app?.tool)
        assertEquals("Chrome", app?.args?.get("name"))

        val wifi = LocalCommandParser.parse("open wifi settings")
        assertEquals("open_settings", wifi?.tool)
        assertEquals("wifi", wifi?.args?.get("section"))

        val btToggle = LocalCommandParser.parse("turn on bluetooth")
        assertEquals("open_settings", btToggle?.tool)
        assertEquals("bluetooth", btToggle?.args?.get("section"))

        val batterySettings = LocalCommandParser.parse("battery settings")
        assertEquals("open_settings", batterySettings?.tool)
        assertEquals("battery", batterySettings?.args?.get("section"))
    }

    @Test
    fun `parses device controls navigation otp notifications and clipboard`() {
        assertEquals("true", LocalCommandParser.parse("turn on the flashlight")?.args?.get("enabled"))
        assertEquals("false", LocalCommandParser.parse("flashlight off")?.args?.get("enabled"))
        assertEquals("up", LocalCommandParser.parse("volume up")?.args?.get("direction"))
        assertEquals("mute", LocalCommandParser.parse("mute the phone")?.args?.get("direction"))
        assertEquals("go_home", LocalCommandParser.parse("go home")?.tool)
        assertEquals("go_back", LocalCommandParser.parse("go back")?.tool)
        assertEquals("open_recents", LocalCommandParser.parse("open recents")?.tool)
        assertEquals("scroll_down", LocalCommandParser.parse("scroll down")?.tool)
        assertEquals("scroll_up", LocalCommandParser.parse("scroll up")?.tool)
        assertEquals("get_latest_otp", LocalCommandParser.parse("what's my latest otp")?.tool)
        assertEquals("get_latest_otp", LocalCommandParser.parse("copy verification code")?.tool)
        assertEquals("read_notifications", LocalCommandParser.parse("read my notifications")?.tool)
        assertEquals("get_device_status", LocalCommandParser.parse("battery level")?.tool)
        assertEquals("read_clipboard", LocalCommandParser.parse("read my clipboard")?.tool)

        val copy = LocalCommandParser.parse("copy hello world to clipboard")
        assertEquals("copy_to_clipboard", copy?.tool)
        assertEquals("hello world", copy?.args?.get("text"))
    }

    @Test
    fun `parses reply and click and type commands`() {
        val reply = LocalCommandParser.parse("reply to Alice saying on my way")
        assertEquals("send_notification_reply", reply?.tool)
        assertEquals("alice", reply?.args?.get("sender_key"))
        assertEquals("on my way", reply?.args?.get("message"))

        val click = LocalCommandParser.parse("tap the Send button")
        assertEquals("click_text", click?.tool)
        assertEquals("Send", click?.args?.get("text"))

        val type = LocalCommandParser.parse("type good morning everyone")
        assertEquals("inject_text", type?.tool)
        assertEquals("good morning everyone", type?.args?.get("text"))
    }

    @Test
    fun `strips polite conversational prefixes for fast local routing`() {
        val openSettings = LocalCommandParser.parse("Hey Nexus, can you please open settings?")
        assertEquals("open_settings", openSettings?.tool)

        val flashlight = LocalCommandParser.parse("Could you just turn on the flashlight please")
        assertEquals("toggle_flashlight", flashlight?.tool)
        assertEquals("true", flashlight?.args?.get("enabled"))

        val app = LocalCommandParser.parse("Okay Nexus go ahead and open YouTube")
        assertEquals("open_app", app?.tool)
        assertEquals("YouTube", app?.args?.get("name"))
    }

    @Test
    fun `returns null for complex open-ended prompts`() {
        assertNull(LocalCommandParser.parse("Summarize the key information visible on screen."))
        assertNull(LocalCommandParser.parse("Suggest 3 short reply ideas for this conversation"))
        assertNull(LocalCommandParser.parse("Explain quantum entanglement simply"))
        assertNull(LocalCommandParser.parse("   "))
        assertNotNull(LocalCommandParser.parse("open keep"))
    }
}
