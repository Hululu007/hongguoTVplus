// SPDX-License-Identifier: GPL-3.0-only
package com.huluwa.nativeapp

import android.graphics.Bitmap
import android.graphics.Color
import android.media.MediaDataSource
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.SystemClock
import android.util.LruCache
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.RequiresApi
import androidx.media3.datasource.DataSpec
import com.hongguotv.core.EpisodeDiskCache
import com.hongguotv.core.RemoteVideo
import com.hongguotv.core.RequestScope
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.roundToInt

/** 拖动时先显示距离目标最近的缓存帧，新的抽帧结果返回后继续刷新。 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class PlaybackSeekPreview(private val root: FrameLayout, private val main: Handler) {
    private data class Target(
        val position: Long,
        val disk: EpisodeDiskCache?,
        val allowServer: Boolean,
        val allowNetwork: Boolean,
    )
    private data class FrameRequest(val target: Target, val scope: RequestScope, val warming: Boolean) {
        val usesNetwork: Boolean get() = target.allowServer || target.allowNetwork
    }

    private val worker = Executors.newSingleThreadExecutor()
    private val frames = LruCache<Long, Bitmap>(16)
    private var video: RemoteVideo? = null
    private var target: Target? = null
    private var anchor: View? = null
    private var anchorRatio = 0f
    private var active: FrameRequest? = null
    private var attempted: Target? = null
    private var lastRequestAt: Long? = null
    private val warmedBuckets = mutableSetOf<Long>()
    private var closed = false
    private var scheduled = false
    private var shownFrame: Bitmap? = null
    private val extract = Runnable { scheduled = false; extractLatest() }
    private val context = root.context
    private val remoteThumbnail = RemoteSeekThumbnail(context.cacheDir)
    private var lastFailureLoggedAt = -5_000L
    private fun dp(value: Int) = (value * root.resources.displayMetrics.density).roundToInt()
    private val image = ImageView(context).apply { scaleType = ImageView.ScaleType.FIT_CENTER; visibility = View.GONE }
    private val label = TextView(context).apply {
        setTextColor(Color.WHITE); textSize = 13f; gravity = Gravity.CENTER; setSingleLine(true)
        setPadding(dp(8), dp(4), dp(8), dp(4))
    }
    private val card = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        background = TvStyle.shape(context, Color.argb(235, 16, 20, 28), radius = 8)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        addView(image, LinearLayout.LayoutParams(dp(144), dp(106)))
        addView(label, LinearLayout.LayoutParams(-1, -2))
        addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> placeCard() }
    }
    private val anchorLocation = IntArray(2)
    private val rootLocation = IntArray(2)

    fun show(anchor: View, ratio: Float, position: Long, text: String, source: RemoteVideo?,
             disk: EpisodeDiskCache?, allowServer: Boolean, allowNetwork: Boolean) {
        if (closed) return
        if (video !== source) reset()
        video = source
        this.anchor = anchor
        anchorRatio = ratio
        val next = Target(framePosition(position, source), disk, allowServer, allowNetwork)
        val changedPosition = target?.position != next.position
        target = next
        if (label.text != text) label.text = text
        if (card.parent !== root) root.addView(card, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.LEFT))
        if (changedPosition) refreshFrame(next.position) else placeCard()
        val request = active
        if (request?.warming == true && request.usesNetwork && abs(request.target.position - next.position) > 2_000L) {
            request.scope.cancel()
        }
        schedule()
    }

    /** 播放稳定后先缓存少量附近帧，让首次拖动也有可用图片。 */
    fun warm(source: RemoteVideo, position: Long, disk: EpisodeDiskCache?) {
        if (closed || target != null || active != null || scheduled || !supportsFrames(source)) return
        if (video !== source) reset()
        video = source
        val maxBuckets = if (source.isLocal) 6 else 3
        val framePosition = framePosition(position, source)
        if (warmedBuckets.size >= maxBuckets || frames.get(framePosition) != null || !warmedBuckets.add(position / 10_000L)) return
        val next = Target(framePosition, disk, allowServer = !source.isLocal, allowNetwork = false)
        startRequest(source, next, warming = true)
    }

    private fun framePosition(position: Long, source: RemoteVideo?): Long {
        val interval = if (source?.isLocal == true) 1_000L else 2_000L
        return position / interval * interval
    }

    private fun refreshFrame(position: Long) {
        val frame = frames.get(position) ?: frames.snapshot().keys
            .minByOrNull { abs(it - position) }?.let { frames.get(it) }
        displayFrame(frame)
    }

    private fun displayFrame(bitmap: Bitmap?) {
        if (shownFrame !== bitmap) {
            shownFrame = bitmap
            image.setImageBitmap(bitmap)
            image.visibility = if (bitmap == null) View.GONE else View.VISIBLE
        }
        placeCard()
    }

    private fun placeCard() {
        val bar = anchor ?: return
        if (!bar.isAttachedToWindow || root.width == 0 || bar.width == 0) return
        bar.getLocationInWindow(anchorLocation)
        root.getLocationInWindow(rootLocation)
        val center = anchorLocation[0] - rootLocation[0] + bar.width * anchorRatio
        card.translationX = (center - card.width / 2f).coerceIn(0f, (root.width - card.width).coerceAtLeast(0).toFloat())
        card.translationY = (anchorLocation[1] - rootLocation[1] - card.height - dp(6)).coerceAtLeast(0).toFloat()
    }

    private fun supportsFrames(source: RemoteVideo) = source.isLocal || Build.VERSION.SDK_INT >= 23

    private fun schedule() {
        val next = target ?: return
        val source = video ?: return
        if (closed || scheduled || active != null || next == attempted || frames.get(next.position) != null) return
        if (!supportsFrames(source)) return
        val interval = if (source.isLocal) 90L else 250L
        val elapsed = lastRequestAt?.let { SystemClock.uptimeMillis() - it } ?: interval
        scheduled = true
        // 从上次请求开始限速。持续拖动时，新位置直接替换待请求目标，计时照常推进。
        main.postDelayed(extract, (interval - elapsed).coerceAtLeast(0L))
    }

    private fun extractLatest() {
        val source = video ?: return
        val next = target ?: return
        if (closed || active != null || next == attempted || frames.get(next.position) != null) return
        attempted = next
        startRequest(source, next, warming = false)
    }

    private fun startRequest(source: RemoteVideo, next: Target, warming: Boolean) {
        val request = FrameRequest(next, RequestScope(timeoutMillis = if (warming) 1_800L else 5_500L), warming)
        active = request
        lastRequestAt = SystemClock.uptimeMillis()
        worker.execute {
            val result = runCatching { extractFrame(source, next, request.scope) }
            val frame = result.getOrNull()
            main.post {
                active = null
                if (!request.scope.isCancelled && !closed && video === source) {
                    if (frame != null) {
                        frames.put(next.position, frame)
                        target?.let { refreshFrame(it.position) }
                    } else if (!warming) {
                        val now = SystemClock.elapsedRealtime()
                        if (now - lastFailureLoggedAt >= 5_000L) {
                            lastFailureLoggedAt = now
                            val kind = if (source.isLocal) "离线" else "在线"
                            val reason = result.exceptionOrNull()?.javaClass?.simpleName ?: "无可用视频帧"
                            RuntimeLog.add("$kind 缩略图 ${next.position}ms · $reason")
                        }
                    }
                }
                schedule()
            }
        }
    }

    private fun extractFrame(source: RemoteVideo, target: Target, scope: RequestScope): Bitmap? {
        val timeUs = target.position * 1_000L
        if (Build.VERSION.SDK_INT >= 23 && !source.isLocal && target.allowServer && remoteThumbnail.available()) {
            val remote = runCatching {
                PreviewDataSource(source, target, scope).use { media -> remoteThumbnail.frame(timeUs, scope, media) }
            }.getOrNull()
            if (remote != null) return remote
            scope.ensureActive()
        }
        val retriever = MediaMetadataRetriever()
        try {
            val file = source.localFile
            when {
                file != null -> retriever.setDataSource(file.absolutePath)
                Build.VERSION.SDK_INT >= 23 -> retriever.setDataSource(PreviewDataSource(source, target, scope))
                else -> return null
            }
            val option = MediaMetadataRetriever.OPTION_CLOSEST_SYNC
            if (Build.VERSION.SDK_INT >= 27) {
                runCatching { retriever.getScaledFrameAtTime(timeUs, option, 256, 192) }.getOrNull()?.let { return it }
            }
            val frame = retriever.getFrameAtTime(timeUs, option) ?: return null
            val ratio = minOf(1f, 256f / frame.width, 192f / frame.height)
            if (ratio == 1f) return frame
            return Bitmap.createScaledBitmap(frame, (frame.width * ratio).roundToInt().coerceAtLeast(1),
                (frame.height * ratio).roundToInt().coerceAtLeast(1), true).also { if (it !== frame) frame.recycle() }
        } finally {
            retriever.release()
        }
    }

    /** 网络缓冲开始时取消正在读取的在线预览，下一次仍可尝试从缓存出图。 */
    fun pauseNetwork() {
        target = target?.copy(allowServer = false, allowNetwork = false)
        active?.takeIf { it.usesNetwork }?.scope?.cancel()
    }

    fun hide() {
        target = null; anchor = null; attempted = null
        active?.scope?.cancel()
        main.removeCallbacks(extract); scheduled = false
        root.removeView(card)
        displayFrame(null)
    }

    fun reset() {
        hide()
        video = null
        lastRequestAt = null
        warmedBuckets.clear()
        frames.evictAll()
    }

    fun close() {
        reset()
        closed = true
        worker.shutdownNow()
    }

    @RequiresApi(23)
    private class PreviewDataSource(video: RemoteVideo, target: Target, private val scope: RequestScope) : MediaDataSource() {
        private val size = video.total
        private val uri = Uri.parse("hongguotv://preview")
        private val source = VideoDataSource(video, disk = { target.disk },
            readVideo = video.previewReader(if (target.allowNetwork) 4 * 1024 * 1024 else 0))
        private var offset = -1L

        override fun getSize() = size

        @Synchronized override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int = scope.run {
            scope.ensureActive()
            if (size == 0) return@run 0
            if (position >= this.size) return@run -1
            if (position != this.offset) {
                source.close()
                source.open(DataSpec.Builder().setUri(uri).setPosition(position).build())
                this.offset = position
            }
            source.read(buffer, offset, size).also { if (it > 0) this.offset += it }
        }

        @Synchronized override fun close() { source.close(); offset = -1L }
    }
}
