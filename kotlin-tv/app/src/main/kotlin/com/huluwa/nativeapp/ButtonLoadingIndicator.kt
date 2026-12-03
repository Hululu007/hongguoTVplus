// SPDX-License-Identifier: GPL-3.0-only
package com.huluwa.nativeapp

import android.graphics.drawable.Animatable
import android.view.View
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.graphics.drawable.DrawableCompat

/** 顶部操作按钮共用加载圈，页面解绑时停止动画，避免持有离开的页面。 */
internal class ButtonLoadingIndicator(
    private val button: TextView,
    private val label: String,
    private val loadingLabel: String,
    color: Int,
) {
    private val spinner = ProgressBar(button.context, null, android.R.attr.progressBarStyleSmall)
        .indeterminateDrawable.mutate().also {
            DrawableCompat.setTint(it, color)
            val size = (18 * button.resources.displayMetrics.density).toInt()
            it.setBounds(0, 0, size, size)
        }
    private var loading = false

    init {
        button.compoundDrawablePadding = (8 * button.resources.displayMetrics.density).toInt()
        button.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) {
                if (loading) (spinner as? Animatable)?.start()
            }
            override fun onViewDetachedFromWindow(view: View) {
                (spinner as? Animatable)?.stop()
            }
        })
    }

    fun update(next: Boolean, enabled: Boolean = true) {
        button.isEnabled = next || enabled
        button.isClickable = !next && enabled
        button.alpha = if (button.isEnabled) 1f else .4f
        if (loading == next) return
        loading = next
        button.text = if (next) loadingLabel else label
        button.contentDescription = if (next) "$label，正在加载" else label
        button.setCompoundDrawables(spinner.takeIf { next }, null, null, null)
        if (next && button.isAttachedToWindow) (spinner as? Animatable)?.start()
        else (spinner as? Animatable)?.stop()
    }
}
