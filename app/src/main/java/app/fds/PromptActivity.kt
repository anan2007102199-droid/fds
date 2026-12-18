package app.fds

import android.app.Activity
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** A normal page that shows an approval or a question while floating windows are hidden by the system. */
class PromptActivity : Activity() {
    private var req: PromptBridge.Req? = null
    private var done = false

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val r = PromptBridge.pending
        if (r == null) {
            finish()
            return
        }
        req = r
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(dp(24), dp(24), dp(24), dp(16))
        box.background = GradientDrawable().apply {
            setColor(ViewLook.panel()); setStroke(2, ViewLook.stroke())
            cornerRadius = dp(16).toFloat()
        }
        val title = TextView(this)
        title.text = r.title
        title.setTextColor(ViewLook.text())
        title.textSize = 18f
        val body = TextView(this)
        body.text = r.body
        body.setTextColor(ViewLook.text())
        body.textSize = 16f
        body.setPadding(0, dp(10), 0, dp(10))
        box.addView(title)
        box.addView(body)

        val approval = r.approval
        val answer = r.answer
        if (approval != null) {
            if (r.offerGrant) {
                box.addView(button(r.grantText, true) { finishWith { approval.complete(CHOICE_TASK_PAGE) } })
                if (r.alwaysText.isNotBlank()) {
                    box.addView(button(r.alwaysText) { finishWith { approval.complete(CHOICE_ALWAYS_PAGE) } })
                } else {
                    box.addView(button("只允许这一次") { finishWith { approval.complete(CHOICE_ONCE_PAGE) } })
                }
            } else {
                box.addView(button("允许", true) { finishWith { approval.complete(CHOICE_ONCE_PAGE) } })
            }
            box.addView(button("拒绝") { finishWith { approval.complete(0) } })
        } else if (answer != null) {
            if (r.options.isNotEmpty()) {
                for (o in r.options) box.addView(button(o) { finishWith { answer.complete(o) } })
            } else {
                val edit = EditText(this)
                edit.setTextColor(ViewLook.text())
                edit.setHintTextColor(ViewLook.hint())
                edit.hint = "输入你的回答"
                edit.setBackgroundColor(ViewLook.field())
                edit.setPadding(dp(12), dp(8), dp(12), dp(8))
                box.addView(edit)
                box.addView(button("确定", true) {
                    val t = edit.text.toString().trim()
                    finishWith { answer.complete(if (t.isEmpty()) null else t) }
                })
            }
            box.addView(button("取消") { finishWith { answer.complete(null) } })
        }
        val scroll = ScrollView(this)
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.gravity = Gravity.CENTER
        val frame = LinearLayout(this)
        frame.orientation = LinearLayout.VERTICAL
        frame.gravity = Gravity.CENTER
        frame.setPadding(dp(16), dp(48), dp(16), dp(16))
        frame.setBackgroundColor(0xAA000000.toInt())
        frame.addView(box, lp)
        scroll.isFillViewport = true
        scroll.addView(frame, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        setContentView(scroll)
    }

    private fun button(text: String, primary: Boolean = false, onClick: () -> Unit): Button {
        val b = ViewLook.button(this, primary)
        b.text = text
        b.setOnClickListener { onClick() }
        return b
    }

    private fun finishWith(complete: () -> Unit) {
        done = true
        complete()
        finish()
    }

    override fun onDestroy() {
        // Closed without answering (back button, swipe away): treat as "no".
        if (!done) {
            req?.approval?.complete(0)
            req?.answer?.complete(null)
        }
        super.onDestroy()
    }
}

// Same meaning as the choices in OverlayApproval.
const val CHOICE_ONCE_PAGE = 1
const val CHOICE_TASK_PAGE = 2
const val CHOICE_ALWAYS_PAGE = 3
