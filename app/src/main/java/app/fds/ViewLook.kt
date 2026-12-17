package app.fds

import android.content.Context
import android.content.res.Configuration

/**
 * 悬浮球、审批弹窗、输入框这些不是 Compose 画的窗口，也用“纸与月”的颜色：
 * 跟着设置里的外观走（纸 / 夜 / 跟随系统）。
 */
object ViewLook {
    fun dark(c: Context? = TaskOutputs.ctx): Boolean {
        if (c == null) return true
        return when (c.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE).getString(Look.KEY, "paper")) {
            "night" -> true
            "system" -> (c.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
            else -> false
        }
    }

    /** 弹窗底色（带一点点透明）。 */
    fun panel(c: Context? = TaskOutputs.ctx): Int = if (dark(c)) 0xF21B1530.toInt() else 0xF5F3F0EA.toInt()
    /** 小气泡底色。 */
    fun bubble(c: Context? = TaskOutputs.ctx): Int = if (dark(c)) 0xE61B1530.toInt() else 0xEEF3F0EA.toInt()
    fun text(c: Context? = TaskOutputs.ctx): Int = if (dark(c)) 0xFFECE8FF.toInt() else 0xFF2A2350.toInt()
    fun hint(c: Context? = TaskOutputs.ctx): Int = if (dark(c)) 0xFF9A93BD.toInt() else 0xFF8A83A8.toInt()
    /** 输入框底色。 */
    fun field(c: Context? = TaskOutputs.ctx): Int = if (dark(c)) 0x33FFFFFF else 0x144E3BC4
    /** 细边框（印刷线条的感觉）。 */
    fun stroke(c: Context? = TaskOutputs.ctx): Int = if (dark(c)) 0xFF3A3360.toInt() else 0xFFD3CCE6.toInt()
    /** 主按钮底色（和应用里的“开始体检”那种按钮一样）。 */
    fun accent(c: Context? = TaskOutputs.ctx): Int = if (dark(c)) 0xFFB9A8FF.toInt() else 0xFF4E3BC4.toInt()
    fun onAccent(c: Context? = TaskOutputs.ctx): Int = if (dark(c)) 0xFF1B1530.toInt() else 0xFFFFFFFF.toInt()

    /**
     * 弹窗里的按钮：圆角胶囊，和应用里一致。primary = 主要那个（允许、确定、执行），其余是描边的。
     */
    fun button(c: Context, primary: Boolean = false): android.widget.Button {
        val b = android.widget.Button(c)
        val d = c.resources.displayMetrics.density
        val bg = android.graphics.drawable.GradientDrawable().apply {
            cornerRadius = 999f
            if (primary) setColor(accent(c)) else { setColor(0x00000000); setStroke((1.5f * d).toInt().coerceAtLeast(1), stroke(c)) }
        }
        b.background = android.graphics.drawable.InsetDrawable(bg, (4 * d).toInt(), (4 * d).toInt(), (4 * d).toInt(), (4 * d).toInt())
        b.setTextColor(if (primary) onAccent(c) else text(c))
        b.isAllCaps = false
        b.stateListAnimator = null
        b.textSize = 14f
        b.setPadding((18 * d).toInt(), (10 * d).toInt(), (18 * d).toInt(), (10 * d).toInt())
        return b
    }
}
