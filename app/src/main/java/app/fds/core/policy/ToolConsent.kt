package app.fds.core.policy

/** Applied to resolved tool IDs. Neither model summaries nor remembered UI choices grant access. */
object ToolConsent {
    private val families = setOf("web", "vision", "image", "video", "ai_app", "gh",
        "root", "shizuku", "contacts", "calendar", "notifications", "clipboard", "social")
    private val actions = setOf(
        "privacy.upload", "store.search", "device.open_url", "dev.ship", "doc.read",
        "code.exec", "code.run", "code.phone", "code.rm", "fs.delete", "fs.share",
        "files.undo_last", "phone.files", "ws.export", "inbox.clear", "spec.delete",
        "screen.tap", "screen.tap_point", "screen.long_press", "screen.tap_keys",
        "screen.type_text", "screen.swipe", "screen.read_image", "screen.screenshot")
    fun each(id: String) = id in actions || id.substringBefore('.') in families

    // Only navigation without taps, typing, URL dispatch or data transfer.
    fun fullControlMaySkip(id: String) = id == "screen.back" || id == "screen.scroll"
}
