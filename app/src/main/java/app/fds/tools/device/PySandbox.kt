package app.fds.tools.device

import app.fds.Workspaces as WorkspacesRef

import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.Process
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.json.JSONObject

private const val MSG_PING = 1
private const val MSG_PID = 2
private const val MSG_RUN = 3
private const val MSG_RESULT = 4
private const val MSG_CALL = 5
private const val MSG_CALL_RESULT = 6
private const val MSG_BEFORE_WRITE = 7
private val nextRequest = java.util.concurrent.atomic.AtomicInteger(1)

// 单独的 Chaquopy 接口，普通 Python 不获得 ScriptBridge.call。
class PythonWriteBridge(private val reply: Messenger, private val pending: java.util.concurrent.ConcurrentHashMap<Int, CompletableFuture<String>>) {
    fun beforeWrite(path: String): Boolean {
        val id = nextRequest.getAndIncrement()
        val f = CompletableFuture<String>()
        pending[id] = f
        return try {
            reply.send(Message.obtain(null, MSG_BEFORE_WRITE).apply {
                arg1 = id
                data = Bundle().apply { putString("path", path) }
            })
            f.get(200, TimeUnit.SECONDS) == "saved"
        } catch (_: Exception) {
            false
        } finally {
            pending.remove(id)
        }
    }
}

/**
 * Python 在单独的进程（:py）里运行：卡住了、跑太久了，直接把这个进程结束掉，FDS 本体不受影响；
 * 每次运行都用全新的进程，上一次的状态不会带过来。
 */
/** 手机脚本里的 fds.* 调用：发给 FDS 本体执行，等结果回来（在 Python 工作线程里阻塞，不占主线程）。 */
class ScriptBridge(private val reply: Messenger, private val pending: java.util.concurrent.ConcurrentHashMap<Int, CompletableFuture<String>>) {

    fun call(tool: String, args: String): String {
        val id = nextRequest.getAndIncrement()
        val f = CompletableFuture<String>()
        pending[id] = f
        return try {
            reply.send(Message.obtain(null, MSG_CALL).apply {
                arg1 = id
                data = Bundle().apply { putString("tool", tool); putString("args", args) }
            })
            f.get(200, TimeUnit.SECONDS)
        } catch (e: Exception) {
            JSONObject().put("ok", false).put("message", "脚本和 FDS 的连接中断了").toString()
        } finally {
            pending.remove(id)
        }
    }
}

class PySandboxService : Service() {
    private val worker = Executors.newSingleThreadExecutor()
    private val pending = java.util.concurrent.ConcurrentHashMap<Int, CompletableFuture<String>>()

    private val messenger = Messenger(object : Handler(Looper.getMainLooper()) {
        override fun handleMessage(msg: Message) {
            if (msg.what == MSG_CALL_RESULT) {
                pending[msg.arg1]?.complete(msg.data.getString("json") ?: "")
                return
            }
            val reply = msg.replyTo ?: return
            when (msg.what) {
                MSG_PING -> try {
                    reply.send(Message.obtain(null, MSG_PID).apply { arg1 = Process.myPid() })
                } catch (e: Exception) { }
                MSG_RUN -> {
                    val ws = msg.data.getString("ws") ?: ""
                    val main = msg.data.getString("main") ?: ""
                    val withBridge = msg.data.getBoolean("bridge", false)
                    val backup = msg.data.getBoolean("backup")
                    worker.execute {
                        val out = try {
                            if (!Python.isStarted()) Python.start(AndroidPlatform(this@PySandboxService))
                            val mod = Python.getInstance().getModule("fds_sandbox")
                            mod.callAttr("run", ws, main,
                                if (withBridge) ScriptBridge(reply, pending) else null,
                                if (backup) PythonWriteBridge(reply, pending) else null).toString()
                        } catch (e: Throwable) {
                            JSONObject().put("ok", false).put("error", "Python 没能运行：" + (e.message ?: e.javaClass.simpleName).take(300)).toString()
                        }
                        try {
                            reply.send(Message.obtain(null, MSG_RESULT).apply { data = Bundle().apply { putString("json", out) } })
                        } catch (e: Exception) { }
                    }
                }
            }
        }
    })

