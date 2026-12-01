// SPDX-License-Identifier: GPL-3.0-only
package com.huluwa.nativeapp

import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import kotlin.math.roundToInt

/** 在进度条上方跟随目标位置显示定位时间。 */
internal class PlaybackSeekTime(private val root: FrameLayout) {
    private var anchor: View? = null
    private var anchorRatio = 0f
    private val anchorLocation = IntArray(2)
    private val rootLocation = IntArray(2)
    private val card = TextView(root.context).apply {
        setTextColor(Color.WHITE)
        textSize = 13f
        gravity = Gravity.CENTER
        setSingleLine(true)
        setPadding(dp(8), dp(4), dp(8), dp(4))
        background = TvStyle.shape(context, Color.argb(235, 16, 20, 28), radius = 8)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> placeCard() }
    }

    fun show(anchor: View, ratio: Float, text: String) {
        this.anchor = anchor
        anchorRatio = ratio
        if (card.text != text) card.text = text
        if (card.parent !== root) {
            root.addView(card, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.LEFT))
        }
        placeCard()
    }

    fun hide() {
        anchor = null
        root.removeView(card)
    }

    private fun dp(value: Int) = (value * root.resources.displayMetrics.density).roundToInt()

    private fun placeCard() {
        val bar = anchor ?: return
        if (!bar.isAttachedToWindow || root.width == 0 || bar.width == 0) return
        bar.getLocationInWindow(anchorLocation)
        root.getLocationInWindow(rootLocation)
        val center = anchorLocation[0] - rootLocation[0] + bar.width * anchorRatio
        card.translationX = (center - card.width / 2f).coerceIn(0f, (root.width - card.width).coerceAtLeast(0).toFloat())
        card.translationY = (anchorLocation[1] - rootLocation[1] - card.height - dp(6)).coerceAtLeast(0).toFloat()
    }
}
