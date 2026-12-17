package app.fds

import app.fds.core.policy.CapabilityChecker
import app.fds.core.tool.Capability
import app.fds.tools.screen.FdsAccessibilityService

/**
 * Reading the screen needs BOTH the accessibility service switched on in system settings
 * AND the user's own switch (read screen / type text) on the main screen.
 */
class DeviceCapabilityChecker(
    private val screenReadAllowed: () -> Boolean,
    private val typingAllowed: () -> Boolean,
    private val touchAllowed: () -> Boolean,
    private val otherAllowed: (Capability) -> Boolean = { false },
    /** 系统里开关开着、服务却停了（“此服务出现故障”）。 */
    private val a11yBroken: () -> Boolean = { false }
) : CapabilityChecker {
    override fun explain(capability: Capability): String? = when (capability) {
        Capability.ACCESSIBILITY_SERVICE, Capability.ACCESSIBILITY_TOUCH, Capability.ACCESSIBILITY_INPUT, Capability.SCREEN_IMAGE ->
            if (FdsAccessibilityService.instance == null && a11yBroken()) app.fds.tools.screen.A11yHealth.BROKEN_HINT else null
        else -> null
    }

    override fun isAvailable(capability: Capability): Boolean = when (capability) {
        Capability.LAUNCH_APPS -> true
        Capability.ACCESSIBILITY_SERVICE ->
            screenReadAllowed() && FdsAccessibilityService.instance != null
        Capability.ACCESSIBILITY_TOUCH ->
            touchAllowed() && FdsAccessibilityService.instance != null
        Capability.ACCESSIBILITY_INPUT ->
            typingAllowed() && FdsAccessibilityService.instance != null
        Capability.SYSTEM_SETTINGS, Capability.CLIPBOARD -> otherAllowed(capability)
        Capability.SCREEN_IMAGE ->
            otherAllowed(capability) && FdsAccessibilityService.instance != null
        Capability.SHIZUKU ->
            otherAllowed(capability) && app.fds.tools.shizuku.ShizukuShell.ready()
        Capability.NOTIFICATIONS ->
            otherAllowed(capability) && app.fds.tools.device.FdsNotificationListener.instance != null
    }
}
