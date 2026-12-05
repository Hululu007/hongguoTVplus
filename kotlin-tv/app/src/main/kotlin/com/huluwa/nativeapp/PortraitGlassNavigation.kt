// SPDX-License-Identifier: GPL-3.0-only
package com.huluwa.nativeapp

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.LinearGradient
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewOutlineProvider
import android.view.ViewTreeObserver
import android.widget.LinearLayout
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** 原生液态玻璃导航：背景、折射水滴和清晰图标分层绘制，旧系统保留软件模糊。 */
class PortraitGlassNavigation(context: Context, private val content: View, private val darkOverride: Boolean? = null) : LinearLayout(context) {
    var onItemSelected: ((Int) -> Unit)? = null

    private val density = resources.displayMetrics.density
    private val sampleSize = 4f * density
    private val blurPadding = 24f * density
    private val sourceLocation = IntArray(2)
    private val navLocation = IntArray(2)
    private val glassBounds = RectF()
    private val innerRimBounds = RectF()
    private val sheenBounds = RectF()
    private val backdropBounds = RectF()
    private val glassPath = Path()
    private val selectionBounds = RectF()
    private val selectionTarget = RectF()
    private val selectionVelocity = RectF()
    private val dropletBounds = RectF()
    private val dropletPath = Path()
    private val selectionPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val selectionRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = density * .65f
    }
    private val activeTabPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var selectedIndex = -1
    private var pendingFromIndex = -1
    private var pendingSelectionOrigin: RectF? = null
    private var press = 0f
    private var pulse = 0f
    private var liquid = 0f
    private var animationPosted = false
    private var lastAnimationTime = 0L
    private var lifecycleReady = false
    private var drawingVisible = false
    private val backdropPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
        colorFilter = ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(1.2f) })
    }
    private var paletteRevision = -1L
    private val tintPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val sheenPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val innerRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = density
    }
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = density
    }
    private var captured: Bitmap? = null
    private var blurred: Bitmap? = null
    private var captureCanvas: Canvas? = null
    private var pixels = IntArray(0)
    private var previousPixels = IntArray(0)
    private var scratch = IntArray(0)
    private var displayedPixels = IntArray(0)
    private var hasBackdrop = false
    private var backdropSettling = false
    private var lastBackdropFrameTime = 0L
    private var optics = createPortraitGlassOptics(density)
    private var observer: ViewTreeObserver? = null
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var velocityTracker: VelocityTracker? = null
    private var touchDownTime = 0L
    private var downX = 0f
    private var downY = 0f
    private var lastTouchX = 0f
    private var lastTouchY = 0f
    private var dragging = false
    private var holding = false
    private var gestureClaimed = false
    private var gestureCancelled = false
    private var hoveredIndex = -1
    private val dark get() = darkOverride ?: PortraitStyle.isDark

    private val preDraw = ViewTreeObserver.OnPreDrawListener {
        synchronizeVisibility()
        if (drawingVisible && width > 0 && height > 0) {
            val renderer = optics
            if (renderer != null && isHardwareAccelerated) {
                content.getLocationInWindow(sourceLocation)
                getLocationInWindow(navLocation)
                try {
                    val wasReady = renderer.isReady
                    renderer.capture(content, width, height,
                        (sourceLocation[0] - navLocation[0]).toFloat(),
                        (sourceLocation[1] - navLocation[1]).toFloat(),
                        if (darkOverride == true) Color.BLACK else PortraitStyle.background)
                    check(renderer.isReady) { "导航玻璃背景图层录制后仍不可用" }
                    // 图层重建后必须重录导航自身的显示列表，不能继续复用空背景那一帧。
                    if (!wasReady) invalidate()
                } catch (error: RuntimeException) {
                    disableOptics(error)
                    updateBackdrop()
                }
            } else updateBackdrop()
        }
        true
    }
    private val animationFrame = Runnable {
        animationPosted = false
        advanceSpring()
    }
    private val holdGesture = Runnable {
        if (!gestureCancelled && isShown && childCount > 0) {
            holding = true
            claimGesture()
            moveDroplet(lastTouchX)
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        }
    }

    init {
        orientation = HORIZONTAL
        setWillNotDraw(false)
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, view.height / 2f)
                outline.alpha = .45f
            }
        }
        // 外壳单独裁剪，水滴可越过胶囊边缘，图标始终在折射层上方。
        clipToOutline = false
        clipChildren = false
        clipToPadding = false
        elevation = 12f * density
        // 父类构造期间也可能分发可见性回调，字段全部就绪后才处理生命周期。
        lifecycleReady = true
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        observer = viewTreeObserver.also { it.addOnPreDrawListener(preDraw) }
        synchronizeVisibility()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        synchronizeVisibility()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        synchronizeVisibility()
    }

    /** 缓存页通过隐藏和显示切换，不触发重新挂载，因此独立管理动画和图层恢复。 */
    private fun synchronizeVisibility() {
        if (!lifecycleReady) return
        val visible = isAttachedToWindow && isShown && windowVisibility == View.VISIBLE
        if (drawingVisible == visible) return
        drawingVisible = visible
        optics?.release()
        if (visible) {
            lastAnimationTime = 0L
            updateSelection()
            // 即使页签没变，也要恢复尚未完成的弹簧并重新录制玻璃背景。
            scheduleSpring()
            postInvalidateOnAnimation()
        } else {
            stopInteraction()
        }
    }

    private fun stopInteraction() {
        removeCallbacks(animationFrame)
        removeCallbacks(holdGesture)
        cancelChildTouch()
        touchDownTime = 0L
        animationPosted = false
        lastAnimationTime = 0L
        dragging = false
        holding = false
        gestureClaimed = false
        gestureCancelled = true
        press = 0f
        pulse = 0f
        liquid = 0f
        selectionVelocity.setEmpty()
        selectionBounds.set(selectionTarget)
        pendingSelectionOrigin = null
        pendingFromIndex = -1
        velocityTracker?.recycle()
        velocityTracker = null
        parent?.requestDisallowInterceptTouchEvent(false)
    }

    override fun onDetachedFromWindow() {
        drawingVisible = false
        stopInteraction()
        observer?.takeIf { it.isAlive }?.removeOnPreDrawListener(preDraw)
        observer = null
        optics?.release()
        captured = null
        blurred = null
        captureCanvas = null
        pixels = IntArray(0)
        previousPixels = IntArray(0)
        scratch = IntArray(0)
        displayedPixels = IntArray(0)
        hasBackdrop = false
        backdropSettling = false
        lastBackdropFrameTime = 0L
        super.onDetachedFromWindow()
    }

    /** 页签各自缓存底板；切换时接续可见水滴的位置、速度和颜色。 */
    fun continueFrom(previous: PortraitGlassNavigation) {
        if (previous === this) return
        if (!previous.selectionBounds.isEmpty && previous.width > 0 && previous.height > 0) {
            pendingSelectionOrigin = RectF(
                previous.selectionBounds.left / previous.width,
                previous.selectionBounds.top / previous.height,
                previous.selectionBounds.right / previous.width,
                previous.selectionBounds.bottom / previous.height,
            )
            selectionVelocity.set(previous.selectionVelocity)
            pulse = maxOf(previous.press, previous.pulse)
        }
        val source = previous.blurred ?: return
        if (!previous.hasBackdrop || previous.paletteRevision != PortraitStyle.revision) return
        if (blurred?.width != source.width || blurred?.height != source.height) {
            blurred = Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888)
        }
        if (displayedPixels.size != previous.displayedPixels.size) {
            displayedPixels = IntArray(previous.displayedPixels.size)
        }
        previous.displayedPixels.copyInto(displayedPixels)
        blurred!!.setPixels(displayedPixels, 0, source.width, 0, 0, source.width, source.height)
        hasBackdrop = true
        backdropSettling = true
        lastBackdropFrameTime = SystemClock.uptimeMillis() - 16L
    }

    /** 数据刷新不会打断手势或重新启动正在进行的弹簧。 */
    fun selectItem(index: Int, fromIndex: Int = -1) {
        if (index !in 0 until childCount) return
        if (selectedIndex == index && pendingSelectionOrigin == null) return
        pendingFromIndex = if (fromIndex in 0 until childCount) fromIndex else selectedIndex
        selectedIndex = index
        if (getChildAt(index).width > 0) updateSelection()
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        if (!dragging && !holding) updateSelection()
    }

    private fun itemBounds(index: Int): RectF {
        val item = getChildAt(index)
        return RectF(item.left + 2f * density, item.top + density,
            item.right - 2f * density, item.bottom - density)
    }

    private fun updateSelection() {
        if (selectedIndex !in 0 until childCount || getChildAt(selectedIndex).width == 0) return
        val target = itemBounds(selectedIndex)
        val fromIndex = pendingFromIndex
        pendingFromIndex = -1
        val inherited = pendingSelectionOrigin?.let {
            RectF(it.left * width, it.top * height, it.right * width, it.bottom * height)
        }
        pendingSelectionOrigin = null
        if (dragging || holding) return
        val moved = fromIndex in 0 until childCount && fromIndex != selectedIndex
        if (inherited == null && !moved && target == selectionTarget && !selectionBounds.isEmpty) return
        if (inherited != null) selectionBounds.set(inherited)
        else if (selectionBounds.isEmpty) selectionBounds.set(if (moved) itemBounds(fromIndex) else target)
        selectionTarget.set(target)
        if (moved || inherited != null) pulse = maxOf(pulse, .72f)
        scheduleSpring()
    }

    private fun scheduleSpring() {
        if (!drawingVisible) return
        if (Build.VERSION.SDK_INT >= 26 && !ValueAnimator.areAnimatorsEnabled()) {
            selectionBounds.set(selectionTarget)
            selectionVelocity.setEmpty()
            press = if (dragging || holding) 1f else 0f
            pulse = 0f
            invalidate()
            return
        }
        if (!animationPosted && isAttachedToWindow) {
            animationPosted = true
            postOnAnimation(animationFrame)
        }
        invalidate()
    }

    /** 使用实际帧间隔和小步积分，快速连续点击也能接续当前速度。 */
    private fun advanceSpring() {
        if (!drawingVisible || !isShown || selectionBounds.isEmpty) {
            lastAnimationTime = 0L
            return
        }
        val now = SystemClock.uptimeMillis()
        val elapsed = if (lastAnimationTime == 0L) .016f else ((now - lastAnimationTime) / 1000f).coerceIn(.001f, .032f)
        lastAnimationTime = now
        val steps = ceil(elapsed * 120f).toInt().coerceAtLeast(1)
        val dt = elapsed / steps
        val stiffness = if (dragging || holding) 1100f else 380f
        val damping = 2f * sqrt(stiffness) * if (dragging || holding) .86f else .72f
        repeat(steps) {
            selectionVelocity.left += ((selectionTarget.left - selectionBounds.left) * stiffness - selectionVelocity.left * damping) * dt
            selectionVelocity.top += ((selectionTarget.top - selectionBounds.top) * stiffness - selectionVelocity.top * damping) * dt
            selectionVelocity.right += ((selectionTarget.right - selectionBounds.right) * stiffness - selectionVelocity.right * damping) * dt
            selectionVelocity.bottom += ((selectionTarget.bottom - selectionBounds.bottom) * stiffness - selectionVelocity.bottom * damping) * dt
            selectionBounds.left += selectionVelocity.left * dt
            selectionBounds.top += selectionVelocity.top * dt
            selectionBounds.right += selectionVelocity.right * dt
            selectionBounds.bottom += selectionVelocity.bottom * dt
        }
        val targetPress = if (dragging || holding) 1f else 0f
        press += (targetPress - press) * (1f - exp(-elapsed * 22f))
        pulse *= exp(-elapsed * 13f)
        val settled = abs(selectionTarget.left - selectionBounds.left) < .15f * density &&
            abs(selectionTarget.right - selectionBounds.right) < .15f * density &&
            abs(selectionTarget.top - selectionBounds.top) < .15f * density &&
            abs(selectionTarget.bottom - selectionBounds.bottom) < .15f * density &&
            abs(selectionVelocity.left) + abs(selectionVelocity.right) +
            abs(selectionVelocity.top) + abs(selectionVelocity.bottom) < 5f * density
        if (settled) {
            selectionBounds.set(selectionTarget)
            selectionVelocity.setEmpty()
        }
        if (abs(press - targetPress) < .005f) press = targetPress
        if (pulse < .005f) pulse = 0f
        invalidate()
        if (!settled || press != targetPress || pulse > 0f) scheduleSpring()
        else lastAnimationTime = 0L
    }

    private fun updateDroplet() {
        val speed = abs((selectionVelocity.left + selectionVelocity.right) * .5f) / density
        liquid = maxOf(press, pulse, (speed / 1200f).coerceAtMost(.85f))
        if (selectionBounds.isEmpty) {
            dropletBounds.setEmpty()
            dropletPath.rewind()
            return
        }
        val stretch = (speed / 2000f).coerceAtMost(.22f)
        val growX = 3f * density * liquid + selectionBounds.width() * stretch * .25f
        val growY = 4.5f * density * liquid - 2f * density * stretch
        dropletBounds.set(selectionBounds)
        dropletBounds.inset(-growX, -growY)
        dropletPath.rewind()
        val radius = dropletBounds.height() * .5f
        dropletPath.addRoundRect(dropletBounds, radius, radius, Path.Direction.CW)
    }

    /** 保留子项原生点击和无障碍；确认横向拖动或长按后才接管手势。 */
    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (onItemSelected == null || childCount == 0 || getChildAt(0).width == 0) return super.dispatchTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                removeCallbacks(holdGesture)
                velocityTracker?.recycle()
                velocityTracker = VelocityTracker.obtain()
                downX = event.x
                downY = event.y
                lastTouchX = event.x
                lastTouchY = event.y
                touchDownTime = event.downTime
                dragging = false
                holding = false
                gestureClaimed = false
                gestureCancelled = false
                hoveredIndex = selectedIndex
                postDelayed(holdGesture, 150L)
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                removeCallbacks(holdGesture)
                gestureCancelled = true
                if (gestureClaimed) finishGesture(false)
            }
        }
        velocityTracker?.addMovement(event)
        if (event.actionMasked == MotionEvent.ACTION_MOVE && !gestureCancelled) {
            lastTouchX = event.x
            lastTouchY = event.y
            val dx = abs(event.x - downX)
            val dy = abs(event.y - downY)
            if (!gestureClaimed && dx > touchSlop && dx > dy) {
                dragging = true
                claimGesture()
                performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            } else if (!gestureClaimed && dy > touchSlop) {
                removeCallbacks(holdGesture)
                gestureCancelled = true
            }
            if (gestureClaimed) {
                if (dx > touchSlop && dx > dy) dragging = true
                moveDroplet(event.x)
            }
        }
        val claimed = gestureClaimed
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
            removeCallbacks(holdGesture)
            if (claimed && !gestureCancelled) {
                if (event.actionMasked == MotionEvent.ACTION_UP) moveDroplet(event.x)
                finishGesture(event.actionMasked == MotionEvent.ACTION_UP)
            }
            gestureClaimed = false
            gestureCancelled = false
            touchDownTime = 0L
            velocityTracker?.recycle()
            velocityTracker = null
        }
        return if (claimed) true else super.dispatchTouchEvent(event)
    }

    private fun claimGesture() {
        removeCallbacks(holdGesture)
        if (!gestureClaimed) {
            gestureClaimed = true
            cancelChildTouch()
            parent?.requestDisallowInterceptTouchEvent(true)
        }
    }

    private fun cancelChildTouch() {
        if (touchDownTime == 0L) return
        val cancel = MotionEvent.obtain(touchDownTime, SystemClock.uptimeMillis(),
            MotionEvent.ACTION_CANCEL, lastTouchX, lastTouchY, 0)
        super.dispatchTouchEvent(cancel)
        cancel.recycle()
    }

    private fun moveDroplet(x: Float) {
        val first = itemBounds(0)
        val last = itemBounds(childCount - 1)
        val center = when {
            x < first.centerX() -> first.centerX() - ((first.centerX() - x) * .28f).coerceAtMost(10f * density)
            x > last.centerX() -> last.centerX() + ((x - last.centerX()) * .28f).coerceAtMost(10f * density)
            else -> x
        }
        val index = nearestItem(center)
        val item = itemBounds(index)
        selectionTarget.set(center - item.width() / 2f, item.top, center + item.width() / 2f, item.bottom)
        if (hoveredIndex != index) {
            hoveredIndex = index
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        }
        scheduleSpring()
    }

    private fun nearestItem(x: Float): Int {
        var nearest = 0
        var distance = Float.MAX_VALUE
        for (index in 0 until childCount) {
            val child = getChildAt(index)
            val delta = abs(x - (child.left + child.right) / 2f)
            if (delta < distance) {
                nearest = index
                distance = delta
            }
        }
        return nearest
    }

    private fun finishGesture(commit: Boolean) {
        velocityTracker?.computeCurrentVelocity(1000, 2400f * density)
        val velocity = if (dragging) velocityTracker?.xVelocity ?: 0f else 0f
        val projection = (velocity * .065f).coerceIn(-24f * density, 24f * density)
        val target = if (commit) nearestItem(selectionTarget.centerX() + projection) else selectedIndex
        dragging = false
        holding = false
        parent?.requestDisallowInterceptTouchEvent(false)
        if (target in 0 until childCount) {
            selectionTarget.set(itemBounds(target))
            if (commit) {
                selectionVelocity.left = velocity * .28f
                selectionVelocity.right = velocity * .28f
            }
        }
        scheduleSpring()
        if (commit && target in 0 until childCount) {
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            if (target != selectedIndex) onItemSelected?.invoke(target)
        }
    }

    private fun disableOptics(error: RuntimeException) {
        Log.w("PortraitGlass", "液态玻璃硬件效果不可用，回退软件模糊", error)
        optics?.release()
        optics = null
        if (drawingVisible) postInvalidateOnAnimation()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        glassBounds.set(density / 2f, density / 2f, w - density / 2f, h - density / 2f)
        innerRimBounds.set(glassBounds)
        innerRimBounds.inset(density, density)
        sheenBounds.set(-w * .15f, -h * .9f, w * 1.05f, h * .65f)
        // 轻微放大后方色块，配合弧面高光形成玻璃透镜的观感。
        backdropBounds.set(-blurPadding - w * .015f, -blurPadding - h * .025f,
            w + blurPadding + w * .015f, h + blurPadding + h * .025f)
        glassPath.rewind()
        glassPath.addRoundRect(glassBounds, h / 2f, h / 2f, Path.Direction.CW)
        updateGlassPaint(w, h)
    }

    private fun updateGlassPaint(w: Int, h: Int) {
        paletteRevision = PortraitStyle.revision
        val dark = this.dark
        val activeColor = if (dark) Color.rgb(151, 201, 110) else Color.rgb(43, 96, 28)
        val idleColor = if (darkOverride == true) Color.rgb(224, 227, 220) else PortraitStyle.text
        val activeChannels = intArrayOf(Color.red(activeColor), Color.green(activeColor), Color.blue(activeColor))
        val idleChannels = intArrayOf(Color.red(idleColor), Color.green(idleColor), Color.blue(idleColor))
        val tint = ColorMatrix()
        // 只将中性字色映射为绿色，保留黑白描影和透明度，避免局部着色把描影也染绿。
        for (channel in 0..2) {
            val scale = if (dark) activeChannels[channel] / idleChannels[channel].toFloat()
                else (255 - activeChannels[channel]) / (255 - idleChannels[channel]).toFloat()
            tint.array[channel * 6] = scale
            tint.array[channel * 5 + 4] = if (dark) 0f else activeChannels[channel] - scale * idleChannels[channel]
        }
        activeTabPaint.colorFilter = ColorMatrixColorFilter(tint)
        tintPaint.shader = LinearGradient(0f, 0f, 0f, h.toFloat(),
            if (dark) intArrayOf(Color.argb(178, 38, 40, 44), Color.argb(155, 28, 31, 35),
                Color.argb(176, 24, 29, 35), Color.argb(190, 35, 41, 47))
            else intArrayOf(Color.argb(120, 255, 255, 255), Color.argb(96, 236, 243, 247),
                Color.argb(110, 198, 214, 226), Color.argb(128, 224, 234, 242)),
            floatArrayOf(0f, .26f, .72f, 1f), Shader.TileMode.CLAMP)
        sheenPaint.shader = LinearGradient(0f, 0f, 0f, h * .65f,
            Color.argb(if (dark) 25 else 100, 255, 255, 255), Color.TRANSPARENT, Shader.TileMode.CLAMP)
        rimPaint.shader = LinearGradient(0f, 0f, w.toFloat(), h.toFloat(),
            if (dark) intArrayOf(Color.argb(96, 174, 187, 199), Color.argb(44, 122, 140, 155), Color.argb(96, 107, 125, 143))
            else intArrayOf(Color.argb(82, 119, 139, 155), Color.argb(44, 139, 161, 178), Color.argb(108, 104, 126, 145)),
            floatArrayOf(0f, .35f, 1f), Shader.TileMode.CLAMP)
        innerRimPaint.shader = LinearGradient(0f, 0f, 0f, h.toFloat(),
            if (dark) intArrayOf(Color.argb(75, 230, 237, 243), Color.argb(12, 255, 255, 255), Color.argb(35, 195, 209, 220))
            else intArrayOf(Color.argb(230, 255, 255, 255), Color.argb(55, 255, 255, 255), Color.argb(130, 255, 255, 255)),
            floatArrayOf(0f, .5f, 1f), Shader.TileMode.CLAMP)
        // 选中底板保持中性玻璃，绿色仅用于选中项的图标与文字。
        selectionPaint.shader = LinearGradient(0f, 0f, 0f, h.toFloat(),
            if (dark) intArrayOf(Color.argb(35, 204, 212, 221), Color.argb(28, 191, 201, 211), Color.argb(42, 177, 190, 203))
            else intArrayOf(Color.argb(34, 97, 102, 109), Color.argb(40, 117, 122, 129), Color.argb(46, 139, 144, 151)),
            floatArrayOf(0f, .5f, 1f), Shader.TileMode.CLAMP)
        selectionRimPaint.shader = LinearGradient(0f, 0f, 0f, h.toFloat(),
            if (dark) intArrayOf(Color.argb(50, 255, 255, 255), Color.argb(8, 255, 255, 255), Color.argb(22, 0, 0, 0))
            else intArrayOf(Color.argb(95, 255, 255, 255), Color.argb(10, 255, 255, 255), Color.argb(12, 0, 0, 0)),
            floatArrayOf(0f, .5f, 1f), Shader.TileMode.CLAMP)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (paletteRevision != PortraitStyle.revision) updateGlassPaint(width, height)
        updateDroplet()
        val shellSave = canvas.save()
        canvas.clipPath(glassPath)
        // 先画原有的轻薄玻璃底板，硬件图层临时丢失时也不会整条变透明。
        blurred?.let { canvas.drawBitmap(it, null, backdropBounds, backdropPaint) }
        canvas.drawRoundRect(glassBounds, height / 2f, height / 2f, tintPaint)
        canvas.drawOval(sheenBounds, sheenPaint)
        val hardwareShell = try {
            optics?.drawShell(canvas, dark) == true
        } catch (error: RuntimeException) {
            disableOptics(error)
            false
        }
        if (!hardwareShell && optics != null && canvas.isHardwareAccelerated) {
            // 静态页面也主动补一帧，让下一次预绘制重建失效图层。
            postInvalidateOnAnimation()
        }
        val innerRadius = innerRimBounds.height() / 2f
        canvas.drawRoundRect(innerRimBounds, innerRadius, innerRadius, innerRimPaint)
        canvas.drawRoundRect(glassBounds, height / 2f, height / 2f, rimPaint)
        canvas.restoreToCount(shellSave)
        if (!dropletBounds.isEmpty) {
            val hardwareDroplet = try {
                optics?.drawDroplet(canvas, dropletBounds, liquid, dark) == true
            } catch (error: RuntimeException) {
                disableOptics(error)
                false
            }
            val radius = dropletBounds.height() / 2f
            // 水滴升起后淡出静态选中底板，避免灰色填充盖住放大和折射细节。
            selectionPaint.alpha = if (hardwareDroplet) ((1f - .9f * liquid) * 255f).roundToInt() else 255
            canvas.drawRoundRect(dropletBounds, radius, radius, selectionPaint)
            canvas.drawRoundRect(dropletBounds, radius, radius, selectionRimPaint)
        }
    }

    override fun dispatchDraw(canvas: Canvas) {
        // 只对图标和文字做局部着色，不把它们放入背景采样或折射着色器。
        super.dispatchDraw(canvas)
        if (!dropletBounds.isEmpty) {
            val clip = canvas.save()
            canvas.clipPath(dropletPath)
            val layer = canvas.saveLayer(0f, 0f, width.toFloat(), height.toFloat(), activeTabPaint)
            super.dispatchDraw(canvas)
            canvas.restoreToCount(layer)
            canvas.restoreToCount(clip)
        }
    }

    override fun drawChild(canvas: Canvas, child: View, drawingTime: Long): Boolean {
        val distance = abs((child.left + child.right) / 2f - dropletBounds.centerX())
        val proximity = (1f - distance / child.width.coerceAtLeast(1)).coerceIn(0f, 1f)
        val scale = 1f + .07f * proximity * liquid
        val save = canvas.save()
        canvas.translate(0f, -density * proximity * liquid)
        canvas.scale(scale, scale, (child.left + child.right) / 2f, (child.top + child.bottom) / 2f)
        val result = super.drawChild(canvas, child, drawingTime)
        canvas.restoreToCount(save)
        return result
    }

    private fun updateBackdrop() {
        val bitmapWidth = ceil((width + 2f * blurPadding) / sampleSize).toInt()
        val bitmapHeight = ceil((height + 2f * blurPadding) / sampleSize).toInt()
        if (captured?.width != bitmapWidth || captured?.height != bitmapHeight) {
            captured = Bitmap.createBitmap(bitmapWidth, bitmapHeight, Bitmap.Config.ARGB_8888)
            captureCanvas = Canvas(captured!!)
            pixels = IntArray(bitmapWidth * bitmapHeight)
            previousPixels = IntArray(pixels.size)
            scratch = IntArray(pixels.size)
        }
        if (blurred?.width != bitmapWidth || blurred?.height != bitmapHeight) {
            blurred = Bitmap.createBitmap(bitmapWidth, bitmapHeight, Bitmap.Config.ARGB_8888)
            displayedPixels = IntArray(bitmapWidth * bitmapHeight)
            hasBackdrop = false
            backdropSettling = false
        }
        content.getLocationInWindow(sourceLocation)
        getLocationInWindow(navLocation)
        val canvas = captureCanvas!!
        canvas.drawColor(if (darkOverride == true) Color.BLACK else PortraitStyle.background)
        val save = canvas.save()
        canvas.scale(1f / sampleSize, 1f / sampleSize)
        canvas.translate((sourceLocation[0] - navLocation[0]) + blurPadding,
            (sourceLocation[1] - navLocation[1]) + blurPadding)
        // content 与导航是同级视图，不会把导航自身、文字或高光再次采样进去。
        content.draw(canvas)
        canvas.restoreToCount(save)
        // scratch 暂存原始采样，pixels 始终保留最近一次模糊后的目标色。
        captured!!.getPixels(scratch, 0, bitmapWidth, 0, 0, bitmapWidth, bitmapHeight)
        val changed = !scratch.contentEquals(previousPixels)
        if (changed) {
            scratch.copyInto(previousPixels)
            scratch.copyInto(pixels)
            blur(bitmapWidth, bitmapHeight)
        }
        if (!changed && !backdropSettling && hasBackdrop) return
        val now = SystemClock.uptimeMillis()
        if (!hasBackdrop) {
            pixels.copyInto(displayedPixels)
            hasBackdrop = true
        } else {
            // 按真实帧间隔追随目标色，约 56ms 的响应时间吸收海报进入时的突变。
            val elapsed = (now - lastBackdropFrameTime).coerceIn(1L, 32L)
            val amount = ((1.0 - exp(-elapsed / 56.0)) * 256).roundToInt().coerceIn(1, 256)
            backdropSettling = false
            for (index in pixels.indices) {
                val current = displayedPixels[index]
                val target = pixels[index]
                if (current == target) continue
                val blended = Color.rgb(
                    blendChannel(Color.red(current), Color.red(target), amount),
                    blendChannel(Color.green(current), Color.green(target), amount),
                    blendChannel(Color.blue(current), Color.blue(target), amount),
                )
                displayedPixels[index] = blended
                if (blended != target) backdropSettling = true
            }
        }
        lastBackdropFrameTime = now
        blurred!!.setPixels(displayedPixels, 0, bitmapWidth, 0, 0, bitmapWidth, bitmapHeight)
        // 收敛后停止主动刷新；滚动中的新采样直接更新目标，不反复重启动画。
        invalidate()
        if (backdropSettling) postInvalidateOnAnimation()
    }

    private fun blendChannel(current: Int, target: Int, amount: Int): Int {
        val difference = target - current
        if (difference == 0) return current
        // 向目标至少前进一步，避免整数舍入让最后几个色阶持续刷新。
        val step = (abs(difference) * amount + 255) / 256
        return current + if (difference > 0) step else -step
    }

    /** 小尺寸取样做三轮可分离均值模糊，兼容本项目支持的 Android 版本。 */
    private fun blur(w: Int, h: Int) {
        val radius = 2
        val divisor = radius * 2 + 1
        repeat(3) {
            for (y in 0 until h) {
                val row = y * w
                var red = 0
                var green = 0
                var blue = 0
                for (offset in -radius..radius) {
                    val color = pixels[row + offset.coerceIn(0, w - 1)]
                    red += Color.red(color); green += Color.green(color); blue += Color.blue(color)
                }
                for (x in 0 until w) {
                    scratch[row + x] = Color.rgb(red / divisor, green / divisor, blue / divisor)
                    val removed = pixels[row + (x - radius).coerceIn(0, w - 1)]
                    val added = pixels[row + (x + radius + 1).coerceIn(0, w - 1)]
                    red += Color.red(added) - Color.red(removed)
                    green += Color.green(added) - Color.green(removed)
                    blue += Color.blue(added) - Color.blue(removed)
                }
            }
            for (x in 0 until w) {
                var red = 0
                var green = 0
                var blue = 0
                for (offset in -radius..radius) {
                    val color = scratch[offset.coerceIn(0, h - 1) * w + x]
                    red += Color.red(color); green += Color.green(color); blue += Color.blue(color)
                }
                for (y in 0 until h) {
                    pixels[y * w + x] = Color.rgb(red / divisor, green / divisor, blue / divisor)
                    val removed = scratch[(y - radius).coerceIn(0, h - 1) * w + x]
                    val added = scratch[(y + radius + 1).coerceIn(0, h - 1) * w + x]
                    red += Color.red(added) - Color.red(removed)
                    green += Color.green(added) - Color.green(removed)
                    blue += Color.blue(added) - Color.blue(removed)
                }
            }
        }
    }
}
