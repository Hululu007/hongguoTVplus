// SPDX-License-Identifier: GPL-3.0-only
package com.huluwa.nativeapp

import android.content.Context
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.preload.DefaultPreloadManager
import androidx.media3.exoplayer.source.preload.TargetPreloadStatusControl
import androidx.media3.exoplayer.upstream.DefaultAllocator
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.hongguotv.core.ContentRepository
import com.hongguotv.core.Detail
import com.hongguotv.core.RemoteVideo
import com.hongguotv.core.RequestScope
import com.hongguotv.core.Series
import java.io.Closeable
import java.util.concurrent.Executors
import java.util.concurrent.Future

/** 后续作品提前取址、缓冲；竖屏刷剧另用一个静音播放器预渲染首帧，切页直接接管。 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class TvHomePlayback(
    private val context: Context,
    private val repository: () -> ContentRepository,
    private val quality: () -> Int,
    private val speed: () -> Float,
    private val autoNext: () -> Boolean,
    private val progress: (String) -> WatchProgress?,
    private val status: (State) -> Unit,
    private val onPreviewAspectRatio: (Float?) -> Unit,
    private val screenOn: (Boolean) -> Unit,
    /** 换剧预取候选：当前焦点之后的（剧、首集提示、集数），由首页 feed 提供。 */
    private val upcoming: () -> List<Triple<Series,String?,Int>> = { emptyList() },
    /** 刷剧找回已看首集时重播该集，电视端保留既有的完播续集策略。 */
    private val advanceCompleted: Boolean = true,
    /** 竖屏刷剧启用备用解码器与固定纹理视图，切页直接交换播放器归属。 */
    private val preRenderEnabled: Boolean = false,
    /** 备用播放器创建、出首帧和释放时，由页面同步固定的渲染容器。 */
    private val renderViewsChanged: () -> Unit = {},
    /** 仅前台实际播放产生检查点；第二个参数表示暂停、换剧、离页或完播。 */
    private val onCheckpoint: (WatchProgress, Boolean) -> Unit = { _, _ -> },
) : Closeable {
    data class State(val seriesId: String, val label: String, val showCover: Boolean, val playing: Boolean, val failed: Boolean = false,
        val episodeIndex: Int = 0, val episodeCount: Int = 0, val ended: Boolean = false, val buffering: Boolean = false,
        val userPaused: Boolean = false)
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { action -> Thread(action, "tv-home-playback") }
    private var task: Future<*>? = null
    private var scope: RequestScope? = null
    private var generation = 0
    private var closed = false
    private var active = false
    private var scrolling = false
    private var userPaused = false
    private var series: Series? = null
    /** 随心看下发的首集 ID；命中后无需再请求整套详情。 */
    private var trialEpisodeId: String? = null
    private var trialEpisodeCount = 0
    private var detail: Detail? = null
    private var episodeIndex = 0
    private var episodeId = ""
    private var video: RemoteVideo? = null
    /** 未入池的旧流等媒体源替换后再关闭，避免播放器还在读取时提前释放。 */
    private val retiringVideos = ArrayList<RemoteVideo>()
    private var player: ExoPlayer? = null
    private var firstFrame = false
    private var failed = false
    private var ended = false
    private var pendingStart: Runnable? = null
    private var pendingEpisode: Pair<Int, Long>? = null
    /** 首页会话保留的位置；刷剧可通过检查点回调同步当前账号。 */
    private val previewProgress = linkedMapOf<String, WatchProgress>()
    private fun rememberedProgress(id: String) = previewProgress[id] ?: progress(id)
    private var currentState: State? = null
    /** 换剧预取池：prepare 完成的下一部剧（流 + 详情），按右命中即零网络切换。 */
    private class Prepared(val remote: RemoteVideo, val data: Detail, val episodeId: String) {
        var mediaItem: MediaItem? = null
        var source: MediaSource? = null
        var slot = 0
        /** 入池时刻：超过 90 秒视为陈旧，直接淘汰（对齐参考项目口径）。 */
        val savedAt = android.os.SystemClock.elapsedRealtime()
    }
    private val pool = LinkedHashMap<String, Prepared>()
    private class WarmPlayback(val data: Prepared, val player: ExoPlayer, val view: PlayerView,
        var rendered: Boolean = false, val startedAt: Long = android.os.SystemClock.elapsedRealtime())
    private var standby: WarmPlayback? = null
    private var warmTimeout: Runnable? = null
    private var warmRetryAt = 0L
    private var decoderFallbackUsed = false
    private var renderSeriesId = ""
    private var renderFrame = false
    @Volatile private var foregroundMediaId = ""
    @Volatile private var backgroundLoadingAllowed = false
    private var prefetchTask: Future<*>? = null
    private var prefetchScope: RequestScope? = null
    private var prefetchTarget: String? = null
    private val attempted = mutableSetOf<String>()
    private val prefetchFailures = mutableMapOf<String, Int>()
    /** 剧内下一集预取：autoNext 开启且当前集剩余不多时提前备好，播完零等待连播。 */
    private var nextEpisode: RemoteVideo? = null
    private var nextEpisodeKey = ""
    private var nextEpisodeAttempts = 0
    private var nextEpisodeRetryAt = 0L
    /** 刚离开的剧：池保留窗口「前一部 + 后三部」的前一半。 */
    private var lastSeriesId: String? = null
    /** 当前剧首帧时刻：缓冲充足后递进准备后三部。 */
    private var firstFrameAt = 0L
    /** MediaPeriod 级预载器：池内作品提前解析与缓冲，最近候选另交备用播放器解码。 */
    private var preloadManager: DefaultPreloadManager? = null
    private var sharedPlayerBuilder: DefaultPreloadManager.Builder? = null
    private var preloadThrottled = false
    private var preloadBufferReady = false
    private var slotCounter = 0
    private var currentSlot = 0
    private var startedAt = 0L
    private var frameFrom = ""
    /** 本次换剧选中时刻：与首帧相减得到「按右到出画」全链路耗时。 */
    private var selectedAt = 0L
    /** 当前挂载中的媒体项：换剧替换后注销旧注册，避免预载器持有已关闭的流。 */
    private var activeItem: MediaItem? = null
    /** 当前实际挂载的媒体源：当前流回池时随行，回切复用同一份预载注册。 */
    private var mountedSource: MediaSource? = null
    private var surface = createSurface()
    val view: View get() = surface

    internal data class RenderView(val seriesId: String, val view: PlayerView, val rendered: Boolean, val current: Boolean)

    /** 两个视图保持挂在同一渲染层，翻页仅移动外层容器，接管时不重建输出窗口。 */
    fun renderViews(): List<RenderView> = buildList {
        if (player != null && renderSeriesId.isNotBlank()) add(RenderView(renderSeriesId, surface, renderFrame, true))
        standby?.let { add(RenderView(it.data.data.series.id, it.view, it.rendered, false)) }
    }

    fun hasRenderedFrame(id: String): Boolean =
        (renderSeriesId == id && renderFrame) || standby?.let { it.data.data.series.id == id && it.rendered } == true

    private fun createSurface(): PlayerView = (if (preRenderEnabled)
        LayoutInflater.from(context).inflate(R.layout.phone_feed_player, null, false) as PlayerView
        else PlayerView(context)).apply {
        useController = false; isFocusable = false; isFocusableInTouchMode = false
        descendantFocusability = android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS
        setBackgroundColor(Color.BLACK)
        setKeepContentOnPlayerReset(true)
        setShutterBackgroundColor(Color.BLACK)
        setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER)
        resizeMode = if (preRenderEnabled) AspectRatioFrameLayout.RESIZE_MODE_ZOOM else AspectRatioFrameLayout.RESIZE_MODE_FIT
    }
    private val checkpointTick = object : Runnable {
        override fun run() {
            if (closed || !active) return
            if (player?.isPlaying == true) checkpoint()
            main.postDelayed(this, 5_000)
        }
    }
    /** 剧级预取心跳：轮询驱动递进预取，缓冲、加载中自然让路。 */
    private val prefetchTick = object : Runnable {
        override fun run() {
            if (closed || !active) return
            ensureUpcoming()
            main.postDelayed(this, 250)
        }
    }

    fun select(next: Series, episodeId: String? = null, episodeCount: Int = 0) {
        if (closed || series?.id == next.id && trialEpisodeId == episodeId) return
        selectedAt = android.os.SystemClock.elapsedRealtime()
        checkpoint(sync = true)
        lastSeriesId = series?.id
        stashCurrent()
        dropNextEpisode()
        cancelLoad()
        clearStream(keepPlayer = preRenderEnabled)
        // 正在预取目标剧时不打断，等它完成直接转正接管（快速按右不重复取址）。
        val inFlight = prefetchTask != null && prefetchTarget == next.id
        if (!inFlight) cancelPrefetchTask()
        series = next; trialEpisodeId = episodeId?.takeIf { it.matches(Regex("[0-9]{1,30}")) }
        trialEpisodeCount = episodeCount.coerceAtLeast(0)
        detail = null; episodeIndex = 0; this.episodeId = ""
        firstFrame = false; failed = false; userPaused = false; ended = false; decoderFallbackUsed = false
        pendingEpisode = null
        publish("正在准备剧集…")
        trimPool()
        if (active) startSelected()
    }

    /** 换剧时当前流转入池：未失败、仍在第一集、地址未临期才保留，按左回切秒接（对齐参考 retain）。 */
    private fun stashCurrent() {
        val data = detail ?: return
        val id = episodeId.takeIf { it.isNotBlank() } ?: return
        val remote = video ?: return
        val sid = series?.id ?: return
        if (failed || episodeIndex != 0) return
        val expires = remote.info.expiresAt
        if (expires > 0 && expires <= System.currentTimeMillis() + 60_000) return
        remote.setPlaybackActive(false)
        remote.pauseReadAhead(cancelReads = !preRenderEnabled)
        video = null // 所有权移入池，clearStream 不再关闭它
        val hit = Prepared(remote, data, id)
        hit.mediaItem = activeItem // 挂载中的预载注册随流转池，回切时直接复用
        hit.source = mountedSource
        hit.slot = currentSlot
        activeItem = null
        mountedSource = null
        pool.remove(sid)?.let(::releasePrepared)
        pool[sid] = hit
    }

    /** 换剧取池：无进度直接用；有进度则须池内正是未看完的那一集，命中后带位置续播；其余走正常加载。 */
    private fun takePooledFor(next: Series): Prepared? {
        val remembered = rememberedProgress(next.id) ?: return takePooled(next.id)
        if (remembered.completed && advanceCompleted) return null
        val hit = takePooled(next.id) ?: return null
        if (hit.episodeId != remembered.episodeId) { releasePrepared(hit); return null }
        return hit
    }

    private fun dropNextEpisode() {
        nextEpisode?.close(); nextEpisode = null
        nextEpisodeKey = ""; nextEpisodeAttempts = 0; nextEpisodeRetryAt = 0L
    }

    /** 清空频道时停止声音，并丢弃属于旧频道或旧账号的预取结果。 */
    fun clearSelection() {
        if (closed) return
        checkpoint(sync = true); cancelLoad(); cancelPrefetchTask(); dropNextEpisode()
        clearStream()
        surface.setKeepContentOnPlayerReset(false)
        series = null; trialEpisodeId = null; trialEpisodeCount = 0; detail = null; episodeId = ""; pendingEpisode = null
        firstFrame = false; failed = false; ended = false; currentState = null
        lastSeriesId = null; scrolling = false
        releaseStandby()
        pool.values.forEach(::releasePrepared); pool.clear()
        attempted.clear(); prefetchFailures.clear(); previewProgress.clear()
    }

    /** 滑动只暂停出声，保留前台准备任务、媒体缓冲和相邻作品的预取。 */
    fun setScrolling(next: Boolean) {
        if (closed || scrolling == next) return
        scrolling = next
        if (next) {
            checkpoint()
            player?.pause(); video?.setPlaybackActive(false)
            screenOn(false)
        } else if (active) startSelected()
    }

    /** 首次选中、翻页停稳和返回页面共用接管入口，恢复时也必须先检查预取池。 */
    private fun startSelected() {
        if (closed || !active || userPaused || failed || ended) return
        val selected = series ?: return
        val current = video
        val p = player
        if (current != null && p != null) {
            val expires = current.info.expiresAt
            if (expires > 0 && expires <= System.currentTimeMillis() + 60_000) {
                checkpoint(); clearStream(keepPlayer = preRenderEnabled); firstFrame = false
                schedule()
            } else {
                current.setPlaybackActive(!scrolling)
                p.playWhenReady = !scrolling
            }
            return
        }
        if (task != null || pendingStart != null) return
        val hit = takePooledFor(selected)
        when {
            hit != null -> attachPrepared(hit)
            prefetchTask != null && prefetchTarget == selected.id -> Unit
            else -> schedule()
        }
    }

    fun setActive(next: Boolean) {
        if (closed || active == next) return
        active = next
        main.removeCallbacks(checkpointTick)
        main.removeCallbacks(prefetchTick)
        if (!next) {
            backgroundLoadingAllowed = false
            releaseStandby()
            checkpoint(sync = true)
            cancelLoad(); cancelPrefetchTask()
            player?.pause(); video?.setPlaybackActive(false)
            screenOn(false)
        } else {
            startSelected()
            main.postDelayed(checkpointTick, 5_000)
            main.postDelayed(prefetchTick, 150)
        }
    }

    fun toggle() {
        if (closed || series == null) return
        if (failed) {
            if (episodeId.isNotBlank()) repository().invalidatePlayback(episodeId)
            clearStream(); firstFrame = false
            failed = false; userPaused = false; ended = false
            if (active) schedule(0)
            return
        }
        if (ended) {
            ended = false; userPaused = false
            pendingEpisode = (if (episodeIndex + 1 < (detail?.episodes?.size ?: 0)) episodeIndex + 1 else 0) to 0L
            if (active) schedule(0)
            return
        }
        userPaused = !userPaused
        if (userPaused) {
            checkpoint(sync = true); cancelLoad(); player?.pause(); video?.setPlaybackActive(false)
            publish("播放已暂停 · 确定继续")
        } else if (active) {
            startSelected()
            publish(episodeLabel())
        }
    }

    fun pauseForActions() {
        if (closed) return
        userPaused = true
        checkpoint(sync = true); cancelLoad(); player?.pause(); video?.setPlaybackActive(false)
        publish("播放已暂停 · 确定继续")
    }

    /** 点击卡片时移交试播流和当前位置，详情数据一律由全量接口重新获取。 */
    internal class TrialHandoff(val episodeId: String, val video: RemoteVideo, val qualityNumber: Int, val capturedAt: Long, val position: Long)

    /** 对齐参考项目 currentPlayback：仅正在实际播放（未失败/未暂停/未播完/有进度）时才移交流，
     *  供点击进详情后把已备好的流预置给播放页，详情与分集仍走全量请求。 */
    fun currentPlayback(id: String): TrialHandoff? {
        val p = player ?: return null
        if (closed || failed || userPaused || ended || !firstFrame) return null
        if (p.playbackState == Player.STATE_BUFFERING) return null
        if (p.currentPosition <= 0) return null
        if (episodeId.isBlank() || detail?.series?.id != id) return null
        val current = video ?: return null
        return TrialHandoff(episodeId, current, quality(), android.os.SystemClock.elapsedRealtime(), p.currentPosition)
    }

    /** 手机刷剧进入完整播放器时读取当前位置，暂停和播完状态也保留。 */
    fun currentProgress(id: String): WatchProgress? {
        val data = detail ?: return null
        val current = player ?: return previewProgress[id]
        if (data.series.id != id || episodeId.isBlank() || failed) return null
        val duration = current.duration.coerceAtLeast(0)
        val position = if (ended && duration > 0) duration else current.currentPosition.coerceAtLeast(0)
        return WatchProgress(data.series, episodeId, episodeIndex, position, duration, ended, System.currentTimeMillis())
    }

    /** 手机离开刷剧画面时交还解码器，试播位置留在本次会话中。 */
    fun releaseDecoder() {
        if (closed) return
        setActive(false)
        // 页面离开时精确保留当前位置，首秒内进入详情也能从原处恢复。
        checkpoint(force = true, sync = true)
        releaseStandby()
        dropNextEpisode()
        clearStream()
        for (prepared in pool.values) releasePrepared(prepared)
        pool.clear()
        attempted.clear(); prefetchFailures.clear()
        surface.setKeepContentOnPlayerReset(false)
        surface.player = null
        preloadManager?.release(); preloadManager = null; sharedPlayerBuilder = null
        preloadThrottled = false; preloadBufferReady = false
        player?.release(); player = null
        // 旧纹理随页面移除已失效，恢复时使用新的输出视图重新接收首帧。
        surface = createSurface()
        firstFrame = false
        publish(if (ended) "本集已播完" else "播放已暂停")
    }

    private fun schedule(delay: Long = if (preRenderEnabled) 0 else 60) {
        cancelLoad()
        if (closed || !active || userPaused || series == null) return
        publish("正在准备剧集…")
        pendingStart = Runnable { pendingStart = null; load() }.also { main.postDelayed(it, delay) }
    }

    private fun load() {
        val selected = series ?: return
        if (closed || !active || userPaused) return
        val token = generation
        val request = RequestScope(30_000)
        scope = request
        val cached = detail
        val remembered = rememberedProgress(selected.id)
        val explicit = pendingEpisode
        val maxQuality = quality()
        task = worker.submit {
            var prepared: RemoteVideo? = null
            try {
                val result = request.run {
                    val data = cached ?: trialEpisodeId?.let { first ->
                        Detail(selected.copy(badge = if (trialEpisodeCount > 0) "共 $trialEpisodeCount 集" else selected.badge), listOf(first))
                    } ?: repository().seriesDetail(selected.id)
                    if (data.episodes.isEmpty()) throw java.io.IOException("暂无可播放剧集")
                    val savedIndex = remembered?.let { data.episodes.indexOf(it.episodeId) } ?: -1
                    val index = explicit?.first?.coerceIn(0, data.episodes.lastIndex)
                        ?: if (savedIndex >= 0) (savedIndex + if (remembered?.completed == true && advanceCompleted) 1 else 0).coerceAtMost(data.episodes.lastIndex) else 0
                    val position = explicit?.second ?: if (savedIndex == index && remembered?.completed != true) remembered?.position ?: 0L else 0L
                    val id = data.episodes[index]
                    val activeRepo = repository()
                    val first = activeRepo.stream(id, maxQuality, playback = true)
                    val fresh = if (first.expiresAt > 0 && first.expiresAt <= System.currentTimeMillis() + 60_000)
                        activeRepo.stream(id, maxQuality, refreshModel = true, playback = true) else first
                    val info = fresh.copy(idHint = id, qualityNumber = maxQuality)
                    val remote = RemoteVideo(activeRepo.http, info, chunkBytes = 256 * 1024, aheadBytes = 2 * 1024 * 1024L)
                    prepared = remote
                    remote.setPlaybackActive(false)
                    remote.prepare(32 * 1024)
                    Triple(data, index, position.coerceAtLeast(0))
                }
                val remote = checkNotNull(prepared)
                main.post {
                    if (closed || generation != token || request.isCancelled || !active || userPaused) remote.close()
                    else {
                        task = null; scope = null; pendingEpisode = null
                        detail = result.first; episodeIndex = result.second; episodeId = result.first.episodes[result.second]
                        try { prepare(remote, result.third) }
                        catch (problem: Exception) { remote.close(); showFailure("播放器初始化", problem) }
                    }
                }
            } catch (problem: Exception) {
                prepared?.close()
                main.post {
                    if (!closed && generation == token && !request.isCancelled) {
                        task = null; scope = null; showFailure("取址与媒体准备", problem)
                    }
                }
            }
        }
    }

    /** 当前剧首帧稳定后递进准备后面的剧：0.15 秒一部、1.2 秒两部、2.5 秒三部；缓冲或加载中让路。 */
    private fun ensureUpcoming() {
        if (closed || !active) return
        val bufferReady = preloadAllowed()
        backgroundLoadingAllowed = bufferReady
        if (bufferReady && !scrolling && firstFrame && !failed) ensureWarmDecoder()
        if (preloadBufferReady != bufferReady) {
            preloadBufferReady = bufferReady
            preloadManager?.invalidate()
        }
        if (prefetchTask != null || failed || !firstFrame || video == null) return
        if (task != null || pendingStart != null) return
        val p = player ?: return
        if (p.playbackState == Player.STATE_BUFFERING || userPaused) return
        if (!ended && p.totalBufferedDuration < 3_000) return
        val now = android.os.SystemClock.elapsedRealtime()
        // 剧内连播优先：autoNext 开启且当前集剩余不多时先备下一集（参考项目同款优先级）。
        val data = detail
        if (autoNext() && data != null && episodeIndex < data.episodes.lastIndex &&
            nextEpisode == null && nextEpisodeAttempts < 2 && now >= nextEpisodeRetryAt
        ) {
            val duration = p.duration
            if (duration > 0 && duration - p.currentPosition <= 8_000) {
                prefetchNextEpisode(data.episodes[episodeIndex + 1])
                return
            }
        }
        if (now - firstFrameAt < 150) return
        trimPool()
        val depth = when {
            now - firstFrameAt >= 2500 -> 3
            now - firstFrameAt >= 1200 -> 2
            else -> 1
        }
        val target = upcoming().take(depth)
            .firstOrNull { it.first.id !in pool && it.first.id !in attempted && (!advanceCompleted || !hasResume(it.first.id)) }
            ?: return
        val (next, hintEpisode, hintCount) = target
        val remembered = rememberedProgress(next.id)
        attempted += next.id
        prefetchTarget = next.id
        android.util.Log.i("HongguoTV", "Home preload start series=${next.id} hint=${hintEpisode != null}")
        val request = RequestScope(12_000)
        prefetchScope = request
        val maxQuality = quality()
        prefetchTask = worker.submit {
            var prepared: RemoteVideo? = null
            try {
                val result = request.run {
                    val data = hintEpisode?.let { first ->
                        Detail(next.copy(badge = if (hintCount > 0) "共 $hintCount 集" else next.badge), listOf(first))
                    } ?: repository().seriesDetail(next.id)
                    if (data.episodes.isEmpty()) throw java.io.IOException("暂无可播放剧集")
                    val savedIndex = data.episodes.indexOf(remembered?.episodeId).coerceAtLeast(0)
                    val id = data.episodes[savedIndex]
                    val info = repository().stream(id, maxQuality, prefetch = true)
                        .copy(idHint = id, qualityNumber = maxQuality)
                    val remote = RemoteVideo(repository().http, info, chunkBytes = 256 * 1024, aheadBytes = 2 * 1024 * 1024L)
                    prepared = remote
                    remote.setPlaybackActive(false)
                    remote.prepare(32 * 1024)
                    Prepared(remote, data, id)
                }
                main.post { onPrefetchDone(next, request, result) }
            } catch (_: Exception) {
                prepared?.close()
                if (!request.isCancelled) main.post { onPrefetchDone(next, request, null) }
            }
        }
    }

    /** 剧内下一集预取：轻量口径（索引 + 首块，不持续预读），播完接管零等待。 */
    private fun prefetchNextEpisode(episode: String) {
        val key = "${series?.id}:$episodeIndex"
        nextEpisodeKey = key
        nextEpisodeAttempts++
        nextEpisodeRetryAt = android.os.SystemClock.elapsedRealtime() + 20_000
        val request = RequestScope(8_000)
        prefetchScope = request
        prefetchTarget = "episode:$episode"
        val maxQuality = quality()
        android.util.Log.i("HongguoTV", "Home next-episode preload start episode=$episode")
        prefetchTask = worker.submit {
            var prepared: RemoteVideo? = null
            try {
                request.run {
                    val info = repository().stream(episode, maxQuality, prefetch = true)
                        .copy(idHint = episode, qualityNumber = maxQuality)
                    val remote = RemoteVideo(repository().http, info, chunkBytes = 256 * 1024, aheadBytes = 2 * 1024 * 1024L)
                    prepared = remote
                    remote.setPlaybackActive(false)
                    remote.preload()
                }
                val captured = prepared
                main.post {
                    if (closed || prefetchScope !== request || request.isCancelled) {
                        captured?.close()
                        return@post
                    }
                    prefetchTask = null; prefetchScope = null; prefetchTarget = null
                    when {
                        nextEpisodeKey == key -> {
                            nextEpisode?.close()
                            nextEpisode = captured
                        }
                        else -> captured?.close()
                    }
                    android.util.Log.i("HongguoTV", "Home next-episode preload finished ok=${captured != null}")
                }
            } catch (_: Exception) {
                prepared?.close()
                if (!request.isCancelled) main.post {
                    if (closed || prefetchScope !== request || request.isCancelled) return@post
                    prefetchTask = null; prefetchScope = null; prefetchTarget = null
                    android.util.Log.i("HongguoTV", "Home next-episode preload failed")
                }
            }
        }
    }

    /** 预取收尾：select 正在等这部剧就转正接管，否则入池备按右换剧。 */
    private fun onPrefetchDone(next: Series, request: RequestScope, result: Prepared?) {
        // 取消不保证已投递的主线程回调消失，旧结果不能清掉新任务或重新污染频道缓存。
        if (closed || prefetchScope !== request || request.isCancelled) {
            result?.remote?.close()
            return
        }
        prefetchTask = null; prefetchScope = null; prefetchTarget = null
        if (result == null) {
            val failures = (prefetchFailures[next.id] ?: 0) + 1
            prefetchFailures[next.id] = failures
            android.util.Log.i("HongguoTV", "Home preload failed series=${next.id} failures=$failures")
            // 失败一次 15 秒后允许再试，连续两次放弃
            if (failures < 2) main.postDelayed({ if (!closed) attempted.remove(next.id) }, 15_000)
            // select 正在等这次预取（转正等待）却失败：立即回退正常取址，不能停在占位文案上
            if (series?.id == next.id && active && !userPaused && episodeId.isBlank() &&
                task == null && pendingStart == null
            ) schedule(0)
            return
        }
        if (series?.id == next.id && active && !userPaused && !failed &&
            episodeId.isBlank() && task == null && pendingStart == null
        ) attachPrepared(result)
        else {
            pool.remove(next.id)?.let(::releasePrepared)
            pool[next.id] = result
            registerPreloaded(result)
            trimPool()
        }
        android.util.Log.i("HongguoTV", "Home preload finished series=${next.id} ok=${result != null}")
    }

    /** 优先预渲染滑动方向上最近的一部；全局最多保留当前与备用两个解码器。 */
    private fun ensureWarmDecoder() {
        if (!preRenderEnabled || android.os.SystemClock.elapsedRealtime() < warmRetryAt) return
        val next = upcoming().firstOrNull()?.first?.id ?: return
        val hit = pool[next] ?: return
        if (standby?.data === hit || hit.mediaItem == null) return
        val expires = hit.remote.info.expiresAt
        if (hit.remote.info.qualityNumber != quality() ||
            expires > 0 && expires <= System.currentTimeMillis() + 60_000) {
            pool.remove(next)
            releasePrepared(hit)
            attempted.remove(next)
            return
        }
        releaseStandby()
        var decoder: ExoPlayer? = null
        try {
            val output = createSurface()
            val p = createPlayer(handleAudioFocus = false)
            decoder = p
            val warmed = WarmPlayback(hit, p, output)
            standby = warmed
            output.player = p
            p.volume = 0f
            p.playWhenReady = false
            p.setPlaybackSpeed(speed())
            val item = checkNotNull(hit.mediaItem)
            val source = preloadManager?.getMediaSource(item) ?: checkNotNull(hit.source)
            hit.source = source
            val resume = rememberedProgress(next)?.takeIf { !it.completed && it.episodeId == hit.episodeId }?.position ?: 0L
            p.setMediaSource(source, resume)
            p.prepare()
            // 页面先把真实 TextureView 挂在当前画面下方，收到首帧后才移到相邻页的位置。
            renderViewsChanged()
            warmTimeout = Runnable {
                if (standby === warmed && !warmed.rendered) {
                    warmRetryAt = android.os.SystemClock.elapsedRealtime() + 30_000
                    releaseStandby()
                }
            }.also { main.postDelayed(it, 6_000) }
        } catch (_: Exception) {
            if (standby?.player === decoder) releaseStandby() else decoder?.release()
            warmRetryAt = android.os.SystemClock.elapsedRealtime() + 60_000
        }
    }

    /** 只释放备用解码器，媒体源和已缓存的数据继续留在预取池。 */
    private fun releaseStandby() {
        warmTimeout?.let(main::removeCallbacks); warmTimeout = null
        val warmed = standby ?: return
        standby = null
        warmed.view.player = null
        warmed.player.release()
        renderViewsChanged()
    }

    /** 命中备用播放器后只交接归属、音频焦点和播放状态，不重新设置媒体源或 prepare。 */
    private fun promoteStandby(warmed: WarmPlayback) {
        warmTimeout?.let(main::removeCallbacks); warmTimeout = null
        val oldPlayer = player
        val oldView = surface
        val oldData = pool[renderSeriesId]
        val oldFrame = renderFrame
        standby = null
        oldPlayer?.pause()
        oldPlayer?.volume = 0f
        oldPlayer?.setAudioAttributes(audioAttributes(), false)
        val hit = warmed.data
        detail = hit.data
        episodeIndex = hit.data.episodes.indexOf(hit.episodeId).coerceAtLeast(0)
        episodeId = hit.episodeId
        pendingEpisode = null
        foregroundMediaId = episodeId
        backgroundLoadingAllowed = false
        player = warmed.player; surface = warmed.view; video = hit.remote
        activeItem = hit.mediaItem; mountedSource = hit.source; currentSlot = hit.slot
        renderSeriesId = hit.data.series.id
        renderFrame = warmed.rendered
        firstFrame = warmed.rendered; failed = false; ended = false
        frameFrom = "decoder"
        startedAt = warmed.startedAt
        firstFrameAt = android.os.SystemClock.elapsedRealtime()
        val resume = rememberedProgress(renderSeriesId)
        val position = resume?.takeIf { !it.completed && it.episodeId == episodeId }?.position ?: 0L
        if (warmed.player.playbackState == Player.STATE_ENDED ||
            kotlin.math.abs(warmed.player.currentPosition - position) > 500) {
            firstFrame = false; renderFrame = false
            warmed.player.seekTo(position)
        }
        if (oldPlayer != null && oldData != null) {
            // 刚离开的播放器先保留供回滑接管；下一部媒体就绪后再腾出这个备用位置。
            standby = WarmPlayback(oldData, oldPlayer, oldView, oldFrame)
        } else {
            oldView.player = null
            oldPlayer?.release()
        }
        retiringVideos.forEach { it.close() }; retiringVideos.clear()
        preloadManager?.setCurrentPlayingIndex(currentSlot)
        hit.remote.setPlaybackActive(active && !scrolling)
        warmed.player.setAudioAttributes(audioAttributes(), true)
        warmed.player.volume = 1f
        warmed.player.setPlaybackSpeed(speed())
        warmed.player.playWhenReady = active && !userPaused && !scrolling
        onPreviewAspectRatio(null)
        updatePreviewAspectRatio(warmed.player.videoSize)
        android.util.Log.i("HongguoTV", "Home decoder-handover series=$renderSeriesId rendered=$firstFrame totalMs=${firstFrameAt - selectedAt}")
        publish(episodeLabel())
        renderViewsChanged()
    }

    private fun updateWarmAspectRatio(output: PlayerView, size: VideoSize) {
        if (size.width <= 0 || size.height <= 0) return
        val ratio = size.width * size.pixelWidthHeightRatio / size.height
        val landscape = ratio.isFinite() && ratio > 1f
        output.resizeMode = if (landscape) AspectRatioFrameLayout.RESIZE_MODE_FIT else AspectRatioFrameLayout.RESIZE_MODE_ZOOM
        output.translationY = if (landscape) -30f * context.resources.displayMetrics.density else 0f
    }

    /** 后台解析选轨并缓冲媒体：最近一部三秒，更远的候选和刚离开的作品一秒。 */
    private fun registerPreloaded(hit: Prepared) {
        val manager = preloadManager ?: return
        val item = MediaItem.Builder().setMediaId(hit.episodeId)
            .setUri("hongguotv://home/${hit.episodeId}").setMimeType(MimeTypes.VIDEO_MP4).build()
        val source = Mp4MediaSources.factory { VideoDataSource(hit.remote) }.createMediaSource(item)
        hit.mediaItem = item; hit.source = source
        hit.slot = ++slotCounter
        manager.add(source, hit.slot)
        manager.invalidate()
    }

    /** 池内条目淘汰时同步注销预载注册，释放预载器资源。 */
    private fun releasePrepared(hit: Prepared) {
        if (standby?.data === hit) releaseStandby()
        hit.mediaItem?.let { preloadManager?.remove(it) }
        hit.mediaItem = null; hit.source = null
        hit.remote.close()
    }

    /** 挂载预取好的流：详情与集号就位后直接起播，零网络请求；回池流带观看位置续播。 */
    private fun attachPrepared(hit: Prepared) {
        val warmed = standby?.takeIf { it.data === hit }
        if (warmed != null) {
            promoteStandby(warmed)
            return
        }
        detail = hit.data
        episodeIndex = hit.data.episodes.indexOf(hit.episodeId).coerceAtLeast(0)
        episodeId = hit.episodeId
        pendingEpisode = null
        val resume = rememberedProgress(hit.data.series.id)
            ?.takeIf { !it.completed && it.episodeId == hit.episodeId }?.position ?: 0L
        try { prepare(hit.remote, resume, hit) }
        catch (problem: Exception) { hit.remote.close(); showFailure("预加载媒体接管", problem) }
    }

    /** 取出预取好的剧；地址临近过期（60 秒口径，同恢复播放）则弃用走正常取址。 */
    private fun takePooled(id: String): Prepared? {
        val hit = pool.remove(id) ?: return null
        val expires = hit.remote.info.expiresAt
        if (hit.remote.info.qualityNumber != quality() ||
            expires > 0 && expires <= System.currentTimeMillis() + 60_000) { releasePrepared(hit); return null }
        return hit
    }

    /** 有观看记录的剧换过去会续播或跳到下一集，position=0 的第一集预取用不上，跳过。 */
    private fun hasResume(id: String) =
        rememberedProgress(id)?.let { it.completed || it.episodeIndex > 0 || it.position > 0 } == true

    /** 保留刚离开的作品和滑动方向上的三部候选，入池超过九十秒时淘汰。 */
    private fun trimPool() {
        val now = android.os.SystemClock.elapsedRealtime()
        val allowed = buildSet {
            series?.id?.let(::add)
            lastSeriesId?.let(::add)
            upcoming().forEach { add(it.first.id) }
        }
        val stale = pool.entries.filter { it.key !in allowed || now - it.value.savedAt > 90_000 }
        stale.forEach {
            pool.remove(it.key)
            releasePrepared(it.value)
            if ((prefetchFailures[it.key] ?: 0) < 2) attempted.remove(it.key)
        }
        attempted.retainAll(allowed)
        prefetchFailures.keys.retainAll(allowed)
    }

    /** 取消进行中的剧级预取；因让路或换目标被打断的剧允许稍后重试。 */
    private fun cancelPrefetchTask() {
        prefetchTarget?.let { attempted.remove(it) }
        prefetchTarget = null
        prefetchScope?.cancel(); prefetchScope = null
        prefetchTask?.cancel(true); prefetchTask = null
    }

    /** 挂载一路流：正常加载或预取池命中统一走这里。预载过的源解析与缓冲早已就绪，prepare 近乎瞬时。 */
    private fun prepare(remote: RemoteVideo, position: Long, preloaded: Prepared? = null) {
        val previous = video
        video = remote; firstFrame = false; failed = false; ended = false
        foregroundMediaId = episodeId
        backgroundLoadingAllowed = false
        renderSeriesId = series?.id.orEmpty(); renderFrame = false
        frameFrom = if (preloaded != null) "pool" else "load"
        onPreviewAspectRatio(null)
        val p = player ?: createPlayer().also { player = it; surface.player = it }
        surface.setKeepContentOnPlayerReset(true)
        p.setPlaybackSpeed(speed())
        val item = preloaded?.mediaItem ?: MediaItem.Builder().setMediaId(episodeId)
            .setUri("hongguotv://home/$episodeId").setMimeType(MimeTypes.VIDEO_MP4).build()
        val manager = preloadManager
        var source: MediaSource? = null
        if (preloaded != null && preloaded.source != null) {
            currentSlot = preloaded.slot
            source = preloaded.source
        } else if (manager != null) {
            slotCounter += 1; currentSlot = slotCounter
            source = Mp4MediaSources.factory { VideoDataSource(remote) }.createMediaSource(item)
            manager.add(source, currentSlot)
        } else {
            slotCounter += 1; currentSlot = slotCounter
            source = Mp4MediaSources.factory { VideoDataSource(remote) }.createMediaSource(item)
        }
        manager?.setCurrentPlayingIndex(currentSlot)
        startedAt = android.os.SystemClock.elapsedRealtime()
        remote.setPlaybackActive(active && !scrolling)
        previous?.setPlaybackActive(false)
        previous?.pauseReadAhead(cancelReads = true)
        // 不 stop 播放器：直接替换媒体源，KeepContent 保留上一帧，画面无黑场过渡。
        val ready: MediaSource = manager?.getMediaSource(item)
            ?: source
            ?: Mp4MediaSources.factory { VideoDataSource(remote) }.createMediaSource(item)
        p.setMediaSource(ready, position)
        p.prepare(); p.playWhenReady = active && !userPaused && !scrolling
        previous?.close()
        retiringVideos.forEach { it.close() }; retiringVideos.clear()
        mountedSource = ready
        val stale = activeItem
        activeItem = item
        if (stale != null && stale != item) manager?.remove(stale)
        publish("${episodeLabel()} · 正在加载…")
        renderViewsChanged()
    }

    /** 当前剧缓冲充足才允许预载深度推进；缓冲中先让路（与网络层预取同一节流口径）。 */
    private fun preloadAllowed() =
        active && video != null && firstFrame && !failed && !userPaused && !preloadThrottled &&
            player?.let { (it.isPlaying || scrolling) && it.totalBufferedDuration >= 3000 } == true

    private fun suspendPreload() {
        if (!preloadThrottled) { preloadThrottled = true; preloadManager?.invalidate() }
    }

    private fun resumePreload() {
        if (preloadThrottled) { preloadThrottled = false; preloadManager?.invalidate() }
    }

    private fun audioAttributes(): AudioAttributes = AudioAttributes.Builder()
        .setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build()

    private fun createLoadControl(): LoadControl {
        // 继承完整实现：Kotlin 接口委托不会转发 Java 默认方法，不能用于 Media3 的生命周期。
        return object : DefaultLoadControl(
            DefaultAllocator(true, C.DEFAULT_BUFFER_SEGMENT_SIZE),
            2_500, 10_000, 500, 1_000, 6 * 1024 * 1024, true, 0, false,
        ) {
            override fun shouldContinueLoading(parameters: LoadControl.Parameters): Boolean {
                val loading = super.shouldContinueLoading(parameters)
                if (!preRenderEnabled) return loading
                val timeline = parameters.timeline
                val id = if (timeline.isEmpty) "" else timeline.getWindow(0, Timeline.Window()).mediaItem.mediaId
                // 播放线程只读取快照；主视频缓冲不足时备用停止继续下载，最多准备三秒媒体。
                return loading && (id == foregroundMediaId ||
                    backgroundLoadingAllowed && parameters.bufferedDurationUs < 3_000_000L)
            }
        }
    }

    private fun createPlayer(handleAudioFocus: Boolean = true): ExoPlayer {
        // 播放器与 MediaPeriod 预载器配套构建（共享 loader），池内的流由预载器提前准备到可播状态。
        val builder = sharedPlayerBuilder ?: DefaultPreloadManager.Builder(
            context,
            TargetPreloadStatusControl<Int, DefaultPreloadManager.PreloadStatus> { index ->
                // 保持在制进度不丢弃；不允许时统一退到「轨道已选」。
                if (!preloadAllowed() || index == currentSlot)
                    DefaultPreloadManager.PreloadStatus.TRACKS_SELECTED
                else {
                    // 注册编号只负责唯一性；预载深度按真实相邻作品判断，回滑后仍然有效。
                    val id = pool.values.firstOrNull { it.slot == index }?.data?.series?.id
                    when {
                        id != null && id == upcoming().firstOrNull()?.first?.id -> DefaultPreloadManager.PreloadStatus.specifiedRangeLoaded(3000L)
                        id != null && id == lastSeriesId -> DefaultPreloadManager.PreloadStatus.specifiedRangeLoaded(1000L)
                        id != null && upcoming().any { it.first.id == id } -> DefaultPreloadManager.PreloadStatus.specifiedRangeLoaded(1000L)
                        else -> null
                    }
                }
            },
        )
            .setRenderersFactory(PlaybackRenderersFactory(context))
            // 高码率片源可能先达到字节上限；电视端优先生成最短播放时长，减少起播后的缓冲等待。
            .setLoadControl(createLoadControl())
            .also {
                sharedPlayerBuilder = it
                preloadManager = it.build()
            }
        return builder.buildExoPlayer().apply {
            setAudioAttributes(audioAttributes(), handleAudioFocus)
            setHandleAudioBecomingNoisy(true)
            addListener(object : Player.Listener {
                private fun owns() = !closed && this@TvHomePlayback.player === this@apply &&
                    video != null && currentMediaItem?.mediaId == episodeId
                private fun warming() = standby?.takeIf { it.player === this@apply }
                override fun onVideoSizeChanged(videoSize: VideoSize) {
                    if (owns()) updatePreviewAspectRatio(videoSize)
                    else warming()?.let { updateWarmAspectRatio(it.view, videoSize) }
                }
                override fun onRenderedFirstFrame() {
                    if (!owns()) {
                        warming()?.let {
                            it.rendered = true
                            updateWarmAspectRatio(it.view, videoSize)
                            warmTimeout?.let(main::removeCallbacks); warmTimeout = null
                            android.util.Log.i("HongguoTV", "Home pre-render series=${it.data.data.series.id} elapsedMs=${android.os.SystemClock.elapsedRealtime() - it.startedAt}")
                            renderViewsChanged()
                        }
                        return
                    }
                    // 换集后的尺寸可能与上一集相同，首帧时也同步一次当前比例。
                    updatePreviewAspectRatio(videoSize)
                    firstFrame = true; renderFrame = true
                    firstFrameAt = android.os.SystemClock.elapsedRealtime()
                    if (active) {
                        main.removeCallbacks(prefetchTick)
                        main.postDelayed(prefetchTick, 150)
                    }
                    android.util.Log.i("HongguoTV", "Home first-frame elapsedMs=${firstFrameAt - startedAt} totalMs=${firstFrameAt - selectedAt} from=$frameFrom")
                    publish(if (userPaused) "播放已暂停 · 确定继续" else episodeLabel())
                    renderViewsChanged()
                }
                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (!owns()) return
                    when (playbackState) {
                        Player.STATE_BUFFERING -> {
                            backgroundLoadingAllowed = false
                            cancelPrefetchTask(); suspendPreload(); publish("${episodeLabel()} · 正在缓冲…")
                        }
                        Player.STATE_READY -> {
                            publish(if (userPaused) "播放已暂停 · 确定继续" else episodeLabel())
                        }
                        Player.STATE_ENDED -> finishEpisode()
                    }
                }
                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    if (!owns()) return
                    if (isPlaying) resumePreload()
                    screenOn(active && isPlaying)
                    if (firstFrame && !ended && !failed) publish(when {
                        userPaused -> "播放已暂停 · 确定继续"
                        playbackState == Player.STATE_BUFFERING -> "${episodeLabel()} · 正在缓冲…"
                        else -> episodeLabel()
                    })
                }
                override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                    if (owns() && !playWhenReady && active &&
                        (reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS || reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY)) {
                        userPaused = true; checkpoint(sync = true); video?.setPlaybackActive(false)
                        publish("播放已暂停 · 确定继续")
                    }
                }
                override fun onPlayerError(error: PlaybackException) {
                    if (owns()) {
                        if (error.errorCode in 4000..4999 && standby != null && !decoderFallbackUsed) {
                            decoderFallbackUsed = true
                            warmRetryAt = android.os.SystemClock.elapsedRealtime() + 60_000
                            releaseStandby()
                            this@apply.prepare(); playWhenReady = active && !userPaused && !scrolling
                        } else showFailure("媒体播放", error)
                    } else if (warming() != null) {
                        warmRetryAt = android.os.SystemClock.elapsedRealtime() + 60_000
                        android.util.Log.i("HongguoTV", "Home pre-render fallback code=${error.errorCode}")
                        releaseStandby()
                    }
                }
            })
        }
    }

    private fun updatePreviewAspectRatio(size: VideoSize) {
        if (size.width <= 0 || size.height <= 0) return
        val aspectRatio = size.width * size.pixelWidthHeightRatio / size.height
        onPreviewAspectRatio(aspectRatio.takeIf { it.isFinite() && it > 1f })
    }

    private fun finishEpisode() {
        checkpoint(completed = true)
        val data = detail ?: return
        ended = true
        if (active && !userPaused && autoNext() && episodeIndex < data.episodes.lastIndex) {
            val key = "${series?.id}:$episodeIndex"
            val warmed = nextEpisode?.takeIf { nextEpisodeKey == key }
            if (warmed != null) {
                // 预热好的下一集直接接管：零取址零等待连播。
                nextEpisode = null
                val nextIndex = episodeIndex + 1
                val nextId = data.episodes[nextIndex]
                clearStream()
                episodeIndex = nextIndex; episodeId = nextId
                firstFrame = false; ended = false; failed = false
                pendingEpisode = null
                android.util.Log.i("HongguoTV", "Home next-episode handover episode=$nextId")
                try { prepare(warmed, 0L) }
                catch (problem: Exception) { warmed.close(); showFailure("下一集接管", problem) }
            } else {
                pendingEpisode = episodeIndex + 1 to 0L
                clearStream(); firstFrame = false; ended = false
                schedule(0)
            }
        } else publish(if (episodeIndex == data.episodes.lastIndex) "本剧已播完 · 左右换剧" else "本集已播完 · 确定播放下一集")
    }

    private fun episodeLabel() = "第 ${episodeIndex + 1} 集 / 共 ${detail?.episodes?.size ?: 1} 集"
    private fun publish(label: String) {
        val id = series?.id ?: return
        val next = State(id, label, !firstFrame || failed, active && !scrolling && player?.isPlaying == true, failed,
            episodeIndex, detail?.episodes?.size ?: 0, ended, player?.playbackState == Player.STATE_BUFFERING, userPaused = userPaused)
        if (next != currentState) { currentState = next; status(next) }
    }

    private fun checkpoint(completed: Boolean = ended, force: Boolean = false, sync: Boolean = false) {
        val data = detail ?: return
        val p = player ?: return
        if (!firstFrame || episodeId.isBlank() || p.currentMediaItem?.mediaId != episodeId || failed) return
        val duration = p.duration.coerceAtLeast(0)
        val position = if (completed && duration > 0) duration else p.currentPosition.coerceAtLeast(0)
        if (position < 1_000 && !completed && !force) return
        pendingEpisode = episodeIndex to position
        previewProgress.remove(data.series.id)
        val saved = WatchProgress(data.series, episodeId, episodeIndex, position, duration, completed, System.currentTimeMillis())
        previewProgress[data.series.id] = saved
        if (previewProgress.size > 40) previewProgress.remove(previewProgress.keys.first())
        onCheckpoint(saved, sync || completed)
    }

    private fun showFailure(stage: String, problem: Throwable) {
        val cause = generateSequence(problem) { it.cause }.take(6).last()
        val reason = cause.message.orEmpty().replace(Regex("https?://[^\\s]+"), "<视频地址>").take(300)
        val code = (problem as? PlaybackException)?.errorCode?.toString() ?: "无"
        RuntimeLog.add("首页播放失败：阶段=$stage，剧=${series?.id}，集=$episodeId，错误码=$code，" +
            "异常=${problem.javaClass.simpleName}，原因=${cause.javaClass.simpleName}: $reason")
        checkpoint()
        cancelPrefetchTask()
        failed = true
        player?.pause(); video?.setPlaybackActive(false); screenOn(false)
        publish("首页播放暂不可用 · 确定重试")
    }
    private fun cancelLoad() {
        generation++
        pendingStart?.let(main::removeCallbacks); pendingStart = null
        scope?.cancel(); scope = null
        task?.cancel(true); task = null
        (worker as? java.util.concurrent.ThreadPoolExecutor)?.purge()
    }
    private fun clearStream(keepPlayer: Boolean = false) {
        val previous = video
        video = null
        foregroundMediaId = ""; backgroundLoadingAllowed = false
        previous?.setPlaybackActive(false)
        previous?.pauseReadAhead(cancelReads = !keepPlayer)
        if (keepPlayer) {
            player?.pause()
            if (previous != null) retiringVideos.add(previous)
        } else {
            player?.stop(); player?.clearMediaItems()
            renderSeriesId = ""; renderFrame = false; foregroundMediaId = ""
            previous?.close()
            retiringVideos.forEach { it.close() }; retiringVideos.clear()
        }
        if (!keepPlayer) onPreviewAspectRatio(null)
        activeItem?.let { preloadManager?.remove(it) }
        activeItem = null
        mountedSource = null
        screenOn(false)
        renderViewsChanged()
    }
    override fun close() {
        if (closed) return
        checkpoint(sync = true); closed = true; active = false
        cancelLoad(); cancelPrefetchTask(); dropNextEpisode()
        main.removeCallbacks(checkpointTick); main.removeCallbacks(prefetchTick)
        releaseStandby()
        clearStream()
        pool.values.forEach(::releasePrepared); pool.clear(); previewProgress.clear()
        surface.setKeepContentOnPlayerReset(false); surface.player = null
        preloadManager?.release(); preloadManager = null; sharedPlayerBuilder = null
        player?.release(); player = null
        worker.shutdownNow()
    }
}
