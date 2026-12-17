package app.fds.tools.screen

import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import app.fds.core.tool.ApprovalMode
import app.fds.core.tool.Capability
import app.fds.core.tool.ErrorCodes
import app.fds.core.tool.RiskLevel
import app.fds.core.tool.Tool
import app.fds.core.tool.ToolDescriptor
import app.fds.core.tool.ToolException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/**
 * screen.type_text: puts text into an input field of the foreground app (replacing its content).
 * It never presses send or enter. Password fields and money-related apps are refused.
 * Whether it may run at all is decided by the user's "allow typing" switch.
 */
class TypeTextTool : Tool {
    override val descriptor = ToolDescriptor(
        id = "screen.type_text",
        version = 1,
        name = "输入文字",
        description = "在前台应用的输入框里输入文字，会替换输入框里原有的内容。" +
            "优先使用当前已选中的输入框，否则使用屏幕上第一个可见的输入框。不会点发送。需要用户事先允许。" +
            "如果应用的输入框是自己画的、读不到（剪映、部分 AI 应用），先用 screen.tap_point 点一下输入框，再调用本工具：它会自动改用“长按 → 粘贴”输入，结果无法确认，输入后请再看一眼屏幕。",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("text", buildJsonObject {
                    put("type", "string")
                    put("maxLength", 500)
                })
            })
            put("required", buildJsonArray { add("text") })
            put("additionalProperties", false)
        },
        risk = RiskLevel.MEDIUM,
        requiredCapabilities = setOf(Capability.ACCESSIBILITY_INPUT),
        approval = ApprovalMode.NEVER,
        timeoutMs = 9_000,
        readOnly = false
    )

    // The text itself is not shown in a summary line beyond its length, to keep logs short.
    override fun describeAction(arguments: JsonObject): String =
        "在输入框里输入文字（" + textOf(arguments).length + " 个字）"

    override fun execute(arguments: JsonObject): JsonObject {
        val text = textOf(arguments)
        val service = FdsAccessibilityService.instance
            ?: throw ToolException(ErrorCodes.CAPABILITY_UNAVAILABLE, "accessibility service is not running")
        val root = service.rootInActiveWindow
            ?: throw ToolException(ErrorCodes.EXECUTION_FAILED, "no screen content available yet")
        val pkg = root.packageName?.toString() ?: ""
        if (ScreenPrivacy.isProtected(pkg)) {
            throw ToolException(ErrorCodes.TARGET_NOT_ALLOWED, "this app is protected and cannot be typed into")
        }

        val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        val target = focused?.takeIf { it.isEditable }
            ?: findEditable(root, 0, intArrayOf(0))
            ?: focused
            ?: return pasteFallback(service, text, pkg, describeScreen(root))
        if (target.isPassword) {
            throw ToolException(ErrorCodes.TARGET_NOT_ALLOWED, "password fields cannot be typed into")
        }

        if (!target.isFocused) {
            if (!target.guardedAction(AccessibilityNodeInfo.ACTION_FOCUS)) {
                target.guardedAction(AccessibilityNodeInfo.ACTION_CLICK)
            }
        }
        val args = Bundle()
        args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        val done = target.guardedAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        if (!done) {
            return pasteFallback(service, text, pkg, "the app refused direct text input")
        }
        target.refresh()
        val verified = target.text?.toString() == text
        app.fds.OwnAccounts.noteTyped(pkg, text)
        app.fds.SocialGuard.noteTyped(pkg)
        return buildJsonObject {
            put("typed", true)
            put("verified", verified)
            put("package", pkg)
        }
    }

    /**
     * 自绘输入框（读不到、写不进）：在“最近一次点击”的位置长按，点弹出的“粘贴”，文字走剪贴板。
     * 位置只用用户批准过的点击，不会自己乱点。结果无法确认，所以 verified=false。
     */
    private fun pasteFallback(service: FdsAccessibilityService, text: String, pkg: String, why: String): JsonObject {
        val x = service.lastTapX
        val y = service.lastTapY
        if (x < 0 || System.currentTimeMillis() - service.lastTapAt > 120_000) {
            throw ToolException(
                ErrorCodes.TARGET_NOT_FOUND,
                "no readable input field ($why). This app draws its own input box: first tap it with screen.tap_point, then call screen.type_text again (it will paste)."
            )
        }
        val cm = service.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
        try {
            cm.setPrimaryClip(android.content.ClipData.newPlainText("fds", text))
            var pasted = service.rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                ?.guardedAction(AccessibilityNodeInfo.ACTION_PASTE) == true
            if (!pasted) {
                service.tapAt(x, y, 800)
                Thread.sleep(900)
                val menu = service.rootInActiveWindow?.let { findPaste(it) }
                if (menu != null) {
                    val b = android.graphics.Rect()
                    menu.getBoundsInScreen(b)
                    pasted = menu.guardedAction(AccessibilityNodeInfo.ACTION_CLICK) || service.humanTap(b)
                }
            }
            Thread.sleep(500)
            if (!pasted) {
                throw ToolException(ErrorCodes.EXECUTION_FAILED, "tried long-press paste at the last tapped point but no 粘贴 button appeared ($why)")
            }
        } finally {
            try { cm.setPrimaryClip(android.content.ClipData.newPlainText("", "")) } catch (e: Exception) { }
        }
        app.fds.OwnAccounts.noteTyped(pkg, text)
        app.fds.SocialGuard.noteTyped(pkg)
        return buildJsonObject {
            put("typed", true)
            put("verified", false)
            put("method", "paste")
            put("package", pkg)
            put("note", "已用粘贴输入，无法确认是否成功，请再看一眼屏幕")
        }
    }

    private fun findPaste(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val words = setOf("粘贴", "Paste", "貼上")
        val stack = ArrayDeque<AccessibilityNodeInfo>()
        stack.addLast(root)
        var seen = 0
        while (stack.isNotEmpty() && seen < 600) {
            val n = stack.removeLast()
            seen++
            val label = (n.text?.toString() ?: n.contentDescription?.toString() ?: "").trim()
            if (n.isVisibleToUser && label in words) return n
            for (i in 0 until n.childCount) n.getChild(i)?.let { stack.addLast(it) }
        }
        return null
    }

    /** Class names and counts only (no screen text), to help work out why no field was found. */
    private fun describeScreen(root: AccessibilityNodeInfo): String {
        val classes = LinkedHashSet<String>()
        var nodes = 0
        var editable = 0
        var focusable = 0
        val stack = ArrayDeque<AccessibilityNodeInfo>()
        stack.addLast(root)
        while (stack.isNotEmpty() && nodes < 500) {
            val n = stack.removeLast()
            nodes++
            if (n.isEditable) editable++
            if (n.isFocusable) {
                focusable++
                n.className?.toString()?.let { if (classes.size < 8) classes.add(it.substringAfterLast('.')) }
            }
            for (i in 0 until n.childCount) {
                n.getChild(i)?.let { stack.addLast(it) }
            }
        }
        return "scanned $nodes nodes, editable=$editable, focusable=$focusable, focusable classes=" + classes
    }

    private fun findEditable(node: AccessibilityNodeInfo, depth: Int, count: IntArray): AccessibilityNodeInfo? {
        if (depth > 40 || count[0] >= 500) return null
        count[0]++
        if (node.isVisibleToUser && node.isEditable && !node.isPassword) return node
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val found = findEditable(child, depth + 1, count)
            if (found != null) return found
        }
        return null
    }

    private fun textOf(arguments: JsonObject): String =
        (arguments["text"] as? JsonPrimitive)?.contentOrNull ?: ""
}
