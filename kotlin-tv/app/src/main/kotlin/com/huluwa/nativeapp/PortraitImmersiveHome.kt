// SPDX-License-Identifier: GPL-3.0-only
package com.huluwa.nativeapp

import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.AnimationUtils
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
import com.hongguotv.core.RecommendationConsumption
import com.hongguotv.core.RecommendationMaterial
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
    private val renderLayer = FrameLayout(activity)
    private class RenderSlot(val container: FrameLayout, var state: TvHomePlayback.RenderView)
    private val renderSlots = LinkedHashMap<PlayerView, RenderSlot>()
    private var renderPosition = 0f
    private var feedDirection = 1
    private val pager = ViewPager2(activity)
    private val adapter = FeedAdapter()
    private val pageChanges = PageChanges()
    private val header = FrameLayout(activity)
    private val channelTabs = ArrayList<FeedChannelTab>()
    private val information = PortraitUi.column(activity)
    private val title = PortraitUi.text(activity, "", 18f, Color.WHITE)
    private val introRow = PortraitUi.row(activity)
    private val introText = PortraitUi.text(activity, "", 16f, Color.argb(184, 255, 255, 255))
    private val introToggle = PortraitUi.text(activity, "展开", 16f, Color.WHITE)
    private val metadata = PortraitUi.row(activity)
    private val continueLabel = PortraitUi.text(activity, "继续观看", 13f, Color.WHITE)
    private val favoriteButton = ImageView(activity)
    private val paused = ImageView(activity)
    private val message = PortraitUi.text(activity, "正在加载推荐…", 14f, Color.WHITE)
    private val swipeHint = PortraitUi.text(activity, "⌃  上滑，发现下一部", 12f, Color.WHITE)
    private val progress = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal)
    private val hideHint = Runnable(::hideSwipeHint)
    private var playbackAccount = activity.phoneFeedAccount()
    private val playback = TvHomePlayback(activity, ::repository, ::quality, ::speed, ::autoNext,
        ::initialProgress, ::onPreviewState, ::onAspectRatio, ::setKeepScreenOn, ::upcoming,
        advanceCompleted = false, preRenderEnabled = true, renderViewsChanged = ::onRenderViewsChanged,
        onCheckpoint = { progress, immediate -> activity.recordFeedProgressPhone(progress, playbackAccount, immediate) })
    private var items: List<Series> = emptyList()
    private var consumption = RecommendationConsumption()
    private data class ChannelPosition(val consumption: RecommendationConsumption, val position: Int, val landingPosition: Int)
    private val channelPositions = mutableMapOf<HomeFeedChannel, ChannelPosition>()
    private var restoredPosition = 0
    private var landingPosition = -1
    private var selectedEntry: Series? = null
    private var settledEntry: Series? = null
    private var pageDragged = false
    private var refreshPending = false
    private var activeChannel = activity.homeFeedChannelPhone
    private var headerRefreshing = false
    private var selectedId = ""
    private var introSeriesId = ""
    private var introExpanded = false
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
        stage.addView(renderLayer, LayoutParams(-1, -1))
        stage.addView(pager, LayoutParams(-1, -1))
        renderLayer.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> positionRenderViews() }
        addGradient(true)
        addGradient(false)
        buildHeader()
        buildInformation()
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
        header.setPadding(dp(12), dp(4), dp(12), 0)
        val channels = PortraitUi.row(activity)
        for (channel in listOf(HomeFeedChannel.COMIC, HomeFeedChannel.HUMAN, HomeFeedChannel.RECOMMEND)) {
            val tab = FeedChannelTab(channel)
            channelTabs.add(tab)
            val params = LinearLayout.LayoutParams(-2, dp(48))
            if (channel != HomeFeedChannel.RECOMMEND) params.marginEnd = dp(24)
            channels.addView(tab, params)
        }
        header.addView(channels, LayoutParams(-2, dp(48), Gravity.CENTER))
        header.addView(iconButton(R.drawable.ic_search, "搜索", "search"),
            LayoutParams(dp(44), dp(44), Gravity.END or Gravity.CENTER_VERTICAL))
        stage.addView(header, LayoutParams(-1, dp(52), Gravity.TOP))
        updateHeader(false)
    }

    private fun updateHeader(refreshing: Boolean) {
        headerRefreshing = refreshing
        for (tab in channelTabs) tab.update(tab.channel == activeChannel, refreshing && active && !closed)
    }

    private fun buildInformation() {
        information.setPadding(dp(16), 0, dp(16), 0)
        title.setTypeface(null, Typeface.BOLD)
        title.maxLines = 1
        title.ellipsize = TextUtils.TruncateAt.END
        title.gravity = Gravity.CENTER_VERTICAL
        title.tag = "detail"
        title.contentDescription = "查看剧集详情"
        title.isFocusable = true
        title.setOnClickListener(this)
        val chevron = activity.getDrawable(R.drawable.ic_phone_feed_chevron)
        chevron?.setBounds(0, 0, dp(8), dp(14))
        title.setCompoundDrawables(null, null, chevron, null)
        title.compoundDrawablePadding = dp(4)
        val titleParams = LinearLayout.LayoutParams(-2, -2)
        titleParams.topMargin = dp(8)
        information.addView(title, titleParams)
        introRow.setPadding(0, dp(2), 0, dp(2))
        introText.setLineSpacing(dp(8).toFloat(), 1f)
        introText.maxLines = 1
        introText.ellipsize = TextUtils.TruncateAt.END
        introText.setPadding(0, dp(4), 0, dp(4))
        introRow.addView(introText, LinearLayout.LayoutParams(0, -2, 1f))
        introToggle.gravity = Gravity.CENTER
        introToggle.setPadding(dp(8), 0, dp(8), 0)
        introToggle.tag = "intro"
        introToggle.isFocusable = true
        introToggle.setOnClickListener(this)
        introRow.addView(introToggle, LinearLayout.LayoutParams(-2, dp(32)))
        introRow.visibility = View.GONE
        information.addView(introRow, LinearLayout.LayoutParams(-1, -2))
        metadata.visibility = View.GONE
        val metadataParams = LinearLayout.LayoutParams(-1, -2)
        metadataParams.topMargin = dp(8)
        information.addView(metadata, metadataParams)
        val actions = PortraitUi.row(activity)
        actions.gravity = Gravity.CENTER_VERTICAL
        val watch = PortraitUi.row(activity)
        watch.gravity = Gravity.CENTER
        watch.background = PortraitStyle.selectable(activity, Color.argb(28, 255, 255, 255), 12,
            Color.argb(45, 255, 255, 255))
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
        actions.addView(watch, LinearLayout.LayoutParams(0, dp(36), 1f))
        favoriteButton.setPadding(dp(10), dp(10), dp(10), dp(10))
        favoriteButton.background = PortraitStyle.selectable(activity, Color.TRANSPARENT, 22)
        favoriteButton.tag = "favorite"
        favoriteButton.isFocusable = true
        favoriteButton.setOnClickListener(this)
        updateFavoriteButton()
        val favoriteParams = LinearLayout.LayoutParams(dp(44), dp(44))
        favoriteParams.leftMargin = dp(8)
        actions.addView(favoriteButton, favoriteParams)
        val actionParams = LinearLayout.LayoutParams(-1, dp(44))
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
    }

    fun update(loading: Boolean) {
        if (closed) return
        if (activeChannel != activity.homeFeedChannelPhone) resetFeed(preserveChannels = true)
        if (!loading) refreshPending = false
        updateHeader(loading && activity.homeFeedRefreshingPhone)
        val position = if (items.isEmpty()) restoredPosition else pager.currentItem
        val hidden = activity.phoneLibrary.hidden()
        val next = activity.recommendationItemsPhone.filter { it.id !in hidden }
        replaceItems(next, position)
        if (items.isNotEmpty()) restoredPosition = 0
        information.visibility = if (items.isEmpty()) View.GONE else View.VISIBLE
        message.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
        message.text = when {
            loading -> "正在加载${activeChannel.label}…"
            activity.recommendationErrorPhone.isNotBlank() -> activity.recommendationErrorPhone
            else -> "暂时没有${activeChannel.label}内容，轻点重新加载"
        }
        message.isEnabled = !loading
        if (items.isEmpty()) playback.clearSelection()
        else post(::selectCurrentPage)
    }

    /** 频道切换保留浏览位置和回滑历史；账号或模式重置时清理全部频道状态。 */
    fun resetFeed(preserveChannels: Boolean = false) {
        if (closed) return
        if (preserveChannels) {
            channelPositions[activeChannel] = ChannelPosition(consumption, pager.currentItem, landingPosition)
        } else channelPositions.clear()
        activeChannel = activity.homeFeedChannelPhone
        val saved = channelPositions[activeChannel]
        consumption = saved?.consumption ?: RecommendationConsumption()
        restoredPosition = saved?.position ?: 0
        landingPosition = saved?.landingPosition ?: -1
        selectedEntry = null
        settledEntry = null
        pageDragged = false
        selectedId = ""
        introSeriesId = ""
        introExpanded = false
        introRow.visibility = View.GONE
        renderPosition = 0f
        feedDirection = 1
        previewState = null
        cancelRefresh()
        playback.setActive(false)
        playback.clearSelection()
        playbackAccount = activity.phoneFeedAccount()
        replaceItems(emptyList(), 0)
        progress.progress = 0
        paused.visibility = View.GONE
        information.visibility = View.GONE
        removeCallbacks(hideHint)
        swipeHint.visibility = View.GONE
        message.text = "正在加载${activeChannel.label}…"
        message.isEnabled = false
        message.visibility = View.VISIBLE
    }

    private fun replaceItems(next: List<Series>, position: Int) {
        val current = items.getOrNull(pager.currentItem)
        val retained = if (current == null) -1 else next.indexOfFirst { it === current }
        val target = if (retained >= 0) retained else position.coerceIn(0, (next.size - 1).coerceAtLeast(0))
        val changed = items.size != next.size || items.indices.any { items[it] !== next[it] }
        if (changed) {
            val oldSize = items.size
            val appendOnly = next.size >= oldSize && items.indices.all { items[it] === next[it] }
            if (!appendOnly) playback.setActive(false)
            items = next
            if (appendOnly) adapter.notifyItemRangeInserted(oldSize, next.size - oldSize)
            else adapter.notifyDataSetChanged()
        }
        if (items.isNotEmpty() && pager.currentItem != target) pager.setCurrentItem(target, false)
    }

    /** 请求期间允许继续浏览；历史截断位置在刷新结果提交时确定。 */
    fun beginRefresh() {
        if (closed) return
        refreshPending = true
        updateHeader(true)
    }

    /** 默认网络刷新保留当前位置以前的项，后续内容直接替换为响应，不按作品编号过滤。 */
    fun finishRefresh(fresh: List<Series>): List<Series> {
        val pending = refreshPending
        cancelRefresh()
        if (closed || !pending || activeChannel != activity.homeFeedChannelPhone) return fresh
        val hidden = activity.phoneLibrary.hidden()
        val previous = items.take(pager.currentItem + 1)
        val candidates = fresh.filter { it.id !in hidden }
        val next = previous + candidates
        val target = if (candidates.isNotEmpty()) previous.size else pager.currentItem
        // 刷新明确跳到插入点，不能按重复作品编号寻找锚点。
        replaceItems(next, pager.currentItem)
        if (items.isNotEmpty() && pager.currentItem != target) pager.setCurrentItem(target, false)
        post(::selectCurrentPage)
        if (candidates.isNotEmpty()) {
            PhoneUi.toast(activity, if (previous.isNotEmpty()) "已推荐新内容，向下滑可找回已看视频" else "已推荐新内容")
        } else PhoneUi.toast(activity, "暂时没有新的推荐，已保留当前内容")
        return next
    }

    fun currentSeriesId(): String = if (activeChannel == activity.homeFeedChannelPhone)
        items.getOrNull(pager.currentItem)?.id.orEmpty() else ""

    /** 与官方 b3/h3 一样带上未消费候选，避免刷新再次发回已经在列表里的推荐组。 */
    fun recommendationMaterials(): List<RecommendationMaterial> = if (activeChannel == activity.homeFeedChannelPhone)
        consumption.materials(items.drop(pager.currentItem + 1)) else emptyList()

    fun cancelRefresh() {
        refreshPending = false
        updateHeader(false)
    }

    private fun selectCurrentPage() {
        if (closed || !isAttachedToWindow || pager.scrollState == ViewPager2.SCROLL_STATE_DRAGGING) return
        val series = items.getOrNull(pager.currentItem) ?: return
        val settled = pager.scrollState == ViewPager2.SCROLL_STATE_IDLE
        val loadMore = settled && (settledEntry !== series || pageDragged)
        if (settled) {
            renderPosition = pager.currentItem.toFloat()
            pageDragged = false
            if (active) {
                settledEntry = series
                consumption.record(series)
                recordLandingCandidate()
            }
        }
        if (selectedEntry !== series || previewState?.seriesId != series.id) {
            val previousIndex = items.indexOfFirst { it === selectedEntry }
            if (previousIndex >= 0 && previousIndex != pager.currentItem) {
                feedDirection = if (pager.currentItem > previousIndex) 1 else -1
            }
            if (selectedId != series.id) previewState = null
            selectedId = series.id
            selectedEntry = series
            title.text = series.title
            updateIntroduction(series)
            updateMetadata(series)
            continueLabel.text = "继续观看"
            progress.progress = 0
            paused.visibility = View.GONE
        }
        updateFavoriteButton(series)
        // 目标页确定后即可静音准备媒体，落稳时只恢复播放，不再从头取址。
        if (!settled) playback.setScrolling(true)
        playback.select(series)
        attachPlayers()
        playback.setActive(active && isShown && isAttachedToWindow)
        if (settled) playback.setScrolling(false)
        updatePausedButton()
        // 官方 z → m2 由真实选页触发预加载；同一项的数据更新不会自动补空页或重复页。
        if (loadMore && active && pager.currentItem >= items.size - 4 && activity.recommendationHasMorePhone) {
            activity.loadMorePhone()
        }
        if (settled) showSwipeHint()
    }

    private fun recordLandingCandidate() {
        if (activeChannel != HomeFeedChannel.RECOMMEND) return
        val position = pager.currentItem + 1
        if (position <= landingPosition) return
        val candidate = items.getOrNull(position) ?: return
        val context = activity.recommendationContextPhone ?: return
        // 官方 LocalCacheStrategy 只向前推进候选位置，回滑不会重新写回已消费的下一条。
        landingPosition = position
        activity.phoneLibrary.recordRecommendationLanding(candidate, context,
            activity.recommendationHasMorePhone, activity.phoneFeedAccount(), activeChannel)
    }

    private fun onRenderViewsChanged() {
        if (!closed) post(::attachPlayers)
    }

    /** 渲染视图固定挂载；预渲染先在当前画面后完成，再随对应页面一起滑动。 */
    private fun attachPlayers() {
        if (closed) return
        val states = playback.renderViews()
        val outputs = states.map { it.view }.toSet()
        val stale = renderSlots.keys.filter { it !in outputs }
        for (output in stale) {
            val slot = renderSlots.remove(output) ?: continue
            slot.container.removeView(output)
            renderLayer.removeView(slot.container)
        }
        for (state in states) {
            val slot = renderSlots[state.view] ?: RenderSlot(FrameLayout(activity), state).also {
                (state.view.parent as? ViewGroup)?.removeView(state.view)
                it.container.addView(state.view, LayoutParams(-1, -1))
                renderLayer.addView(it.container, 0, LayoutParams(-1, -1))
                renderSlots[state.view] = it
            }
            slot.state = state
            if (state.current) slot.container.bringToFront()
        }
        positionRenderViews()
        val list = recycler()
        for (index in 0 until list.childCount) {
            val holder = list.getChildViewHolder(list.getChildAt(index)) as? FeedHolder ?: continue
            holder.page.updateCover()
        }
    }

    private fun positionRenderViews() {
        val height = renderLayer.height.toFloat()
        for (slot in renderSlots.values) {
            val state = slot.state
            val index = renderIndex(state)
            slot.container.visibility = if (index >= 0) View.VISIBLE else View.INVISIBLE
            // 备用纹理必须先在可绘制区域获得真实输出窗口；极低透明度避免横版画面边缘漏出备用画面。
            val preparing = !state.current && !state.rendered
            slot.container.alpha = if (preparing) .001f else 1f
            slot.container.translationY = if (preparing) 0f else (index - renderPosition) * height
        }
    }

    private fun renderIndex(state: TvHomePlayback.RenderView): Int {
        val current = pager.currentItem
        if (state.current && items.getOrNull(current)?.id == state.seriesId) return current
        // 同一作品可以在服务端序列中再次出现，输出窗口绑定当前出现位置或最近的备用位置。
        return items.indices.filter { items[it].id == state.seriesId && (state.current || it != current) }
            .minByOrNull { kotlin.math.abs(it - current) * 2 + if ((it - current) * feedDirection > 0) 0 else 1 }
            ?: -1
    }

    private fun onPreviewState(state: TvHomePlayback.State) {
        if (state.seriesId != selectedId) return
        previewState = state
        if (active && !state.showCover && !state.failed) PortraitRecommendationSession.markVideoRendered()
        attachPlayers()
        val number = state.episodeIndex + 1
        val series = items.getOrNull(pager.currentItem)
        if (series != null) {
            title.text = series.title
            updateIntroduction(series)
            updateMetadata(series)
        }
        val next = if (state.ended && number < state.episodeCount) number + 1 else number
        continueLabel.text = if (state.episodeCount > 0) {
            "继续观看 · 第${next}集 · 总${state.episodeCount}集"
        } else "继续观看 · 第${next}集"
        updatePausedButton()
    }

    /** 简介沿用播放页的一行收起、四行展开样式，详情加载后从缓存补齐。 */
    private fun updateIntroduction(series: Series) {
        if (introSeriesId != series.id) {
            introSeriesId = series.id
            introExpanded = false
        }
        val description = source.cachedDetail(series.id)?.series?.description
            ?.takeIf { it.isNotBlank() } ?: series.description
        if (introText.text.toString() != description) introText.text = description
        introRow.visibility = if (description.isBlank()) View.GONE else View.VISIBLE
        updateIntroExpansion()
    }

    private fun updateIntroExpansion() {
        introText.maxLines = if (introExpanded) 4 else 1
        introToggle.text = if (introExpanded) "收起" else "展开"
        introToggle.contentDescription = if (introExpanded) "收起简介" else "展开简介"
    }

    /** 题材保留独立圆角标签。 */
    private fun updateMetadata(series: Series) {
        val labels = series.tags.split('·', '、', '，', ',', '|', '｜')
            .map(String::trim).filter(String::isNotEmpty).distinct().take(3)
        if (metadata.tag == labels) return
        metadata.tag = labels
        metadata.removeAllViews()
        for (label in labels) {
            val chip = PortraitUi.text(activity, label, 12f, Color.WHITE)
            chip.maxLines = 1
            chip.ellipsize = TextUtils.TruncateAt.END
            chip.setPadding(dp(6), dp(2), dp(6), dp(2))
            chip.background = PortraitStyle.shape(activity, Color.argb(51, 255, 255, 255), 4)
            val params = LinearLayout.LayoutParams(-2, -2)
            if (metadata.childCount > 0) params.marginStart = dp(6)
            metadata.addView(chip, params)
        }
        metadata.visibility = if (metadata.childCount > 0) View.VISIBLE else View.GONE
    }

    /** 与详情播放页使用相同的爱心资源、收藏颜色与本机收藏状态。 */
    private fun updateFavoriteButton(series: Series? = items.getOrNull(pager.currentItem)) {
        val saved = series != null && activity.phoneLibrary.favorite(series.id)
        favoriteButton.setImageResource(if (saved) R.drawable.ic_favorite else R.drawable.ic_favorite_border)
        favoriteButton.setColorFilter(if (saved) 0xFFFF4D67.toInt() else Color.WHITE)
        favoriteButton.isSelected = saved
        favoriteButton.isEnabled = series != null
        favoriteButton.contentDescription = if (saved) "取消收藏" else "收藏"
    }

    private fun toggleFavorite() {
        val series = items.getOrNull(pager.currentItem) ?: return
        activity.phoneFavoriteMonitor.stop()
        val saved = activity.phoneLibrary.toggle(series)
        val count = previewState?.takeIf { it.seriesId == series.id }?.episodeCount ?: 0
        if (saved && count > 0) {
            activity.phoneLibrary.observeFavorite(series.id, count, System.currentTimeMillis(), acknowledge = true)
        }
        updateFavoriteButton(series)
        PhoneUi.toast(activity, if (saved) "已收藏" else "已取消收藏")
    }

    /** 切页临时停播不显示按钮，只在页面静止且确实暂停时显示。 */
    private fun updatePausedButton() {
        val state = previewState
        val show = active && pager.scrollState == ViewPager2.SCROLL_STATE_IDLE &&
            state?.userPaused == true && !state.showCover && !state.playing &&
            !state.buffering && !state.ended && !state.failed
        paused.visibility = if (show) View.VISIBLE else View.GONE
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
            "favorite" -> toggleFavorite()
            "intro" -> {
                introExpanded = !introExpanded
                updateIntroExpansion()
            }
            "detail" -> {
                val series = items.getOrNull(pager.currentItem) ?: return
                activity.openDetailPhone(series)
            }
            "picture" -> if (previewState?.ended == true) continueWatching() else playback.toggle()
        }
    }

    fun setActive(next: Boolean) {
        if (closed) return
        val activated = next && !active
        active = next
        updateHeader(headerRefreshing)
        removeCallbacks(this)
        if (next) playback.setScrolling(pager.scrollState != ViewPager2.SCROLL_STATE_IDLE)
        playback.setActive(next && isShown && isAttachedToWindow && items.isNotEmpty())
        updatePausedButton()
        if (next) {
            if (activated) post(::selectCurrentPage)
            updateFavoriteButton()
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

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        // 从详情返回刷剧页时，已有条目不会重新绑定，主动恢复封面和播放输出。
        post {
            if (closed || !isAttachedToWindow) return@post
            val list = recycler()
            for (index in 0 until list.childCount) {
                val holder = list.getChildViewHolder(list.getChildAt(index)) as? FeedHolder ?: continue
                holder.page.restoreCover()
            }
            selectCurrentPage()
        }
    }

    override fun onDetachedFromWindow() {
        setActive(false)
        playback.releaseDecoder()
        clearRenderViews()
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
        clearRenderViews()
    }

    private fun clearRenderViews() {
        for (slot in renderSlots.values) slot.container.removeAllViews()
        renderLayer.removeAllViews()
        renderSlots.clear()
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
        // 横版画面和暂停按钮一起上移；切回竖版或清空播放时恢复原位。
        val offset = if (ratio == null) 0f else -dp(30).toFloat()
        surface.translationY = offset
        paused.translationY = offset
    }

    private fun upcoming(): List<Triple<Series, String?, Int>> {
        val result = ArrayList<Triple<Series, String?, Int>>()
        for (distance in 1..3) {
            val series = items.getOrNull(pager.currentItem + distance * feedDirection) ?: break
            result.add(Triple(series, null, 0))
        }
        return result
    }

    private inner class FeedChannelTab(val channel: HomeFeedChannel) : FrameLayout(activity) {
        private val label = PortraitUi.text(activity, channel.label, 18f, Color.WHITE)
        private val underline = View(activity)
        private val loading = ImageView(activity)
        private val refreshAnimation = AnimationUtils.loadAnimation(activity, R.anim.phone_feed_refresh)

        init {
            background = PortraitStyle.selectable(activity, Color.TRANSPARENT, 12)
            minimumWidth = dp(44)
            tag = channel
            isFocusable = true
            setOnClickListener(this@PortraitImmersiveHome)
            label.gravity = Gravity.CENTER
            label.maxLines = 1
            label.ellipsize = TextUtils.TruncateAt.END
            label.setTypeface(null, Typeface.BOLD)
            label.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            val labelParams = LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
            labelParams.bottomMargin = dp(12)
            addView(label, labelParams)
            underline.background = PortraitStyle.shape(activity, Color.WHITE, 2)
            underline.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            underline.visibility = View.INVISIBLE
            val underlineParams = LayoutParams(dp(16), dp(3), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
            underlineParams.bottomMargin = dp(4)
            addView(underline, underlineParams)
            loading.setImageResource(R.drawable.ic_phone_feed_loading)
            loading.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            loading.visibility = View.GONE
            val loadingParams = LayoutParams(dp(20), dp(20), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
            loadingParams.bottomMargin = dp(12)
            addView(loading, loadingParams)
        }

        fun update(selected: Boolean, refreshing: Boolean) {
            isSelected = selected
            // 短剧频道采用相同字号，通过亮度和下方短条表示选中状态。
            label.alpha = if (selected) 1f else .7f
            underline.visibility = if (selected) View.VISIBLE else View.INVISIBLE
            val showLoading = selected && refreshing
            // 官方刷新时用圆环替换频道文字，文字保留占位，避免相邻频道跳动。
            label.visibility = if (showLoading) View.INVISIBLE else View.VISIBLE
            loading.visibility = if (showLoading) View.VISIBLE else View.GONE
            if (showLoading) {
                if (loading.animation == null) loading.startAnimation(refreshAnimation)
            } else loading.clearAnimation()
            contentDescription = when {
                showLoading -> "${channel.label}，已选中，正在刷新"
                selected -> "${channel.label}，已选中"
                else -> channel.label
            }
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            if (loading.visibility == View.VISIBLE) loading.startAnimation(refreshAnimation)
        }

        override fun onDetachedFromWindow() {
            loading.clearAnimation()
            super.onDetachedFromWindow()
        }
    }

    private inner class PageChanges : ViewPager2.OnPageChangeCallback() {
        override fun onPageScrolled(position: Int, positionOffset: Float, positionOffsetPixels: Int) {
            renderPosition = position + positionOffset
            positionRenderViews()
        }

        override fun onPageScrollStateChanged(state: Int) {
            if (state == ViewPager2.SCROLL_STATE_DRAGGING) pageDragged = true
            if (state == ViewPager2.SCROLL_STATE_IDLE) selectCurrentPage()
            else {
                paused.visibility = View.GONE
                playback.setScrolling(true)
                if (state == ViewPager2.SCROLL_STATE_SETTLING) selectCurrentPage()
            }
        }

        override fun onPageSelected(position: Int) {
            if (pager.scrollState != ViewPager2.SCROLL_STATE_DRAGGING) post(::selectCurrentPage)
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
            holder.page.bind(items[position], position)
        }

        override fun onViewAttachedToWindow(holder: FeedHolder) {
            holder.page.restoreCover()
            attachPlayers()
        }

        override fun onViewRecycled(holder: FeedHolder) {
            activity.recyclePhoneCover(holder.page.cover)
        }
    }

    private class FeedHolder(val page: FeedPage) : RecyclerView.ViewHolder(page)

    private inner class FeedPage : FrameLayout(activity) {
        val cover = ImageView(activity)
        private var series: Series? = null
        private var position = RecyclerView.NO_POSITION
        var seriesId = ""
            private set

        init {
            setBackgroundColor(Color.TRANSPARENT)
            cover.scaleType = ImageView.ScaleType.CENTER_CROP
            cover.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            addView(cover, LayoutParams(-1, -1))
            tag = "picture"
            setOnClickListener(this@PortraitImmersiveHome)
        }

        fun bind(series: Series, position: Int) {
            this.series = series
            this.position = position
            seriesId = series.id
            restoreCover()
            contentDescription = "${series.title}，轻点暂停或继续，上下滑动切换短剧"
        }

        fun restoreCover() {
            val current = series ?: return
            activity.updatePhoneCover(cover, current.cover)
            updateCover()
        }

        fun updateCover() {
            val rendered = renderSlots.values.any { it.state.rendered && renderIndex(it.state) == position } &&
                (position != pager.currentItem || previewState?.showCover == false)
            cover.visibility = if (rendered) View.GONE else View.VISIBLE
        }
    }
}
