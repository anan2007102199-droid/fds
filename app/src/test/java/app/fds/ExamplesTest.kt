package app.fds

import org.junit.Assert.assertEquals
import org.junit.Test

class ExamplesTest {
    private val list = listOf(
        Examples.Ex(1, "开一局文字游戏", "（灯光暗下）欢迎来到雾港……"),
        Examples.Ex(2, "帮我写一封请假邮件", "您好，我因……"),
        Examples.Ex(3, "讲个笑话", "从前有一只猫……")
    )

    @Test fun roundTrip() {
        assertEquals(list, Examples.decode(Examples.encode(list)))
    }

    @Test fun picksRelevantOrFallsBackToLatest() {
        assertEquals(listOf(1L), Examples.pick("再开一局文字游戏吧", list).map { it.time })
        assertEquals(listOf(2L, 3L), Examples.pick("zzz", list).map { it.time })
        assertEquals(emptyList<Examples.Ex>(), Examples.pick("随便", emptyList()))
    }
}
