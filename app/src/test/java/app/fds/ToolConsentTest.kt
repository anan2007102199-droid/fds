package app.fds

import app.fds.core.policy.*
import app.fds.core.tool.*
import app.fds.relay.RelayLogic
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.*
import org.junit.Test

class ToolConsentTest {
    private val engine = PolicyEngine(StaticCapabilityChecker(emptySet()))
    @Test fun weakDescriptorCannotBypassSensitiveOperation() {
        for (id in listOf("web.call", "vision.look", "web.ask_ai", "code.exec", "gh.push",
            "screen.tap", "contacts.find", "fs.share", "calendar.query", "clipboard.read",
            "screen.type_text", "device.open_url", "image.gen", "root.shell")) {
            val d = ToolDescriptor(id, 1, "read", "", JsonObject(emptyMap()), RiskLevel.LOW,
                emptySet(), ApprovalMode.NEVER, 1000L, true)
            assertTrue(id, engine.evaluate(d) is PolicyDecision.RequireApproval)
            assertFalse(id, ToolConsent.fullControlMaySkip(id))
        }
    }

    @Test fun onlyExplicitLowRiskReadsCanShareOneConnection() {
        for (id in listOf("unknown.tool", "fs.list", "file.read", "web.call", "screen.tap", "gh.push")) {
            assertEquals(id, RelayLogic.Ask.EACH, RelayLogic.askMode(id,true,true,false,false))
        }
        for (mask in 0..7) {
            assertEquals(if (mask == 0) RelayLogic.Ask.SESSION else RelayLogic.Ask.EACH,
                RelayLogic.askMode("screen.read", mask and 1 == 0, mask and 2 == 0, mask and 4 != 0, false))
        }
    }
}
