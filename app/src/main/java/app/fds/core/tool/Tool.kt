package app.fds.core.tool

import kotlinx.serialization.json.JsonObject

/** A device capability exposed to external Agents. Never exposed to them directly. */
interface Tool {
    val descriptor: ToolDescriptor

    /** Human-readable sentence shown to the user in the approval sheet. */
    fun describeAction(arguments: JsonObject): String

    /** Arguments have already been validated against the schema when this is called. */
    fun execute(arguments: JsonObject): JsonObject
}

/**
 * A tool throws this to report a failure with a stable error code.
 * The message must be written by the tool author and must not contain argument values.
 */
class ToolException(val code: String, override val message: String) : Exception(message)

class ToolRegistry {
    private val tools = LinkedHashMap<String, Tool>()

    /** 重名的工具 id：保留先注册的，记下来，绝不能因为重名让整个应用启动就闪退。 */
    val duplicates = mutableListOf<String>()

    fun register(tool: Tool) {
        val id = tool.descriptor.id
        if (id in tools) {
            duplicates.add(id)
            return
        }
        tools[id] = tool
    }

    fun get(id: String): Tool? = tools[id]

    fun descriptors(): List<ToolDescriptor> = tools.values.map { it.descriptor }
}
