package app.fds.core.isolation

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.fds.core.kernel.fs.PhoneLib
import app.fds.core.kernel.grant.Grants
import app.fds.core.kernel.grant.Scope
import app.fds.core.kernel.grant.TaskHandle
import app.fds.workerprotocol.WorkerIdentity
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

/** Synthetic jobs only: no files, sensitive data or real device actions. */
@RunWith(AndroidJUnit4::class)
class PythonPreviewLifecycleTest {
    @org.junit.Before fun enableFixtureConsent() {
        val store = Grants.store
        store.revokePreview()
        check(store.allowPreview(store.previewConsent()))
    }
    @org.junit.After fun clearFixtureConsent() { Grants.store.revokePreview() }

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private fun lease(): TaskHandle = requireNotNull(Grants.beginTask {
        Scope.of("script.preview:python-worker") })

    private fun busy(h: TaskHandle, entered: CountDownLatch): FutureTask<JSONObject> {
        val task = FutureTask {
            SeparatePythonFilePreview.run(context, h, """
                import fds
                fds.say("entered")
                while True:
                    pass
            """.trimIndent(), PhoneLib.INIT, PhoneLib.PY, { tool, _ ->
                check(tool == "__say")
                entered.countDown()
                """{"ok":true,"data":{}}"""
            }, { false })
        }
        Thread(task, "preview-lifecycle-test").apply { isDaemon = true }.start()
        return task
    }

    private fun assertFreshWorkerWorks() {
        val h = lease()
        try {
            val result = SeparatePythonFilePreview.run(context, h,
                """import fds
fds.call("__fs_manifest", ops=[])
print("fresh worker")
""", PhoneLib.INIT, PhoneLib.PY,
                { tool, _ ->
                    check(tool == "__fs_manifest")
                    """{"ok":true,"data":{}}"""
                }, { false })
            assertTrue(result.toString(), result.optBoolean("ok"))
        } finally { Grants.endTask(h) }
    }

    @Test fun stoppingLeaseTerminatesBusyInterpreterAndAllowsFreshWorker() {
        assertEquals(WorkerIdentity.HOST_TEST, context.packageName)
        val h = lease()
        val entered = CountDownLatch(1)
        val task = busy(h, entered)
        try {
            assertTrue("Python loop never entered", entered.await(10, TimeUnit.SECONDS))
            SystemClock.sleep(250)
            assertFalse("job exited before cancellation", task.isDone)
            Grants.endTask(h)
            val result = task.get(8, TimeUnit.SECONDS)
            assertFalse(result.toString(), result.optBoolean("ok"))
        } finally { Grants.endTask(h) }
        assertFreshWorkerWorks()
    }

    @Test fun independentWatchdogTerminatesBusyInterpreterBeforeHostDeadline() {
        assertEquals(WorkerIdentity.HOST_TEST, context.packageName)
        val h = lease()
        val entered = CountDownLatch(1)
        val start = SystemClock.elapsedRealtime()
        val task = busy(h, entered)
        try {
            assertTrue("Python loop never entered", entered.await(10, TimeUnit.SECONDS))
            val result = task.get(27, TimeUnit.SECONDS)
            assertFalse(result.toString(), result.optBoolean("ok"))
            assertTrue("host timeout, not worker watchdog",
                SystemClock.elapsedRealtime() - start < 29_000)
        } finally { Grants.endTask(h) }
        assertFreshWorkerWorks()
    }

    @Test fun productionProfileNeverAcceptsDisposableTestPair() {
        assertEquals(WorkerIdentity.HOST_TEST, context.packageName)
        assertNotNull(WorkerIdentity.workerUid(context, false, ""))
        assertNull(WorkerIdentity.workerUid(context, false, "a".repeat(64)))
        assertNull(WorkerIdentity.workerUid(context, true, "a".repeat(64)))
        assertNull(WorkerIdentity.workerUid(context, true, ""))
    }
}
