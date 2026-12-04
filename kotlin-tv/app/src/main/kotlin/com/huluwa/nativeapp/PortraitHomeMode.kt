// SPDX-License-Identifier: GPL-3.0-only
package com.huluwa.nativeapp

import android.app.AlertDialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout

/** 首页展示方式独立于浅深色外观，未保存选择时默认使用刷剧模式。 */
enum class PortraitHomeMode(val label: String, val summary: String) {
    IMMERSIVE("刷剧模式", "打开即看，上下滑动换一部"),
    POSTERS("海报模式", "保留三列海报，点开后看剧");

    companion object {
        fun current(): PortraitHomeMode {
            val stored = StartupSettings.string("phoneHomeModeV2")
            for (mode in entries) {
                if (mode.name == stored) return mode
            }
            return IMMERSIVE
        }
    }
}

/** 两张预览卡共用现有手机底部面板，点选即保存。 */
internal class PortraitHomeModePicker(private val activity: MainActivity) : View.OnClickListener {
    private var dialog: AlertDialog? = null

    fun show(): AlertDialog {
        val content = PortraitUi.column(activity)
        for (mode in PortraitHomeMode.entries) {
            val params = LinearLayout.LayoutParams(-1, -2)
            params.bottomMargin = dp(12)
            content.addView(card(mode), params)
        }
        val hint = PortraitUi.text(activity, "之后可在设置 → 首页模式中随时切换", 12f, PortraitStyle.muted)
        hint.gravity = Gravity.CENTER
        hint.setPadding(0, dp(10), 0, dp(4))
        content.addView(hint)
        return PhoneDialog.sheet(activity, "首页模式", "记住你的选择，下次打开首页直接进入。", content).also {
            dialog = it
            it.show()
        }
    }

    private fun card(mode: PortraitHomeMode): LinearLayout {
        val selected = PortraitHomeMode.current() == mode
        val card = PortraitUi.row(activity)
        card.minimumHeight = dp(112)
        card.setPadding(dp(14), dp(14), dp(14), dp(14))
        val selectedColor = if (PortraitStyle.isDark) Color.rgb(34, 47, 29) else Color.rgb(244, 249, 240)
        card.background = PortraitStyle.selectable(activity,
            if (selected) selectedColor else PhoneDialog.groupBackground(activity), 16,
            if (selected) PortraitStyle.navigationSelected else PortraitStyle.outline)
        card.tag = mode
        card.isSelected = selected
        card.isFocusable = true
        card.contentDescription = "${mode.label}，${mode.summary}，${if (selected) "已选中" else "未选中"}"
        card.setOnClickListener(this)
        card.addView(PortraitHomeModePreview(activity, mode), LinearLayout.LayoutParams(dp(62), dp(80)))
        val labels = PortraitUi.column(activity)
        val title = PortraitUi.text(activity, mode.label, 16f)
        title.setTypeface(null, Typeface.BOLD)
        labels.addView(title)
        val summary = PortraitUi.text(activity, mode.summary, 11f, PortraitStyle.secondaryText)
        summary.setPadding(0, dp(8), 0, 0)
        summary.maxLines = 2
        labels.addView(summary)
        val labelParams = LinearLayout.LayoutParams(0, -2, 1f)
        labelParams.leftMargin = dp(14)
        labelParams.rightMargin = dp(8)
        card.addView(labels, labelParams)
        val check = PortraitUi.text(activity, if (selected) "✓" else "", 14f, Color.WHITE)
        check.gravity = Gravity.CENTER
        check.background = PortraitStyle.shape(activity,
            if (selected) PortraitStyle.navigationSelected else Color.TRANSPARENT, 12,
            if (selected) Color.TRANSPARENT else PortraitStyle.outline)
        card.addView(check, LinearLayout.LayoutParams(dp(22), dp(22)))
        return card
    }

    private fun dp(value: Int): Int {
        return PortraitUi.dp(activity, value)
    }

    override fun onClick(view: View) {
        val mode = view.tag as PortraitHomeMode
        dialog?.dismiss()
        activity.phoneSetHomeMode(mode)
    }
}

/** 本机绘制模式缩略图，不请求额外图片或播放视频。 */
private class PortraitHomeModePreview(context: Context, private val mode: PortraitHomeMode) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bounds = RectF()
    private val play = Path()

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val unit = width / 62f
        val saved = canvas.save()
        canvas.scale(unit, height / 80f)
        bounds.set(0f, 0f, 62f, 80f)
        paint.color = if (mode == PortraitHomeMode.POSTERS) Color.WHITE else Color.rgb(11, 39, 39)
        canvas.drawRoundRect(bounds, 8f, 8f, paint)
        paint.color = if (mode == PortraitHomeMode.POSTERS) Color.rgb(50, 60, 45) else Color.WHITE
        canvas.drawRoundRect(6f, 7f, 24f, 10f, 1.5f, 1.5f, paint)
        if (mode == PortraitHomeMode.POSTERS) {
            val colors = intArrayOf(Color.rgb(190, 206, 186), Color.rgb(216, 197, 164), Color.rgb(150, 184, 177))
            for (index in 0 until 6) {
                paint.color = colors[index % 3]
                val x = 6f + index % 3 * 17f
                val y = 18f + index / 3 * 24f
                canvas.drawRoundRect(x, y, x + 14f, y + 20f, 2f, 2f, paint)
            }
        } else {
            paint.color = Color.rgb(28, 96, 95)
            canvas.drawCircle(39f, 32f, 21f, paint)
            paint.color = Color.rgb(9, 22, 23)
            canvas.drawCircle(27f, 43f, 10f, paint)
            bounds.set(14f, 50f, 42f, 80f)
            canvas.drawRoundRect(bounds, 13f, 13f, paint)
            paint.color = Color.WHITE
            play.reset()
            play.moveTo(27f, 30f)
            play.lineTo(27f, 42f)
            play.lineTo(37f, 36f)
            play.close()
            canvas.drawPath(play, paint)
            canvas.drawRoundRect(7f, 61f, 37f, 64f, 1.5f, 1.5f, paint)
            paint.alpha = 140
            canvas.drawRoundRect(7f, 67f, 47f, 69f, 1f, 1f, paint)
            paint.alpha = 255
        }
        paint.color = Color.rgb(151, 201, 110)
        canvas.drawRoundRect(10f, 74f, 52f, 77f, 1.5f, 1.5f, paint)
        canvas.restoreToCount(saved)
    }
}
