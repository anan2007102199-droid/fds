package app.fds.update

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * 敏感确认（接管损坏记录、解除结果不明、重建更新记录、允许用途授权、确认安装等）统一入口。
 * 独立不导出的 Activity：FLAG_SECURE、隐藏悬浮窗、丢弃被遮挡的触摸；最后一步必须通过系统身份验证（指纹/锁屏密码）。
 * 从发起到 Activity 销毁，阻断 FDS 自动输入。系统身份验证仍为执行条件。
 * 没有设置锁屏的手机会拒绝。请求只在本进程内存，2 分钟过期，用一次即作废。
 */
/** 敏感确认要不要系统身份验证：没设锁屏的手机不需要；设了的默认需要，用户可以关（关它本身要验证一次）。 */
object SensitiveAuth {
    const val KEY = "sensitive_auth"
    fun secure(c: Context) = c.getSystemService(KeyguardManager::class.java)?.isDeviceSecure == true
    fun enabled(c: Context) = c.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE).getBoolean(KEY, true)
    fun needed(c: Context) = secure(c) && enabled(c)
}

object SensitiveConfirm {
    fun request(c: Context, title: String, body: String, action: () -> String, onResult: (String) -> Unit) {
        PendingConfirmation.request(c, title, body, action, onResult)
    }
}

// Neither the action nor the authentication callback is exposed to other modules.
private object PendingConfirmation {
    class Req(val action: () -> String, val onResult: (String) -> Unit)
    class Page(val title: String, val body: String, val window: ConfirmationWindow<Req>)
    private val main = Handler(Looper.getMainLooper())
    private var page: Page? = null
    private var owner: String? = null
    private var dismiss: (() -> Unit)? = null
    private var timeout: Runnable? = null

    fun request(c: Context, title: String, body: String, action: () -> String, onResult: (String) -> Unit) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post { request(c, title, body, action, onResult) }
            return
        }
        val token = java.util.UUID.randomUUID().toString()
        if (!confirmationGate.reserve(token)) {
            main.post { onResult("自动操作或另一项确认尚未结束，请稍后重试") }
            return
        }
        owner = token
        page = Page(title, body, ConfirmationWindow(token, Req(action, onResult), SystemClock::elapsedRealtime))
        val expiry = Runnable {
            if (owner == token) {
                val close = dismiss
                if (close != null) close() else detach(token, "这次确认已过期，未执行")
            }
        }
        timeout = expiry
        if (!main.postDelayed(expiry, ConfirmationWindow.TTL)) {
            detach(token, "无法启动确认计时，未执行")
            return
        }
        try {
            c.startActivity(Intent(c, SensitiveConfirmActivity::class.java).putExtra("t", token)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_HISTORY))
        } catch (_: Exception) { detach(token, "无法打开确认页面，未执行") }
    }

    fun attach(token: String?, close: () -> Unit): Page? {
        if (token == null || token != owner || dismiss != null) return null
        val current = page ?: return null
        if (!current.window.attach(token)) {
            detach(token, "这次确认已过期，未执行")
            return null
        }
        dismiss = close
        return current
    }

    fun detach(token: String?, msg: String) {
        if (token == null || token != owner) return
        val r = page?.window?.close()
        timeout?.let { main.removeCallbacks(it) }
        timeout = null
        page = null
        owner = null
        dismiss = null
        confirmationGate.release(token)
        if (r != null) post(r, msg)
    }

    fun post(r: Req, msg: String) = main.post { r.onResult(msg) }
}

