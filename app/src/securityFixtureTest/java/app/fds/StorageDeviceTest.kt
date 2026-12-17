package app.fds

import android.content.Context
import android.content.ContextWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.fds.core.ai.Unified
import app.fds.core.kernel.grant.Grants
import app.fds.core.kernel.grant.Scope
import app.fds.tools.device.PySandbox
import app.fds.tools.device.PythonUndo
import app.fds.tools.files.FileOps
import app.fds.tools.files.FsGuard
import java.io.File
import java.util.UUID
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StorageDeviceTest {
    private fun isolated(test: (Context, File) -> Unit) {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        assertEquals("app.fds.android.securitytest", base.packageName)
        val name = "storage-" + UUID.randomUUID()
        val root = File(base.cacheDir, name)
        check(root.mkdir())
        val ctx = object : ContextWrapper(base) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = root
            override fun getSharedPreferences(key: String, mode: Int) = base.getSharedPreferences(name, mode)
        }
        try { test(ctx, root) } finally { root.deleteRecursively(); base.deleteSharedPreferences(name) }
    }

    @Test fun phoneRouteCaptureUndoAndRedo() = isolated { c, root ->
        val id = Unified.route("file.write", buildJsonObject {
            put("path","手机:Download/check.txt"); put("content","new")
        })!!.first
        assertEquals("fs.write", id)
        val f = File(root,"check.txt").apply { writeText("old") }
        UndoLog.PhoneBatch(c, id).write(f) { f.writeText("new") }
        val e = UndoLog.load(c).single()
        assertTrue(e.existed)
        assertEquals(id, e.tool)
        assertEquals(0, FsGuard.recycleCount(c))
        assertEquals("old", File(root,"undo/${e.id}.bak").readText())
        UndoLog.undo(c,e.id)
        assertEquals("old", f.readText())
        UndoLog.undo(c,UndoLog.load(c).last().id)
        assertEquals("new", f.readText())
    }

    @Test fun exportUndoesNewAndExistingTogether() = isolated { c, root ->
        val batch = UndoLog.PhoneBatch(c,"ws.export")
        val a = File(root,"a").apply { writeText("old") }
        val b = File(root,"b")
        batch.write(a) { a.writeText("new") }
        batch.write(b) { b.writeText("created") }
        val entries = UndoLog.load(c)
        assertEquals(2,entries.size)
        assertEquals(entries.first().group,entries.last().group)
        UndoLog.undo(c, entries.last().id)
        assertEquals("old",a.readText())
        assertFalse(b.exists())
    }

    @Test fun manualSaveAndPolicySkipPreserveRecovery() = isolated { c, root ->
        val f = File(root,"manual").apply { writeText("old") }
        FileOps.saveText(c, f, "changed")
        UndoLog.setLimitMb(c,0)
        val g = File(root,"other").apply { writeText("another") }
        UndoLog.PhoneBatch(c,"fs.edit").write(g) { g.writeText("changed") }
        assertEquals(setOf("old","another"),FsGuard.recycleDir(c).listFiles()!!.map { it.readText() }.toSet())
        assertTrue(UndoLog.load(c).isEmpty())
    }

    @Test fun brokenIndexCannotAuthorizeOverwrite() = isolated { c, root ->
        val f = File(root,"text").apply { writeText("old") }
        val idx = File(root,"undo/index.json").apply { parentFile!!.mkdirs(); writeText("broken") }
        assertTrue(runCatching { UndoLog.PhoneBatch(c,"fs.write").write(f) { f.writeText("lost") } }.isFailure)
        assertEquals("broken",idx.readText())
        assertEquals("old",f.readText())
    }

    @Test fun interruptedPythonRetryPreservesManualEditAcrossProcessBoundary() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        assertEquals("app.fds.android.securitytest", ctx.packageName)
        val ws = File(ctx.filesDir, "code_ws").canonicalFile
        val dir = File(ws, "retry-" + UUID.randomUUID())
        val task = checkNotNull(Grants.beginTask { Scope.of("file.read:*") })
        try {
            check(dir.mkdirs())
            val f = File(dir, "data.txt").apply { writeText("original") }
            val store = PythonUndo.store(ctx)
            // 持久化与 :py 中断相同的状态，不调用旧运行的 finishPython。
            val old = store.forPython("interrupted")
            old.beforeChange(task.taskId, "Python", f)
            f.writeText("partial")
            f.writeText("manual")
            val script = File(dir, "retry.py")
            script.writeText("with open('${dir.name}/data.txt', 'w') as out:\n    out.write('result')\n")
            val result = PySandbox.run(ctx, ws.path, "${dir.name}/retry.py", 90_000L)
            assertTrue(result.toString(), result.optBoolean("ok"))
            assertEquals("result", f.readText())
            assertTrue(runCatching { old.finishPython(task.taskId, setOf(f.path)) }.isFailure)
            val archived = store.tasks().single { t ->
                t.id != task.taskId && t.changes.any { it.path == f.path }
            }
            val backup = archived.changes.single()
            assertEquals("pending:interrupted", backup.post)
            assertEquals("original", store.objectFile(checkNotNull(backup.hash)).readText())
            store.undo(archived.id)
            assertEquals("result", f.readText())
            store.undo(task.taskId)
            assertEquals("manual", f.readText())
        } finally {
            Grants.endTask(task)
            dir.deleteRecursively()
        }
    }
}
