// SPDX-License-Identifier: GPL-3.0-only
package com.huluwa.nativeapp

import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import androidx.recyclerview.widget.RecyclerView
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import androidx.viewpager2.widget.ViewPager2
import com.hongguotv.core.ContentRepository
import com.hongguotv.core.HomeFeedChannel
import com.hongguotv.core.Series
import java.io.Closeable

/** 竖屏首页的视频展示方式；上下切作品，完整播放器继续负责剧内切集。 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class PortraitImmersiveHome(
    private val activity: MainActivity,
    private val source: ContentRepository,
) : FrameLayout(activity), View.OnClickListener, Runnable, Closeable {
    private val scaffold = PortraitUi.scaffold(activity, "home", ::selectTab, immersive = true)
    private val stage = FrameLayout(activity)
    private val pager = ViewPager2(activity)
    private val adapter = FeedAdapter()
    private val pageChanges = PageChanges()
    private val header = PortraitUi.row(activity)
    private val channelTabs = ArrayList<FeedChannelTab>()
    private val information = PortraitUi.column(activity)
    private val status = PortraitUi.text(activity, "正在准备剧集…", 11f, Color.WHITE)
    private val title = PortraitUi.text(activity, "", 24f, Color.WHITE)
    private val metadata = PortraitUi.text(activity, "", 12f, Color.rgb(214, 222, 211))
    private val continueLabel = PortraitUi.text(activity, "继续观看", 14f, Color.WHITE)
    private val favoriteLabel = PortraitUi.text(activity, "收藏", 11f, Color.WHITE)
    private val favoriteIcon = ImageView(activity)
    private val favorite = PortraitUi.column(activity)
    private val paused = ImageView(activity)
    private val message = PortraitUi.text(activity, "正在加载推荐…", 14f, Color.WHITE)
    private val swipeHint = PortraitUi.text(activity, "⌃  上滑，发现下一部", 12f, Color.WHITE)
    private val progress = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal)
    private val hideHint = Runnable(::hideSwipeHint)
    private val playback = TvHomePlayback(activity, ::repository, ::quality, ::speed, ::autoNext,
        ::initialProgress, ::onPreviewState, ::onAspectRatio, ::setKeepScreenOn, ::upcoming, advanceCompleted = false)
    private var items: List<Series> = emptyList()
    private var historyPrefix: List<Series> = emptyList()
    private val viewedSeriesIds = LinkedHashSet<String>()
    private var pageDragged = false
    private var refreshPending = false
    private var activeChannel = activity.homeFeedChannelPhone
    private var headerRefreshing = false
    private var selectedId = ""
    private var previewState: TvHomePlayback.State? = null
    private var active = false
    private var closed = false

    init {
        setBackgroundColor(Color.BLACK)
        addView(scaffold.first, LayoutParams(-1, -1))
        scaffold.second.addView(stage, LinearLayout.LayoutParams(-1, -1))
        pager.orientation = ViewPager2.ORIENTATION_VERTICAL
        pager.offscreenPageLimit = 1
        pager.adapter = adapter
        pager.registerOnPageChangeCallback(pageChanges)
        recycler().itemAnimator = null
        stage.addView(pager, LayoutParams(-1, -1))
        addGradient(true)
        addGradient(false)
        buildHeader()
        buildInformation()
        buildFavorite()
        paused.setImageResource(R.drawable.ic_play_arrow)
        paused.setColorFilter(Color.WHITE)
        paused.setPadding(dp(17), dp(17), dp(17), dp(17))
        paused.background = PortraitStyle.shape(activity, Color.argb(110, 0, 0, 0), 36,
            Color.argb(55, 255, 255, 255))
        paused.contentDescription = "继续播放"
        paused.tag = "picture"
        paused.setOnClickListener(this)
        paused.visibility = View.GONE
        stage.addView(paused, LayoutParams(dp(72), dp(72), Gravity.CENTER))
        message.gravity = Gravity.CENTER
        message.setPadding(dp(24), dp(18), dp(24), dp(18))
        message.tag = "retry"
        message.isFocusable = true
        message.setOnClickListener(this)
        stage.addView(message, LayoutParams(-1, -2, Gravity.CENTER))
        swipeHint.gravity = Gravity.CENTER
        swipeHint.setPadding(dp(16), dp(10), dp(16), dp(10))
        swipeHint.background = PortraitStyle.shape(activity, Color.argb(135, 8, 19, 19), 22)
        swipeHint.visibility = View.GONE
        swipeHint.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        stage.addView(swipeHint, LayoutParams(-2, -2, Gravity.CENTER))
        PhoneInsets.listen(this, ::applyInsets)
    }

    private fun buildHeader() {
        header.setPadding(dp(12), dp(6), dp(8), 0)
        for (channel in listOf(HomeFeedChannel.COMIC, HomeFeedChannel.HUMAN, HomeFeedChannel.RECOMMEND)) {
            val tab = FeedChannelTab(channel)
            channelTabs.add(tab)
            header.addView(tab, LinearLayout.LayoutParams(0, dp(48), 1f))
        }
        header.addView(iconButton(R.drawable.ic_search, "搜索", "search"), LinearLayout.LayoutParams(dp(44), dp(44)))
        stage.addView(header, LayoutParams(-1, dp(60), Gravity.TOP))
        updateHeader(false)
    }

    private fun updateHeader(refreshing: Boolean) {
        headerRefreshing = refreshing
        for (tab in channelTabs) tab.update(tab.channel == activeChannel, refreshing && active && !closed)
    }

    private fun buildInformation() {
        information.setPadding(dp(16), 0, dp(16), 0)
        status.maxLines = 2
        status.setPadding(dp(10), dp(5), dp(10), dp(5))
        status.background = PortraitStyle.shape(activity, Color.argb(145, 5, 14, 13), 14,
            Color.argb(100, 100, 135, 108))
        val statusParams = LinearLayout.LayoutParams(-2, -2)
        statusParams.rightMargin = dp(56)
        information.addView(status, statusParams)
        title.setTypeface(null, Typeface.BOLD)
        title.maxLines = 2
        title.ellipsize = TextUtils.TruncateAt.END
        title.minimumHeight = dp(44)
        title.tag = "detail"
        title.contentDescription = "查看剧集详情"
        title.isFocusable = true
        title.setOnClickListener(this)
        val chevron = activity.getDrawable(R.drawable.ic_chevron_right)
        chevron?.setTint(Color.WHITE)
        chevron?.setBounds(0, 0, dp(16), dp(16))
        title.setCompoundDrawables(null, null, chevron, null)
        title.compoundDrawablePadding = dp(8)
        val titleParams = LinearLayout.LayoutParams(-2, -2)
        titleParams.topMargin = dp(8)
        titleParams.rightMargin = dp(56)
        information.addView(title, titleParams)
        metadata.maxLines = 1
        metadata.ellipsize = TextUtils.TruncateAt.END
        val metadataParams = LinearLayout.LayoutParams(-1, -2)
        metadataParams.topMargin = dp(3)
        metadataParams.rightMargin = dp(56)
        information.addView(metadata, metadataParams)
        val actions = PortraitUi.row(activity)
        val watch = PortraitUi.row(activity)
        watch.gravity = Gravity.CENTER
        watch.background = PortraitStyle.selectable(activity, Color.argb(40, 255, 255, 255), 12,
            Color.argb(65, 255, 255, 255))
        watch.tag = "watch"
        watch.isFocusable = true
        watch.setOnClickListener(this)
        val play = ImageView(activity)
        play.setImageResource(R.drawable.ic_play_arrow)
        play.setColorFilter(Color.WHITE)
        play.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        watch.addView(play, LinearLayout.LayoutParams(dp(20), dp(20)))
        continueLabel.setTypeface(null, Typeface.BOLD)
        continueLabel.maxLines = 1
        continueLabel.ellipsize = TextUtils.TruncateAt.END
        val labelParams = LinearLayout.LayoutParams(-2, -2)
        labelParams.leftMargin = dp(6)
        watch.addView(continueLabel, labelParams)
        actions.addView(watch, LinearLayout.LayoutParams(0, dp(44), 1f))
        val details = PortraitUi.text(activity, "详情  ›", 13f, Color.WHITE)
        details.gravity = Gravity.CENTER
        details.setTypeface(null, Typeface.BOLD)
        details.background = PortraitStyle.selectable(activity, Color.argb(145, 12, 21, 17), 12,
            Color.argb(65, 255, 255, 255))
        details.tag = "detail"
        details.isFocusable = true
        details.setOnClickListener(this)
        val detailParams = LinearLayout.LayoutParams(dp(80), dp(44))
        detailParams.leftMargin = dp(10)
        actions.addView(details, detailParams)
        val actionParams = LinearLayout.LayoutParams(-1, dp(44))
        actionParams.topMargin = dp(14)
        information.addView(actions, actionParams)
        progress.max = 1000
        progress.progressTintList = android.content.res.ColorStateList.valueOf(Color.WHITE)
        progress.progressBackgroundTintList = android.content.res.ColorStateList.valueOf(Color.argb(75, 255, 255, 255))
        progress.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        val progressParams = LinearLayout.LayoutParams(-1, dp(2))
        progressParams.topMargin = dp(8)
        information.addView(progress, progressParams)
        information.visibility = View.GONE
        stage.addView(information, LayoutParams(-1, -2, Gravity.BOTTOM))
    }

    private fun buildFavorite() {
        favorite.gravity = Gravity.CENTER
        favorite.setPadding(dp(5), dp(5), dp(5), dp(5))
        favorite.tag = "favorite"
        favorite.isFocusable = true
        favorite.setOnClickListener(this)
        favoriteIcon.setImageResource(R.drawable.ic_phone_star)
        favoriteIcon.setPadding(dp(11), dp(11), dp(11), dp(11))
        favoriteIcon.background = PortraitStyle.shape(activity, Color.argb(190, 12, 26, 24), 25)
        favoriteIcon.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        favorite.addView(favoriteIcon, LinearLayout.LayoutParams(dp(50), dp(50)))
        favoriteLabel.gravity = Gravity.CENTER
        val labelParams = LinearLayout.LayoutParams(-1, -2)
        labelParams.topMargin = dp(5)
        favorite.addView(favoriteLabel, labelParams)
        favorite.visibility = View.GONE
        stage.addView(favorite, LayoutParams(dp(60), -2, Gravity.BOTTOM or Gravity.RIGHT))
    }

    private fun addGradient(top: Boolean) {
        val colors = if (top) intArrayOf(Color.argb(185, 0, 0, 0), Color.TRANSPARENT)
            else intArrayOf(Color.TRANSPARENT, Color.argb(80, 0, 0, 0), Color.argb(245, 0, 0, 0))
        val view = View(activity)
        view.background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, colors)
        view.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        stage.addView(view, LayoutParams(-1, dp(if (top) 200 else 370), if (top) Gravity.TOP else Gravity.BOTTOM))
    }

    private fun iconButton(resource: Int, description: String, action: String): ImageView {
        val button = ImageView(activity)
        button.setImageResource(resource)
        button.setColorFilter(Color.WHITE)
        button.setPadding(dp(11), dp(11), dp(11), dp(11))
        button.contentDescription = description
        button.background = PortraitStyle.selectable(activity, Color.TRANSPARENT, 22)
        button.tag = action
        button.isFocusable = true
        button.setOnClickListener(this)
        return button
    }

    @Suppress("UNUSED_PARAMETER")
    private fun applyInsets(top: Int, bottom: Int, ime: Int) {
        val headerParams = header.layoutParams as LayoutParams
        headerParams.topMargin = top
        header.layoutParams = headerParams
        val infoParams = information.layoutParams as LayoutParams
        infoParams.bottomMargin = dp(82) + bottom
        information.layoutParams = infoParams
        val favoriteParams = favorite.layoutParams as LayoutParams
        favoriteParams.rightMargin = dp(10)
        favoriteParams.bottomMargin = dp(220) + bottom
        favorite.layoutParams = favoriteParams
    }

    fun update(loading: Boolean) {
        if (closed) return
        if (activeChannel != activity.homeFeedChannelPhone) resetFeed()
        if (!loading) refreshPending = false
        updateHeader(loading && activity.homeFeedRefreshingPhone)
        val anchor = items.getOrNull(pager.currentItem)?.id ?: selectedId
        val next = ArrayList<Series>()
        val seen = HashSet<String>()
        val hidden = activity.phoneLibrary.hidden()
        for (series in historyPrefix + activity.recommendationItemsPhone) {
            if (series.id !in hidden && seen.add(series.id)) next.add(series)
        }
        replaceItems(next, anchor)
        information.visibility = if (items.isEmpty()) View.GONE else View.VISIBLE
        favorite.visibility = information.visibility
        message.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
        message.text = when {
            loading -> "正在加载${activeChannel.label}…"
            activity.recommendationErrorPhone.isNotBlank() -> activity.recommendationErrorPhone
            else -> "暂时没有${activeChannel.label}内容，轻点重新加载"
        }
        message.isEnabled = !loading
        updateFavorite()
        if (items.isEmpty()) playback.clearSelection()
        else post(::selectCurrentPage)
    }

    /** 账号、模式或频道切换时丢弃本次刷剧会话。 */
    fun resetFeed() {
        if (closed) return
        activeChannel = activity.homeFeedChannelPhone
        historyPrefix = emptyList()
        viewedSeriesIds.clear()
        pageDragged = false
        selectedId = ""
        previewState = null
        cancelRefresh()
        playback.setActive(false)
        playback.clearSelection()
        replaceItems(emptyList(), "")
        progress.progress = 0
        paused.visibility = View.GONE
        information.visibility = View.GONE
        favorite.visibility = View.GONE
        removeCallbacks(hideHint)
        swipeHint.visibility = View.GONE
        message.text = "正在加载${activeChannel.label}…"
        message.isEnabled = false
        message.visibility = View.VISIBLE
    }

    private fun replaceItems(next: List<Series>, anchor: String) {
        if (items != next) {
            val oldSize = items.size
            var appendOnly = next.size >= oldSize
            for (index in 0 until minOf(oldSize, next.size)) {
                if (items[index] != next[index]) appendOnly = false
            }
            if (!appendOnly) playback.setActive(false)
            items = next
            if (appendOnly) adapter.notifyItemRangeInserted(oldSize, next.size - oldSize)
            else adapter.notifyDataSetChanged()
        }
        var target = 0
        for (index in items.indices) {
            if (items[index].id == anchor) {
                target = index
                break
            }
        }
        if (items.isNotEmpty() && pager.currentItem != target) pager.setCurrentItem(target, false)
    }

    /** 请求期间允许继续浏览；历史截断位置在刷新结果提交时确定。 */
    fun beginRefresh() {
        if (closed) return
        refreshPending = true
        updateHeader(true)
    }

    /** Activity 确认联网且选择 g2(1) 缓存支路后调用；未命中时不在列表层发起刷新。 */
    fun tryRefreshFromCache(): Boolean {
        if (closed || activeChannel != activity.homeFeedChannelPhone) return false
        for (index in pager.currentItem + 1 until items.size) {
            if (items[index].id in viewedSeriesIds) continue
            cancelRefresh()
            pager.setCurrentItem(index, false)
            post(::selectCurrentPage)
            PhoneUi.toast(activity, "已推荐新内容，向下滑可找回已看视频")
            return true
        }
        return false
    }

    fun finishRefresh(fresh: List<Series>) {
        val pending = refreshPending
        cancelRefresh()
        if (closed || !pending || activeChannel != activity.homeFeedChannelPhone) return
        val previous = items.take(pager.currentItem + 1)
        val previousId = items.getOrNull(pager.currentItem)?.id.orEmpty()
        val seen = HashSet<String>()
        val hidden = activity.phoneLibrary.hidden()
        val next = ArrayList<Series>()
        for (series in previous) {
            if (series.id !in hidden && seen.add(series.id)) next.add(series)
        }
        val firstNewIndex = next.size
        for (series in fresh) {
            if (series.id !in hidden && seen.add(series.id)) next.add(series)
        }
        historyPrefix = next.take(firstNewIndex)
        val anchor = next.getOrNull(firstNewIndex)?.id ?: previousId
        replaceItems(next, anchor)
        if (selectedId != anchor) previewState = null
        post(::selectCurrentPage)
        if (firstNewIndex < next.size) {
            PhoneUi.toast(activity, if (firstNewIndex > 0) "已推荐新内容，向下滑可找回已看视频" else "已推荐新内容")
        } else PhoneUi.toast(activity, "暂时没有新的推荐，已保留刚刚看过的剧")
    }

    fun cancelRefresh() {
        refreshPending = false
        updateHeader(false)
    }

    fun seenSeriesIds(): Set<String> {
        if (activeChannel != activity.homeFeedChannelPhone) return emptySet()
        val result = LinkedHashSet<String>(viewedSeriesIds)
        val current = items.getOrNull(pager.currentItem)
        if (current != null) result.add(current.id)
        return result
    }

    private fun selectCurrentPage() {
        if (closed || pager.scrollState != ViewPager2.SCROLL_STATE_IDLE) return
        val series = items.getOrNull(pager.currentItem) ?: return
        val loadMore = selectedId != series.id || pageDragged
        pageDragged = false
        viewedSeriesIds.add(series.id)
        if (selectedId != series.id || previewState?.seriesId != series.id) {
            selectedId = series.id
            previewState = null
            status.text = "正在准备剧集…"
            title.text = series.title
            metadata.text = series.badge
            continueLabel.text = "继续观看"
            progress.progress = 0
            paused.visibility = View.GONE
        }
        playback.select(series)
        attachPlayer()
        playback.setActive(active && isShown && isAttachedToWindow)
        updateFavorite()
        // 官方 z → m2 由真实选页触发预加载；同一项的数据更新不会自动补空页或重复页。
        if (loadMore && active && pager.currentItem >= items.size - 4 && activity.recommendationHasMorePhone) {
            activity.loadMorePhone()
        }
        showSwipeHint()
    }

    private fun attachPlayer() {
        val holder = recycler().findViewHolderForAdapterPosition(pager.currentItem) as? FeedHolder ?: return
        val page = holder.page
        if (page.seriesId != selectedId) return
        val view = playback.view
        if (view.parent !== page.video) {
            (view.parent as? ViewGroup)?.removeView(view)
            page.video.addView(view, LayoutParams(-1, -1))
        }
        page.cover.visibility = if (previewState?.showCover != false) View.VISIBLE else View.GONE
    }

    private fun onPreviewState(state: TvHomePlayback.State) {
        if (state.seriesId != selectedId) return
        previewState = state
        attachPlayer()
        val number = state.episodeIndex + 1
        status.text = when {
            state.failed -> "播放暂不可用，轻点画面重试"
            state.ended -> "第${number}集已看完"
            state.buffering -> "正在缓冲 · 第${number}集"
            state.showCover -> "正在准备剧集…"
            state.playing -> "正在播放 · 第${number}集"
            else -> "已暂停 · 第${number}集"
        }
        val series = items.getOrNull(pager.currentItem)
        if (series != null) {
            title.text = series.title
            val count = if (state.episodeCount > 0) "全${state.episodeCount}集" else series.badge
            metadata.text = if (series.tags.isBlank()) count else "${series.tags}  ·  $count"
        }
        val next = if (state.ended && number < state.episodeCount) number + 1 else number
        continueLabel.text = "继续观看 · 第${next}集"
        paused.visibility = if (!state.showCover && !state.playing && !state.buffering && !state.ended && !state.failed) View.VISIBLE else View.GONE
    }

    private fun updateFavorite() {
        val series = items.getOrNull(pager.currentItem) ?: return
        val saved = activity.phoneLibrary.favorite(series.id)
        favoriteIcon.setColorFilter(if (saved) Color.rgb(151, 201, 110) else Color.WHITE)
        favoriteLabel.text = if (saved) "已收藏" else "收藏"
        favorite.contentDescription = if (saved) "取消收藏${series.title}" else "收藏${series.title}"
        favorite.isSelected = saved
    }

    private fun selectTab(tab: String) {
        if (tab == "home") activity.refreshHomePhone()
        else activity.switchPhoneTab(tab)
    }

    private fun continueWatching() {
        val series = items.getOrNull(pager.currentItem) ?: return
        val progress = playback.currentProgress(series.id)
            ?: WatchProgress(series, "", 0, 0, 0, false, System.currentTimeMillis())
        activity.openDetailPhone(series, resume = true, preview = progress)
    }

    override fun onClick(view: View) {
        if (closed) return
        when (val action = view.tag) {
            is HomeFeedChannel -> activity.selectHomeFeedChannelPhone(action)
            "search" -> activity.switchPhoneTab("search")
            "retry" -> activity.retryRecommendationsPhone()
            "watch" -> continueWatching()
            "detail" -> {
                val series = items.getOrNull(pager.currentItem) ?: return
                activity.openDetailPhone(series)
            }
            "favorite" -> {
                val series = items.getOrNull(pager.currentItem) ?: return
                activity.phoneFavoriteMonitor.stop()
                activity.phoneLibrary.toggle(series)
                updateFavorite()
            }
            "picture" -> if (previewState?.ended == true) continueWatching() else playback.toggle()
        }
    }

    fun setActive(next: Boolean) {
        if (closed) return
        active = next
        updateHeader(headerRefreshing)
        removeCallbacks(this)
        playback.setActive(next && isShown && isAttachedToWindow && pager.scrollState == ViewPager2.SCROLL_STATE_IDLE && items.isNotEmpty())
        if (next) {
            postDelayed(this, 500)
            showSwipeHint()
        } else {
            removeCallbacks(hideHint)
            swipeHint.visibility = View.GONE
        }
    }

    override fun run() {
        if (closed || !active) return
        val current = playback.currentProgress(selectedId)
        if (current != null && current.duration > 0) {
            progress.progress = ((current.position.coerceIn(0, current.duration) * 1000) / current.duration).toInt()
        }
        postDelayed(this, 500)
    }

    private fun showSwipeHint() {
        if (!active || items.isEmpty() || StartupSettings.int("phoneHomeSwipeHint") != 0) return
        StartupSettings.set("phoneHomeSwipeHint", 1)
        swipeHint.visibility = View.VISIBLE
        postDelayed(hideHint, 3_000)
    }

    private fun hideSwipeHint() {
        swipeHint.visibility = View.GONE
    }

    override fun onDetachedFromWindow() {
        setActive(false)
        playback.releaseDecoder()
        super.onDetachedFromWindow()
    }

    override fun close() {
        if (closed) return
        setActive(false)
        closed = true
        cancelRefresh()
        removeCallbacks(hideHint)
        pager.unregisterOnPageChangeCallback(pageChanges)
        playback.close()
    }

    private fun dp(value: Int): Int {
        return PortraitUi.dp(activity, value)
    }

    private fun recycler(): RecyclerView {
        return pager.getChildAt(0) as RecyclerView
    }

    private fun repository(): ContentRepository {
        return source
    }

    private fun quality(): Int {
        return activity.phoneLibrary.maxQuality
    }

    private fun speed(): Float {
        return activity.phoneLibrary.playbackSpeed
    }

    private fun autoNext(): Boolean {
        return false
    }

    @Suppress("UNUSED_PARAMETER")
    private fun initialProgress(id: String): WatchProgress? {
        return null
    }

    private fun onAspectRatio(ratio: Float?) {
        val surface = playback.view as PlayerView
        // 预览回调仅对横屏素材提供比例；竖屏等比铺满，横屏等比显示并保留黑底。
        surface.resizeMode = if (ratio == null) AspectRatioFrameLayout.RESIZE_MODE_ZOOM
            else AspectRatioFrameLayout.RESIZE_MODE_FIT
    }

    private fun upcoming(): List<Triple<Series, String?, Int>> {
        val result = ArrayList<Triple<Series, String?, Int>>()
        val first = pager.currentItem + 1
        for (index in first until minOf(first + 3, items.size)) {
            result.add(Triple(items[index], null, 0))
        }
        return result
    }

    private inner class FeedChannelTab(val channel: HomeFeedChannel) : FrameLayout(activity) {
        private val label = PortraitUi.text(activity, channel.label, 18f, Color.WHITE)
        private val loading = ProgressBar(activity, null, android.R.attr.progressBarStyleSmall)
        private val underline = View(activity)

        init {
            background = PortraitStyle.selectable(activity, Color.TRANSPARENT, 12)
            tag = channel
            isFocusable = true
            setOnClickListener(this@PortraitImmersiveHome)
            val content = PortraitUi.row(activity)
            content.setPadding(dp(4), 0, dp(4), 0)
            label.gravity = Gravity.CENTER
            label.maxLines = 1
            label.ellipsize = TextUtils.TruncateAt.END
            label.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            content.addView(label, LinearLayout.LayoutParams(0, -1, 1f))
            loading.isIndeterminate = true
            loading.indeterminateTintList = android.content.res.ColorStateList.valueOf(Color.WHITE)
            loading.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            loading.visibility = View.INVISIBLE
            val loadingParams = LinearLayout.LayoutParams(dp(14), dp(14))
            loadingParams.leftMargin = dp(4)
            content.addView(loading, loadingParams)
            addView(content, LayoutParams(-1, dp(44)))
            underline.background = PortraitStyle.shape(activity, Color.WHITE, 2)
            val underlineParams = LayoutParams(dp(24), dp(3), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
            underlineParams.bottomMargin = dp(3)
            addView(underline, underlineParams)
        }

        fun update(selected: Boolean, refreshing: Boolean) {
            isSelected = selected
            label.setTypeface(null, if (selected) Typeface.BOLD else Typeface.NORMAL)
            label.textSize = if (selected) 20f else 18f
            label.setTextColor(if (selected) Color.WHITE else Color.argb(190, 255, 255, 255))
            loading.visibility = if (selected && refreshing) View.VISIBLE else View.INVISIBLE
            underline.visibility = if (selected) View.VISIBLE else View.INVISIBLE
            contentDescription = when {
                selected && refreshing -> "${channel.label}，已选中，正在刷新"
                selected -> "${channel.label}，已选中"
                else -> channel.label
            }
        }
    }

    private inner class PageChanges : ViewPager2.OnPageChangeCallback() {
        override fun onPageScrollStateChanged(state: Int) {
            if (state == ViewPager2.SCROLL_STATE_DRAGGING) pageDragged = true
            if (state == ViewPager2.SCROLL_STATE_IDLE) selectCurrentPage()
            else playback.setActive(false)
        }

        override fun onPageSelected(position: Int) {
            if (pager.scrollState == ViewPager2.SCROLL_STATE_IDLE) post(::selectCurrentPage)
        }
    }

    private inner class FeedAdapter : RecyclerView.Adapter<FeedHolder>() {
        override fun getItemCount(): Int {
            return items.size
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): FeedHolder {
            val page = FeedPage()
            page.layoutParams = RecyclerView.LayoutParams(-1, -1)
            return FeedHolder(page)
        }

        override fun onBindViewHolder(holder: FeedHolder, position: Int) {
            holder.page.bind(items[position])
        }

        override fun onViewAttachedToWindow(holder: FeedHolder) {
            if (holder.page.seriesId == selectedId) attachPlayer()
        }

        override fun onViewRecycled(holder: FeedHolder) {
            activity.recyclePhoneCover(holder.page.cover)
        }
    }

    private class FeedHolder(val page: FeedPage) : RecyclerView.ViewHolder(page)

    private inner class FeedPage : FrameLayout(activity) {
        val video = FrameLayout(activity)
        val cover = ImageView(activity)
        var seriesId = ""
            private set

        init {
            setBackgroundColor(Color.BLACK)
            addView(video, LayoutParams(-1, -1))
            cover.scaleType = ImageView.ScaleType.CENTER_CROP
            cover.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            addView(cover, LayoutParams(-1, -1))
            tag = "picture"
            setOnClickListener(this@PortraitImmersiveHome)
        }

        fun bind(series: Series) {
            seriesId = series.id
            activity.updatePhoneCover(cover, series.cover)
            cover.visibility = if (series.id == selectedId && previewState?.showCover == false) View.GONE else View.VISIBLE
            contentDescription = "${series.title}，轻点暂停或继续，上下滑动切换短剧"
        }
    }
}