class SensitiveConfirmActivity : Activity() {
    private var page: PendingConfirmation.Page? = null
    private var token: String? = null
    private var cancel: CancellationSignal? = null
    private var finished = false
    private var reason = "已取消"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val id = intent.getStringExtra("t")
        val r = PendingConfirmation.attach(id) { done("这次确认已过期，未执行") }
            ?: run { finish(); return }
        token = id
        page = r
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        if (Build.VERSION.SDK_INT >= 31) { try { window.setHideOverlayWindows(true) } catch (_: Exception) { finish(); return } }
        val pad = (20 * resources.displayMetrics.density).toInt()
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad, pad, pad); filterTouchesWhenObscured = true }
        body.addView(TextView(this).apply { text = r.title; textSize = 20f })
        body.addView(TextView(this).apply { text = r.body; textSize = 16f; setPadding(0, pad / 2, 0, pad / 2) })
        body.addView(Button(this).apply { text = "取消"; filterTouchesWhenObscured = true; setOnClickListener { done("已取消") } })
        val button = when {
            !SensitiveAuth.needed(this) -> "确认"
            Build.VERSION.SDK_INT >= 30 -> "确认（需要验证生物识别或锁屏凭据）"
            else -> "确认（Android 10 需要硬件支持的强生物识别）"
        }
        body.addView(Button(this).apply { text = button; filterTouchesWhenObscured = true; setOnClickListener { authenticate(r) } })
        setContentView(ScrollView(this).apply { addView(body) })
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        val blocked = MotionEvent.FLAG_WINDOW_IS_OBSCURED or MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED
        if (event.flags and blocked != 0) return true
        return super.dispatchTouchEvent(event)
    }

    private fun authenticate(r: PendingConfirmation.Page) {
        if (finished || cancel != null || isFinishing || isDestroyed) return
        val attempt = r.window.begin() ?: run { done("这次确认已过期，未执行"); return }
        // 手机没设锁屏，或用户关掉了「敏感确认用身份验证」：本页点确认即执行（仍是防遮挡、防自动点击的独立页面）
        if (!SensitiveAuth.needed(this)) { complete(attempt); return }
        val c = CancellationSignal().also { cancel = it }
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                BiometricPrompt.Builder(this).setTitle(r.title).setSubtitle("只有你本人能完成这一步")
                    .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.DEVICE_CREDENTIAL)
                    .build().authenticate(c, mainExecutor, callback(attempt))
            } else {
                prepareAndroid10(r, c, attempt)
            }
        } catch (e: Exception) { done("系统身份验证没能启动，未执行") }
    }

    private fun activePrompt(c: CancellationSignal): Boolean =
        !finished && !isFinishing && !isDestroyed && cancel === c && !c.isCanceled

    private fun prepareAndroid10(r: PendingConfirmation.Page, c: CancellationSignal, attempt: Any) {
        Thread {
            val proof = try { Android10Proof.prepare() } catch (_: Exception) { null }
            mainExecutor.execute {
                if (!activePrompt(c)) return@execute
                if (proof == null) {
                    done("Android 10 需要已录入且支持硬件密钥的强生物识别，未执行")
                    return@execute
                }
                try {
                    BiometricPrompt.Builder(this).setTitle(r.title)
                        .setSubtitle("请用已录入的强生物识别完成验证")
                        .setNegativeButton("取消", mainExecutor) { _, _ -> done("已取消") }
                        .build().authenticate(proof.crypto, c, mainExecutor, callback(attempt, proof))
                } catch (_: Exception) { done("无法启动强生物识别，未执行") }
            }
        }.start()
    }

    private fun callback(attempt: Any, proof: Android10Proof? = null) =
        object : BiometricPrompt.AuthenticationCallback() {
        override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) {
            val c = cancel ?: return
            if (!activePrompt(c)) return
            if (result == null) { done("身份验证结果无效，未执行"); return }
            if (Build.VERSION.SDK_INT >= 30) {
                val type = result.authenticationType
                if (type != BiometricPrompt.AUTHENTICATION_RESULT_TYPE_BIOMETRIC &&
                    type != BiometricPrompt.AUTHENTICATION_RESULT_TYPE_DEVICE_CREDENTIAL) {
                    done("身份验证类型无效，未执行")
                    return
                }
                complete(attempt)
                return
            }
            if (proof == null) { done("缺少硬件密钥验证，未执行"); return }
            try {
                Thread {
                    val ok = proof.verify(result)
                    mainExecutor.execute {
                        if (!activePrompt(c)) return@execute
                        if (ok) complete(attempt) else done("硬件密钥验证失败，未执行")
                    }
                }.start()
            } catch (_: Exception) { done("验证未完成，未执行") }
        }
        override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) { done("没有通过身份验证，未执行") }
    }

    private fun complete(attempt: Any) {
        val r = page?.window?.claim(attempt) ?: run { done("这次确认已过期，未执行"); return }
        finished = true
        try {
            Thread {
                val msg = try { r.action() } catch (e: Exception) { "没有完成：" + (e.message ?: e.javaClass.simpleName) }
                PendingConfirmation.post(r, msg)
            }.start()
        } catch (_: Exception) {
            PendingConfirmation.post(r, "执行线程未启动，未执行")
        } finally { finish() }
    }

    private fun done(msg: String) {
        if (finished) return
        finished = true
        page?.window?.cancel()
        reason = msg
        try { cancel?.cancel() } finally { finish() }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        done("已取消")
    }

    override fun onStop() {
        // The system credential UI can itself obscure this Activity.
        if (isFinishing || isChangingConfigurations || cancel == null) done("已取消")
        super.onStop()
    }

    override fun onDestroy() {
        finished = true
        page?.window?.cancel()
        page = null
        try { cancel?.cancel() } finally {
            try { super.onDestroy() } finally { PendingConfirmation.detach(token, reason) }
        }
    }
}
