// SPDX-License-Identifier: GPL-3.0-only
package com.huluwa.nativeapp

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View

/**
 * 播放页进度条：显示进度，也接受鼠标 / 触摸拖动定位。
 *
 * 为什么不用系统 SeekBar：TV 主题下它的 thumb 又小又难瞄，轨道粗细也不受控。
 * 这里轨道只画 4dp，可点区域却有 28dp——鼠标落在轨道上下十来像素都能按住，
 * 拖动时预览目标、松手后跳转。滚轮停在条上按设定步长跳转，滚在画面别处仍是换集，
 * 两种手势靠「指针有没有落在条上」天然分开。
 *
 * 拖动期间对 [progress] 的写入会被忽略：播放器每秒刷新一次进度，
 * 不挡住的话手指按住的位置会被播放位置拽回去，拖到一半就跳。
 *
 * 轨道粗细与配色可自定义：电视版用主题色粗轨道，手机播放页按第三方参考实现的样式
 * 传白色细线 + 小圆点（[trackColor] / [fillColor] / [thumbRadiusDp] / [trackHeightDp]）。
 */
class PlaybackSeekBar(
    context: Context,
    private val trackColor: Int = TvStyle.surface,
    private val fillColor: Int = TvStyle.accent,
    private val thumbRadiusDp: Float = 5f,
    private val trackHeightDp: Float = 4f,
) : View(context) {

    /** 进度上限，沿用旧 ProgressBar 的 0..max 口径（默认 1000）。 */
    var max: Int = 1000
        set(value) {
            field = value.coerceAtLeast(1)
            current = current.coerceIn(0, field)
            invalidate()
        }

    private var current = 0

    /** 当前进度（0..max）。拖动中写入无效，见类注释。 */
    var progress: Int
        get() = current
        set(value) {
            if(dragging) return
            current = value.coerceIn(0, max)
            invalidate()
        }

    var bufferedProgress: Int = 0
        set(value) {
            field = value.coerceIn(0, max)
            invalidate()
        }

    var onScrubPreview: ((ratio: Float) -> Unit)? = null
    var onScrubCommit: ((ratio: Float) -> Unit)? = null
    var onScrubCancel: (() -> Unit)? = null
    var onScrollStep: ((direction: Int) -> Unit)? = null

    val scrubbing: Boolean get() = dragging
    private var dragging = false
    private var pointerId = -1
    private var hovered = false
    private val density = resources.displayMetrics.density
    private val trackHeight = trackHeightDp * density
    private val thumbRadius = thumbRadiusDp * density
    private val thumbHoverRadius = (thumbRadiusDp + 2f) * density
    private val thumbDragRadius = (thumbRadiusDp + 3f) * density
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = trackColor }
    private val bufferPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x70FFFFFF }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = fillColor }
    private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = fillColor }
    private val rect = RectF()

    init {
        // 可点击才会参与触摸命中；不抢遥控焦点，焦点仍在播放控制条上
        isClickable = true
        isFocusable = false
        isFocusableInTouchMode = false
    }

    override fun onDraw(canvas: Canvas) {
        val cy = height / 2f
        val w = width.toFloat()
        if(w <= trackHeight) return
        val radius = trackHeight / 2
        rect.set(0f, cy - radius, w, cy + radius)
        canvas.drawRoundRect(rect, radius, radius, trackPaint)
        if (bufferedProgress > current) {
            val bufferedRight = (w * bufferedProgress / max).coerceIn(radius, w)
            rect.set(0f, cy - radius, bufferedRight, cy + radius)
            canvas.drawRoundRect(rect, radius, radius, bufferPaint)
        }
        val ratio = (current.toFloat() / max).coerceIn(0f, 1f)
        val fillRight = (w * ratio).coerceIn(radius, w)
        if(ratio > 0f) {
            rect.set(0f, cy - radius, fillRight, cy + radius)
            canvas.drawRoundRect(rect, radius, radius, fillPaint)
        }
        val r = when {
            dragging -> thumbDragRadius
            hovered -> thumbHoverRadius
            else -> thumbRadius
        }
        canvas.drawCircle(fillRight.coerceIn(r, (w - r).coerceAtLeast(r)), cy, r, thumbPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled || !isClickable) {
            val wasDragging = dragging
            cancelScrub()
            return wasDragging
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                dragging = true
                pointerId = event.getPointerId(0)
                parent?.requestDisallowInterceptTouchEvent(true)
                previewAt(event.x)
                return true
            }
            MotionEvent.ACTION_MOVE -> if (dragging) {
                val index = event.findPointerIndex(pointerId)
                if (index >= 0) previewAt(event.getX(index)) else cancelScrub()
                return true
            }
            MotionEvent.ACTION_UP -> if (dragging) {
                val ratio = positionRatio(event.x)
                endScrub()
                onScrubCommit?.invoke(ratio)
                performClick()
                return true
            }
            MotionEvent.ACTION_POINTER_UP -> if (dragging && event.getPointerId(event.actionIndex) == pointerId) {
                cancelScrub()
                return true
            }
            MotionEvent.ACTION_CANCEL -> if (dragging) {
                cancelScrub()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    fun cancelScrub() {
        if (!dragging) return
        endScrub()
        onScrubCancel?.invoke()
    }

    override fun onDetachedFromWindow() {
        cancelScrub()
        super.onDetachedFromWindow()
    }

    private fun endScrub() {
        dragging = false
        pointerId = -1
        parent?.requestDisallowInterceptTouchEvent(false)
        invalidate()
    }

    private fun positionRatio(x: Float) = (x / width.coerceAtLeast(1)).coerceIn(0f, 1f)

    private fun previewAt(x: Float) {
        val ratio = positionRatio(x)
        current = (ratio * max).toInt().coerceIn(0, max)
        invalidate()
        onScrubPreview?.invoke(ratio)
    }

    /** 鼠标滚轮：只在指针停在进度条上时生效，画面其它位置的滚轮仍归换集手势。 */
    override fun onGenericMotionEvent(event: MotionEvent): Boolean {
        if(isEnabled && !dragging && onScrollStep != null && event.actionMasked == MotionEvent.ACTION_SCROLL && event.isFromSource(InputDevice.SOURCE_MOUSE)) {
            val delta = event.getAxisValue(MotionEvent.AXIS_VSCROLL)
            if(delta != 0f) { onScrollStep?.invoke(if(delta > 0) 1 else -1); return true }
        }
        return super.onGenericMotionEvent(event)
    }

    override fun onHoverEvent(event: MotionEvent): Boolean {
        when(event.actionMasked) {
            MotionEvent.ACTION_HOVER_ENTER -> if(!hovered) { hovered = true; invalidate() }
            MotionEvent.ACTION_HOVER_EXIT -> if(hovered) { hovered = false; invalidate() }
        }
        return super.onHoverEvent(event)
    }
}