    override fun onBind(intent: Intent?): IBinder = messenger.binder
}

internal object PySandbox {
    /** 1.9.9：用户按了停止：正在跑的 Python 立刻结束。新任务开始时清掉。 */
    @Volatile private var stopAt = 0L
    /** 1.9.109：只结束「按停止那一刻正在跑」的代码。以前这个标记一直留着，之后外部（中继）再跑代码全被当成已终止。 */
    var stopAll: Boolean
        get() = stopAt > 0L
        set(v) { stopAt = if (v) System.currentTimeMillis() else 0L }

    /** 运行工作区里的 .py 文件，返回 {ok, output, error, where, source_line}。超时就结束 Python 进程。 */
    fun run(
        context: Context, workspace: String, main: String, timeoutMs: Long,
        /** 手机脚本模式：脚本里的 fds.* 调用交给它执行（工具名, 参数 JSON）→ 结果 JSON。没有就是普通 Python。 */
        callTool: ((String, String) -> String)? = null,
        isCancelled: (() -> Boolean)? = null,
        inlineSource: String? = null
    ): JSONObject {
        // 创始人决定（2026-12-13）：桥接版/正式版不再在和 FDS 同一身份里跑 Python。
        // 所有尚未迁移到独立组件的脚本入口（代码工作区、手机脚本、TeX、体检……）在这一个关口统一禁用，不降级。
        if (app.fds.BuildConfig.FDS_WORKER_PRODUCTION) return JSONObject()
            .put("ok", false).put("output", "")
            .put("error", "安全执行组件未就绪：这个功能还没迁移到独立安全组件，暂时不可用")
            .put("where", "").put("source_line", "")
        val app = context.applicationContext
        // FsProgram 的预演目录不属于 code_ws，手机提交和撤回仍由 FsTx 独占。
        var why = ""
        val undo = try {
            val root = java.io.File(app.filesDir, "code_ws")
            if (java.io.File(workspace).canonicalFile == root.canonicalFile) {
                val session = PythonUndo.bind(app)
                if (inlineSource != null) {
                    check(session.beforeWrite(main)) { session.lastReason.also { why = it } }
                    val script = java.io.File(root, main)
                    script.parentFile?.mkdirs()
                    script.writeText(inlineSource)
                }
                session
            } else if (WorkspacesRef.isExternal(app, java.io.File(workspace)) &&
                java.io.File(workspace).canonicalFile == WorkspacesRef.root(app).canonicalFile) {
                // 1.9.193：智能体自己的工作区是它的草稿纸，不逐个备份（原件在工作区外，没动）
                if (inlineSource != null) {
                    val script = java.io.File(workspace, main)
                    script.parentFile?.mkdirs()
                    script.writeText(inlineSource)
                }
                null
            } else {
                check(inlineSource == null) { "工作区路径对不上：" + workspace + " ≠ " + root.canonicalPath }
                null
            }
        } catch (e: Exception) {
            // 1.9.168：带上具体原因，以前只有一句「失败」，用户和 AI 都不知道怎么办
            return JSONObject().put("ok", false).put("error", "工作区备份或脚本写入失败，已停止：" + why.ifEmpty { (e.message ?: e.javaClass.simpleName).take(160) })
        }
        val responded = java.util.concurrent.atomic.AtomicBoolean(false)
        val future = CompletableFuture<String>()
        val pid = java.util.concurrent.atomic.AtomicInteger(0)
        val svcRef = java.util.concurrent.atomic.AtomicReference<Messenger?>(null)
        val callPool = Executors.newCachedThreadPool()
        val began = System.currentTimeMillis()
        val deadline = began + timeoutMs
        val backups = Executors.newSingleThreadExecutor()
        fun active() = !future.isDone && !backups.isShutdown && stopAt < began &&
            System.currentTimeMillis() <= deadline && isCancelled?.invoke() != true
        val replyMessenger = Messenger(Handler(Looper.getMainLooper()) { m ->
            when (m.what) {
                MSG_PID -> pid.set(m.arg1)
                MSG_RESULT -> {
                    responded.set(true)
                    future.complete(m.data.getString("json") ?: "")
                }
                MSG_BEFORE_WRITE -> {
                    val id = m.arg1
                    val path = m.data.getString("path").orEmpty()
                    try {
                        backups.execute {
                            val ok = runCatching { active() && undo?.beforeWrite(path) == true && active() }.getOrDefault(false)
                            try {
                                svcRef.get()?.send(Message.obtain(null, MSG_CALL_RESULT).apply {
                                    arg1 = id
                                    data = Bundle().apply { putString("json", if (ok) "saved" else "denied") }
                                })
                            } catch (_: Exception) { }
                        }
                    } catch (_: java.util.concurrent.RejectedExecutionException) { /* 已结束 */ }
                }
                MSG_CALL -> {
                    val id = m.arg1
                    val tool = m.data.getString("tool") ?: ""
                    val args = m.data.getString("args") ?: "{}"
                    callPool.execute {
                        val out = try {
                            callTool?.invoke(tool, args) ?: JSONObject().put("ok", false).put("message", "这里不能调用手机").toString()
                        } catch (e: Throwable) {
                            JSONObject().put("ok", false).put("message", "执行出错：" + (e.message ?: e.javaClass.simpleName).take(120)).toString()
                        }
                        try {
                            svcRef.get()?.send(Message.obtain(null, MSG_CALL_RESULT).apply {
                                arg1 = id
                                data = Bundle().apply { putString("json", out) }
                            })
                        } catch (e: Exception) { }
                    }
                }
            }
            true
        })
        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                try {
                    val svc = Messenger(binder)
                    svcRef.set(svc)
                    svc.send(Message.obtain(null, MSG_PING).apply { replyTo = replyMessenger })
                    svc.send(Message.obtain(null, MSG_RUN).apply {
                        replyTo = replyMessenger
                        data = Bundle().apply { putString("ws", workspace); putString("main", main); putBoolean("bridge", callTool != null); putBoolean("backup", undo != null) }
                    })
                } catch (e: Exception) {
                    future.complete(JSONObject().put("ok", false).put("error", "连不上 Python 进程").toString())
                }
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                future.complete(JSONObject().put("ok", false).put("error", "Python 进程意外结束了（可能内存不够）").toString())
            }
        }
        val bound = try { app.bindService(Intent(app, PySandboxService::class.java), conn, Context.BIND_AUTO_CREATE) } catch (e: Exception) { false }
        if (!bound) return JSONObject().put("ok", false).put("error", "没能启动 Python 进程")
        var raw: String? = null
        var cancelled = false
        while (true) {
            try {
                raw = future.get(300, TimeUnit.MILLISECONDS)
                break
            } catch (e: java.util.concurrent.TimeoutException) {
                if (isCancelled?.invoke() == true || stopAt >= began) { cancelled = true; break }
                if (System.currentTimeMillis() > deadline) break
            } catch (e: Exception) {
                break
            }
        }
        backups.shutdown()
        callPool.shutdown()
        try { app.unbindService(conn) } catch (e: Exception) { }
        if (pid.get() > 0) { try { Process.killProcess(pid.get()) } catch (e: Exception) { } }
        if (cancelled) return JSONObject().put("ok", false).put("error", "已被你终止")
        if (raw == null) return JSONObject().put("ok", false).put("error", "没有结果：代码运行超过 " + (timeoutMs / 1000) + " 秒（可能是死循环，或第一次启动 Python 较慢），已中止")
        // 没收到 Python 正常退出消息（超时、进程死亡等）保留待核实状态。
        try { if (responded.get()) undo?.complete() } catch (_: Exception) {
            return JSONObject().put("ok", false).put("error", "代码已运行，但撤回校验未完成，请核实文件")
        }
        return try { JSONObject(raw) } catch (e: Exception) { JSONObject().put("ok", false).put("error", "读取运行结果失败") }
    }
}
