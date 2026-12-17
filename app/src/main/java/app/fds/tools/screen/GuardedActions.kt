package app.fds.tools.screen

import android.accessibilityservice.AccessibilityService
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import app.fds.update.confirmationGate

internal fun AccessibilityNodeInfo.guardedAction(action: Int, args: Bundle? = null): Boolean =
    confirmationGate.input(false) {
        if (args == null) performAction(action) else performAction(action, args)
    }

internal fun AccessibilityService.guardedGlobalAction(action: Int): Boolean =
    confirmationGate.input(false) { performGlobalAction(action) }
