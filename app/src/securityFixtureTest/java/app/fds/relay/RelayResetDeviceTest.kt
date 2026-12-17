package app.fds.relay

import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test

class RelayResetDeviceTest {
    @Test fun rotateClearsSavedGrantAndLeavesRelayOff() {
        val instrument = InstrumentationRegistry.getInstrumentation()
        val context = instrument.targetContext
        assertEquals("app.fds.android.securitytest", context.packageName)
        val p = context.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)
        val old = RelayLogic.entryUrl(RelayLogic.newSecret(), "relay.invalid")
        val keys = listOf(RelayService.KEY_URL, RelayService.KEY_ON, RelayLogic.KEY_ALWAYS)
        val before = p.all.filterKeys { it in keys }
        check(!p.getBoolean(RelayService.KEY_ON, false))
        try {
            check(p.edit().putString(RelayService.KEY_URL, old)
                .putString(RelayLogic.KEY_ALWAYS, RelayLogic.addAlways("", "screen.tap"))
                .putBoolean(RelayService.KEY_ON, true).commit())
            var result: RelayService.ResetResult? = null
            instrument.runOnMainSync { result = RelayService.resetSecret(context) }
            assertEquals(RelayService.ResetResult.ROTATED, result)
            assertFalse(p.getBoolean(RelayService.KEY_ON, true))
            assertFalse(p.contains(RelayLogic.KEY_ALWAYS))
            val fresh = p.getString(RelayService.KEY_URL, null).orEmpty()
            assertTrue(fresh.startsWith("wss://relay.invalid/phone/"))
            assertTrue(fresh != old && RelayLogic.checkUrl(fresh) == null)
        } finally {
            val edit = p.edit()
            keys.forEach { edit.remove(it) }
            before.forEach { (k, v) ->
                when (v) {
                    is String -> edit.putString(k, v)
                    is Boolean -> edit.putBoolean(k, v)
                }
            }
            check(edit.commit())
        }
    }
}
