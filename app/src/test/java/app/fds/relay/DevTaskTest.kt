package app.fds.relay

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class DevTaskTest {
    private fun plan(repo: String = "alice/demo", push: Boolean = true, workflow: String = "publish.yml") =
        DevTask.parse(buildJsonObject {
            put("repo",repo); put("push",push); put("workflows",buildJsonArray { add(workflow) })
        },7)
    private fun args(repo: String = "alice/demo") = buildJsonObject { put("repo",repo) }
    private fun DevTask.take(tool: String, data: JsonObject, now: Long = 1, epoch: Long = 7) =
        reserve(tool,data,now,epoch,tool !in setOf("gh.push","gh.dispatch"),tool in setOf("gh.push","gh.dispatch"))
    @Test fun noSilentExpansion() {
        assertNull(plan("alice/../demo"))
        assertNull(plan(workflow="../publish.yml"))
        val t = plan()!!
        assertFalse(t.take("gh.diff",args()))
        t.begin(1)
        assertFalse(t.take("gh.diff",args("bob/demo")))
        for (id in listOf("code.exec","screen.read","code.rm","gh.pull","gh.token","unknown"))
            assertFalse(t.take(id,args()))
        for (s in listOf("repos/demo/../other/key","repos/other/key","repos/demo//key"))
            assertFalse(t.take("code.edit",buildJsonObject { put("path",s) }))
        assertTrue(t.take("code.edit",buildJsonObject { put("path","repos/demo/Main.kt") }))
        assertFalse(t.take("gh.push",args("bob/demo")))
        assertTrue(t.take("gh.push",args()))
        assertFalse(t.take("gh.push",args()))
        assertFalse(plan(push=false)!!.apply { begin(1) }.take("gh.push",args()))
    }
    @Test fun dispatchIsExact() {
        val t = plan()!!.apply { begin(1) }
        fun send(file:String="publish.yml", ref:String="main", inputs:Boolean=false) =
            t.take("gh.dispatch",buildJsonObject {
                put("repo","alice/demo"); put("workflow",file); put("ref",ref)
                if (inputs) put("inputs",buildJsonObject {})
            })
        assertFalse(send("other.yml"))
        assertFalse(send(ref="dev"))
        assertFalse(send(inputs=true))
        assertTrue(send())
        assertFalse(send())
    }
    @Test fun expiresAndRevokes() {
        val t = plan()!!.apply { begin(1) }
        assertFalse(t.take("gh.diff",args(),epoch=8))
        assertFalse(t.take("gh.diff",args(),now=1800001))
        repeat(100) { assertTrue(t.take("gh.diff",args())) }
        assertFalse(t.take("gh.diff",args()))
        val lease = LegacyRelaySession()
        lease.task = t
        lease.revoke()
        assertNull(lease.task)
        assertNotEquals(t.id,plan()!!.id)
    }
}