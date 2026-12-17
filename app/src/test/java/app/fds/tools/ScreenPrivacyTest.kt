package app.fds.tools

import app.fds.tools.screen.ScreenPrivacy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenPrivacyTest {
    @After fun reset() {
        ScreenPrivacy.configure("black", emptySet(), emptySet())
        ScreenPrivacy.endTask(); ScreenPrivacy.requester = null; ScreenPrivacy.persistWhite = null
        ScreenPrivacy.now = { System.currentTimeMillis() }
    }

    /** 1.9.135：AI 要用不在白名单里的应用，向用户申请；仅这次任务的授权会收回。 */
    @Test
    fun requestPerTaskAndRevoke() {
        ScreenPrivacy.configure("white", emptySet(), emptySet())
        var asked = 0
        ScreenPrivacy.requester = { asked++; ScreenPrivacy.GRANT_TASK }
        assertTrue(ScreenPrivacy.requestIfNeeded("com.android.calculator2"))
        assertFalse(ScreenPrivacy.isProtected("com.android.calculator2"))
        assertTrue(ScreenPrivacy.requestIfNeeded("com.android.calculator2"))
        assertEquals(1, asked)                       // 同一任务里不重复问
        ScreenPrivacy.endTask()
        assertTrue(ScreenPrivacy.isProtected("com.android.calculator2"))
    }

    @Test
    fun taskGrantExpires() {
        var t = 0L
        ScreenPrivacy.now = { t }
        ScreenPrivacy.configure("white", emptySet(), emptySet())
        ScreenPrivacy.requester = { ScreenPrivacy.GRANT_TASK }
        assertTrue(ScreenPrivacy.requestIfNeeded("com.x"))
        t = ScreenPrivacy.TASK_GRANT_MS + 1
        assertTrue(ScreenPrivacy.isProtected("com.x"))
    }

    @Test
    fun neverAskForMoneyOrBlacklist() {
        ScreenPrivacy.configure("white", setOf("com.bad"), emptySet())
        var asked = 0
        ScreenPrivacy.requester = { asked++; ScreenPrivacy.GRANT_ALWAYS }
        assertFalse(ScreenPrivacy.requestIfNeeded("com.eg.android.AlipayGphone"))
        assertFalse(ScreenPrivacy.requestIfNeeded("com.bad"))
        assertEquals(0, asked)
    }

    @Test
    fun alwaysPersistsAndRefusalBlocks() {
        ScreenPrivacy.configure("white", emptySet(), emptySet())
        val saved = ArrayList<String>()
        ScreenPrivacy.persistWhite = { saved.add(it) }
        ScreenPrivacy.requester = { if (it == "com.yes") ScreenPrivacy.GRANT_ALWAYS else null }
        assertTrue(ScreenPrivacy.requestIfNeeded("com.yes"))
        assertEquals(listOf("com.yes"), saved)
        ScreenPrivacy.endTask()
        assertFalse(ScreenPrivacy.isProtected("com.yes"))
        assertFalse(ScreenPrivacy.requestIfNeeded("com.no"))
    }

    @Test
    fun moneyAppsAreProtected() {
        ScreenPrivacy.configure("black", emptySet(), emptySet())
        assertTrue(ScreenPrivacy.isProtected("com.eg.android.AlipayGphone"))
        assertTrue(ScreenPrivacy.isProtected("com.example.mybank.app"))
        assertTrue(ScreenPrivacy.isProtected("com.paypal.android.p2pmobile"))
    }

    @Test
    fun ordinaryAppsAreNotProtectedInBlacklistMode() {
        ScreenPrivacy.configure("black", emptySet(), emptySet())
        assertFalse(ScreenPrivacy.isProtected("com.android.calculator2"))
        assertFalse(ScreenPrivacy.isProtected("com.android.settings"))
    }

    /** 1.9.134：默认最小授权——没设置或设置读不懂时是白名单，聊天等应用默认碰不到。 */
    @Test
    fun defaultIsWhitelist() {
        ScreenPrivacy.configure("", emptySet(), emptySet())
        assertEquals(ScreenPrivacy.MODE_WHITE, ScreenPrivacy.currentMode())
        assertTrue(ScreenPrivacy.isProtected("com.tencent.mm"))
        assertTrue(ScreenPrivacy.isProtected("com.android.calculator2"))
        assertFalse(ScreenPrivacy.isProtected("app.fds.android"))
        assertFalse(ScreenPrivacy.isProtected("com.hihonor.android.launcher"))
        assertFalse(ScreenPrivacy.isReadProtected("com.android.settings"))
    }
}
