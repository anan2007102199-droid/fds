package app.fds

import app.fds.relay.RelayLogic
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RelayLogicTest {
    @Test fun fullControlScopesAreNarrowAndExplicit() {
        fun scope(id: String, path: String = "repos/fds/app/Main.kt", full: Boolean = true,
                  low: Boolean = true, always: Boolean = false) =
            RelayLogic.sessionScope(RelayLogic.Mapped(id, buildJsonObject {
                put("path", path)
                put("repo", "owner/fds")
            }), full, low, always)
        assertEquals("repos/fds/", scope("code.write"))
        assertEquals("repos/other/", scope("code.edit", "repos/other/file.kt"))
        assertEquals("owner/fds", scope("gh.runs"))
        assertNull(scope("code.write", full = false))
        assertNull(scope("code.write", low = false))
        assertNull(scope("code.write", always = true))
        for (path in listOf("repos/fds/../other/key", "repos/fds//x", "files/test", "/repos/fds/a"))
            assertNull(scope("code.read", path))
        for (id in listOf("gh.push", "gh.dispatch", "root.shell", "code.exec", "code.rm",
                "fs.delete", "screen.tap", "screen.type_text", "web.call", "unlisted"))
            assertNull(scope(id))
    }

    private val apps = listOf("设置" to "com.android.settings", "设置向导" to "com.x.wizard", "微信" to "com.tencent.mm")

    @Test
    fun picksExactNameFirst() {
        assertEquals("com.android.settings", RelayLogic.pickPackage(apps, "设置"))
        assertEquals("com.tencent.mm", RelayLogic.pickPackage(apps, "com.tencent.mm"))
        assertEquals("com.x.wizard", RelayLogic.pickPackage(apps, "向导"))
        assertNull(RelayLogic.pickPackage(apps, "抖音"))
    }

    @Test
    fun mapsTools() {
        val tap = RelayLogic.map("screen_tap", buildJsonObject { put("text", "电池") }) { null }
        assertEquals("screen.tap", tap.mapped!!.toolId)
        val point = RelayLogic.map("screen_tap", buildJsonObject { put("x", 10.6); put("y", 20) }) { null }
        assertEquals("screen.tap_point", point.mapped!!.toolId)
        assertEquals(JsonPrimitive(10), point.mapped!!.args["x"])
        assertNotNull(RelayLogic.map("screen_tap", buildJsonObject { }) { null }.error)
        val open = RelayLogic.map("open_app", buildJsonObject { put("name", "设置") }) { RelayLogic.pickPackage(apps, it) }
        assertEquals(JsonPrimitive("com.android.settings"), open.mapped!!.args["package"])
        assertNotNull(RelayLogic.map("open_app", buildJsonObject { put("name", "抖音") }) { null }.error)
        assertNotNull(RelayLogic.map("rm_rf", buildJsonObject { }) { null }.error)
        assertEquals("screen.read", RelayLogic.map("screen_read", buildJsonObject { }) { null }.mapped!!.toolId)
    }

    @Test
    fun urlAndBackoff() {
        assertNull(RelayLogic.checkUrl("wss://fds-relay.abc.workers.dev/phone/abcdefghijklmnop1234"))
        assertNotNull(RelayLogic.checkUrl("https://fds-relay.abc.workers.dev/phone/abcdefghijklmnop1234"))
        assertNotNull(RelayLogic.checkUrl("wss://fds-relay.abc.workers.dev/mcp/abcdefghijklmnop1234"))
        assertNotNull(RelayLogic.checkUrl("wss://fds-relay.abc.workers.dev/phone/short"))
        assertEquals(2L, RelayLogic.backoffSeconds(0))
        assertEquals(60L, RelayLogic.backoffSeconds(10))
    }

    @Test
    fun longWaitsAreCapped() {
        val m = RelayLogic.fitTimeout(RelayLogic.Mapped("gh.runs", buildJsonObject { put("repo", "a/b"); put("wait_seconds", 240) }))
        assertEquals("80", (m.args["wait_seconds"] as JsonPrimitive).content)
        assertEquals("a/b", (m.args["repo"] as JsonPrimitive).content)
        val k = RelayLogic.fitTimeout(RelayLogic.Mapped("screen.read", buildJsonObject { }))
        assertEquals("screen.read", k.toolId)
    }

    @Test
    fun entryAddresses() {
        val sec = RelayLogic.newSecret(java.util.Random(7))
        assertEquals(40, sec.length)
        assertTrue(sec.all { it.isLetterOrDigit() })
        val phone = RelayLogic.entryUrl(sec)
        assertNull(RelayLogic.checkUrl(phone))
        assertEquals("https://" + RelayLogic.DEFAULT_HOST + "/mcp/" + sec, RelayLogic.mcpUrl(phone))
        assertEquals("https://a.b/mcp/0123456789abcdefXYZ", RelayLogic.mcpUrl("wss://a.b/phone/0123456789abcdefXYZ"))
        assertNull(RelayLogic.mcpUrl("https://a.b/phone/x"))
    }

    @Test
    fun genericCallAndAskMode() {
        val m = RelayLogic.map("fds_call", buildJsonObject {
            put("tool", "screen.scroll"); put("args", buildJsonObject { put("direction", "down") })
        }) { null }.mapped!!
        assertEquals("screen.scroll", m.toolId)
        assertEquals("down", (m.args["direction"] as JsonPrimitive).content)
        assertNotNull(RelayLogic.map("fds_call", buildJsonObject { }) { null }.error)
        assertEquals(RelayLogic.Ask.SESSION, RelayLogic.askMode("screen.read", true, true, false, false))
        assertEquals(RelayLogic.Ask.EACH, RelayLogic.askMode("fs.list", true, true, false, false))
        assertEquals(RelayLogic.Ask.EACH, RelayLogic.askMode("screen.tap", false, false, false, false))
        assertEquals(RelayLogic.Ask.EACH, RelayLogic.askMode("code.run", true, true, false, false))
        assertEquals(RelayLogic.Ask.EACH, RelayLogic.askMode("screen.tap", false, false, false, true))
    }

    @Test
    fun legacyGrantsCannotAuthorizeActions() {
        for (id in listOf("screen.tap", "code.edit", "code.exec")) {
            assertEquals(RelayLogic.Ask.EACH, RelayLogic.askMode(id, false, false, false, false))
        }
    }

    @org.junit.Test fun newConnectionStartsWithoutReadGrant() {
        val session = app.fds.relay.LegacyRelaySession()
        try {
            val mode = RelayLogic.askMode("screen.read", true, true, false, false)
            assertTrue(session.needsApproval(mode, "screen.read"))
            session.remember("screen.read") {}
            org.junit.Assert.assertFalse(session.needsApproval(mode, "screen.read"))
            assertTrue(session.needsApproval(mode, "screen.elements"))
        } finally { session.revoke() }
    }
}
