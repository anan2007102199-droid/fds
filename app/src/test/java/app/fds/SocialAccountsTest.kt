package app.fds

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SocialAccountsTest {
    private val wx = "com.tencent.mm"
    private val S = SocialAccounts

    @Test fun mainAndTwinCanBelongToDifferentPeople() {
        val r = mapOf(wx to S.ME, "$wx#twin" to S.AI)
        assertEquals(S.ME, S.decide(r, false, wx, S.MAIN))
        assertEquals(S.AI, S.decide(r, false, wx, S.TWIN))
        // 分不清是哪个：当成用户的
        assertEquals(S.ME, S.decide(r, false, wx, S.UNKNOWN))
    }

    @Test fun twinFollowsMainUntilMarked() {
        val r = mapOf(wx to S.AI)
        assertEquals(S.AI, S.decide(r, false, wx, S.TWIN))
        assertEquals(S.AI, S.decide(r, false, wx, S.UNKNOWN))
    }

    @Test fun oldSettingsStillWork() {
        assertEquals(S.AI, S.decide(emptyMap(), true, wx, S.UNKNOWN))
        assertEquals(S.ME, S.decide(mapOf(wx to S.ME), true, wx, S.MAIN))
        assertNull(S.decide(emptyMap(), false, wx, S.UNKNOWN))
    }

    @Test fun launchTrackingAndManualSwitch() {
        S.noteLaunch("com.twitter.android", true)
        assertEquals(S.TWIN, S.state("com.twitter.android"))
        // 切到桌面、再由用户自己打开：不知道是哪个了
        S.onWindow("app.fds.android", "com.hihonor.android.launcher", System.currentTimeMillis() + 60_000)
        S.onWindow("app.fds.android", "com.twitter.android", System.currentTimeMillis() + 61_000)
        assertEquals(S.UNKNOWN, S.state("com.twitter.android"))
        // FDS 自己的弹窗、输入法不算换应用
        S.noteLaunch("com.twitter.android", false)
        S.onWindow("app.fds.android", "app.fds.android")
        S.onWindow("app.fds.android", "com.baidu.input_huawei")
        S.onWindow("app.fds.android", "com.twitter.android")
        assertEquals(S.MAIN, S.state("com.twitter.android"))
    }

    @Test fun readsTheUserFromDumpsys() {
        val line = "  topResumedActivity=ActivityRecord{1a2b3c u128 com.tencent.mm/.ui.LauncherUI t52}"
        assertEquals(S.TWIN, S.parseTop(line, wx))
        assertEquals(S.MAIN, S.parseTop(line.replace("u128", "u0"), wx))
        assertEquals(S.UNKNOWN, S.parseTop(line, "com.tencent.mobileqq"))
    }
}
