package app.fds.relay

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class LegacyRelaySessionTest {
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
            assertTrue(a.needsApproval(RelayLogic.Ask.EACH, id, setOf(id)))
            assertFalse(a.needsApproval(RelayLogic.Ask.SESSION, id, emptySet()))
            a.revoke()
            assertTrue(a.needsApproval(RelayLogic.Ask.AUTO, id, emptySet()))
            assertTrue(b.needsApproval(RelayLogic.Ask.SESSION, id, emptySet()))
        } finally { a.revoke(); b.revoke() }
    }
}
