package app.fds.relay

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class LegacyRelaySessionTest {
    @Test fun mediumReadersRequireExplicitScopedApproval() {
        val lease = LegacyRelaySession()
        fun key(id: String, epoch: Long) = RelayLogic.grantKey(epoch, id,
            RelayLogic.screenScope(id, true, true, true, true))
        val read = key("screen.read", 1)
        try {
            assertTrue(lease.needsApproval(RelayLogic.Ask.SESSION, read))
            lease.remember(read) {}
            assertFalse(lease.needsApproval(RelayLogic.Ask.SESSION, read))
            assertTrue(lease.needsApproval(RelayLogic.Ask.SESSION, key("screen.elements", 1)))
            assertTrue(lease.needsApproval(RelayLogic.Ask.SESSION, key("screen.read", 2)))
            assertTrue(lease.needsApproval(RelayLogic.Ask.EACH, read))
        } finally { lease.revoke() }
        assertTrue(lease.needsApproval(RelayLogic.Ask.SESSION, read))
        for (id in listOf("screen.read", "screen.elements")) {
            assertNotNull(RelayLogic.screenScope(id, true, true, true, true))
            assertNull(RelayLogic.screenScope(id, false, true, true, true))
            assertNull(RelayLogic.screenScope(id, true, false, true, true))
            assertNull(RelayLogic.screenScope(id, true, true, false, true))
            assertNull(RelayLogic.screenScope(id, true, true, true, false))
        }
        for (id in listOf("screen.tap", "screen.capture", "gh.push", "other"))
            assertNull(RelayLogic.screenScope(id, true, true, true, true))
    }
    @Test fun repeatEditsShareOnlyTheApprovedGroupAndScope() {
        val session = LegacyRelaySession()
        fun key(id: String, scope: String = "repos/fds/", epoch: Long = 1L) =
            RelayLogic.grantKey(epoch, id, scope)
        fun ask(k: String) = session.needsApproval(RelayLogic.Ask.SESSION, k)
        assertTrue(ask(key("code.edit")))
        session.remember(key("code.write")) {}
        assertFalse(ask(key("code.edit")))
        assertTrue(ask(key("code.read")))
        assertTrue(ask(key("code.edit", "repos/other/")))
        assertTrue(ask(key("code.edit", epoch = 2L)))
        assertTrue(session.needsApproval(RelayLogic.Ask.EACH, key("code.write")))
        session.remember(key("gh.diff", "owner/fds")) {}
        assertFalse(ask(key("gh.runs", "owner/fds")))
        assertTrue(ask(key("gh.push", "owner/fds")))
        session.revoke()
        assertTrue(ask(key("code.edit")))
    }

    @Test fun replacementKeepsServerAndNeverDowngradesV2() {
        val next = LegacyRelaySession.replacement("wss://host.test:9443/phone/abcdefghijklmnop") { "fresh" }
        assertEquals("wss://host.test:9443/phone/fresh", next)
        assertNull(LegacyRelaySession.replacement("wss://host.test/phone-v2/abcdefghijklmnop") { error("v2") })
        assertNull(LegacyRelaySession.replacement("wss://user@host.test/phone/abcdefghijklmnop") { error("userinfo") })
        assertNotEquals(RelayLogic.newSecret(), RelayLogic.newSecret())
    }

    @Test fun resetDropsQueueAndLateDecisionAndReply() {
        val session = LegacyRelaySession()
        val entered = CountDownLatch(1)
        val done = CountDownLatch(1)
        val writes = AtomicInteger()
        session.enqueue {
            entered.countDown()
            try { Thread.sleep(10000) } catch (_: InterruptedException) {}
            session.remember("screen.tap") { writes.incrementAndGet() }
            session.publish { writes.incrementAndGet() }
            done.countDown()
        }
        try {
            assertTrue(entered.await(3, TimeUnit.SECONDS))
            session.enqueue { writes.incrementAndGet() }
        } finally { session.revoke() }
        assertTrue(done.await(3, TimeUnit.SECONDS))
        session.enqueue { writes.incrementAndGet() }
        assertFalse(session.live())
        assertEquals(0, writes.get())
    }

    @Test fun localTrustCannotOverrideEachAndReconnectHasNoSessionGrant() {
        val a = LegacyRelaySession()
        val b = LegacyRelaySession()
        val id = "code.exec"
        try {
            a.remember(id) {}
            assertTrue(a.needsApproval(RelayLogic.Ask.EACH, id))
            assertFalse(a.needsApproval(RelayLogic.Ask.SESSION, id))
            a.revoke()
            assertTrue(a.needsApproval(RelayLogic.Ask.AUTO, id))
            assertTrue(b.needsApproval(RelayLogic.Ask.SESSION, id))
        } finally { a.revoke(); b.revoke() }
    }
}
