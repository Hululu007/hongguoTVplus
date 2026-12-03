// SPDX-License-Identifier: GPL-3.0-only
package com.huluwa.nativeapp

import androidx.core.graphics.drawable.DrawableCompat
import android.content.res.ColorStateList
import android.app.AlertDialog
import android.graphics.Color
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewTreeObserver
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ProgressBar
import android.widget.TextView
import com.hongguotv.core.CloudProgress
import com.hongguotv.core.HotSearchTopic
import com.hongguotv.core.NewReleaseCalendar
import com.hongguotv.core.Series
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/** 手机统一的第三方 iOS 客户端风格竖屏内容页。数据复用现有内容库。 */
class PortraitPages(
    private val activity: MainActivity,
    private val loadCover: (ImageView, String) -> Unit,
) {
    private fun dp(v: Int) = PortraitUi.dp(activity, v)
    private fun text(v: String, size: Float, color: Int = PortraitStyle.text) = PortraitUi.text(activity, v, size, color)
    private fun column() = PortraitUi.column(activity)
    private fun row() = PortraitUi.row(activity)
    private fun lp(w: Int = -1, h: Int = -2) = PortraitUi.lp(w, h)
    private val recentWatchScrollX = mutableMapOf<Boolean, Int>()

    // 扣除列表外层缩进，使标题与排行榜、新剧的页头保持相同边距。
    private fun listPageTitle(page: PortraitListPage, label: String) = PortraitUi.pageTitle(activity, label).apply {
        setPadding(paddingLeft - page.horizontalContentPadding, paddingTop, paddingRight - page.horizontalContentPadding, paddingBottom)
    }

    fun home(page: PortraitListPage): (Boolean) -> Unit {
        val body=column(); page.addBlock(body)
        val header = row()
        header.addView(listPageTitle(page, "推荐"), lp(0, -2).apply { weight = 1f })
        header.addView(ImageView(activity).apply {
            setImageResource(R.drawable.ic_search)
            setColorFilter(PortraitStyle.text)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            background = PortraitStyle.selectable(activity, Color.TRANSPARENT, radius = 24)
            contentDescription = "搜索"
            isFocusable = true
            setOnClickListener { activity.switchPhoneTab("search") }
        }, lp(dp(48), dp(48)).apply { rightMargin = dp(4) })
        body.addView(header, lp())
        val empty = PortraitUi.emptyHint(activity, "正在加载推荐…")
        body.addView(empty, lp())
        val adapter = PortraitUi.PosterGrid(activity, loadCover, { series, cover -> activity.openDetailPhone(series, cover = cover) },
            { activity.loadMorePhone() }, loadAheadScreens = 2)
        page.addGrid(adapter)
        val error = text("", 14f, PortraitStyle.muted).apply {
            gravity = Gravity.CENTER
            setPadding(dp(16), dp(24), dp(16), dp(24))
            background = PortraitStyle.selectable(activity, Color.TRANSPARENT, radius = 10)
            setOnClickListener { activity.retryRecommendationsPhone() }
        }
        page.addBlock(error)
        return { loading ->
            val allItems = activity.recommendationItemsPhone
            val items = allItems.filterNot { it.id in activity.phoneLibrary.hidden() }
            val problem = activity.recommendationErrorPhone
            val allHidden = allItems.isNotEmpty() && items.isEmpty()
            empty.text = when {
                loading -> "正在加载推荐…"
                allHidden && activity.recommendationHasMorePhone -> "本批推荐已被隐藏，点此加载更多"
                allHidden -> "推荐已被隐藏，可在设置中恢复隐藏推荐"
                else -> "暂时没有推荐，点此重新加载"
            }
            empty.isClickable = !loading
            empty.setOnClickListener {
                if (!loading) {
                    if (allHidden && activity.recommendationHasMorePhone) activity.loadMorePhone()
                    else activity.retryRecommendationsPhone()
                }
            }
            empty.visibility = if (items.isEmpty() && problem.isBlank()) View.VISIBLE else View.GONE
            error.text = problem
            error.visibility = if (problem.isNotBlank()) View.VISIBLE else View.GONE
            adapter.submitItems(items, !loading && problem.isBlank() && activity.recommendationHasMorePhone)
        }
    }

    /** 日期栏与排行榜共用定位逻辑，重建页面时在首帧绘制前直接定位选中项。 */
    private inner class FeedTabs(
        private val segmented: Boolean,
        private val dateTabs: Boolean=false,
        private val choose: (String)->Unit,
    ): HorizontalScrollView(activity) {
        private val line=row().apply { setPadding(dp(16),dp(if(dateTabs) 4 else 3),dp(16),dp(10)) }
        private var values=emptyList<Pair<String,String>>()
        private val buttons=linkedMapOf<String,TextView>()
        private var selected=""
        private var pendingCenter: ViewTreeObserver.OnPreDrawListener?=null
        private var pendingObserver: ViewTreeObserver?=null

        init {
            isHorizontalScrollBarEnabled=false
            addView(line)
            addOnLayoutChangeListener { _,left,_,right,_,oldLeft,_,oldRight,_ ->
                if(right-left!=oldRight-oldLeft) centerAfterLayout(false)
            }
        }

        private fun cancelCenter() {
            pendingCenter?.let { listener ->
                val observer=pendingObserver?.takeIf { it.isAlive } ?: viewTreeObserver
                if(observer.isAlive) observer.removeOnPreDrawListener(listener)
            }
            pendingCenter=null; pendingObserver=null
        }

        private fun centerAfterLayout(animate: Boolean) {
            cancelCenter()
            val observer=viewTreeObserver
            val listener=object: ViewTreeObserver.OnPreDrawListener {
                override fun onPreDraw(): Boolean {
                    if(pendingCenter!==this) return true
                    cancelCenter()
                    val button=buttons[selected] ?: return true
                    val viewport=width-paddingLeft-paddingRight
                    if(viewport<=0 || button.width<=0) return true
                    val maxScroll=(line.width-viewport).coerceAtLeast(0)
                    val target=(line.left+button.left+button.width/2-paddingLeft-viewport/2).coerceIn(0,maxScroll)
                    if(animate) smoothScrollTo(target,0) else scrollTo(target,0)
                    return true
                }
            }
            pendingCenter=listener; pendingObserver=observer
            observer.addOnPreDrawListener(listener)
            invalidate()
        }

        fun update(nextValues: List<Pair<String,String>>,nextSelected: String) {
            val rebuilt=values!=nextValues
            if(!rebuilt && selected==nextSelected) return
            val animate=!rebuilt && selected.isNotEmpty() && isShown
            if(rebuilt) {
                values=nextValues
                line.removeAllViews(); buttons.clear()
                values.forEach { (key,label) ->
                    val button=text(label,13f).apply {
                        gravity=Gravity.CENTER
                        setPadding(dp(if(dateTabs) 13 else 14),dp(8),dp(if(dateTabs) 13 else 14),dp(8))
                        setOnClickListener { choose(key) }
                    }
                    buttons[key]=button
                    line.addView(button,lp(-2,-2).apply { rightMargin=dp(6) })
                }
            }
            selected=nextSelected
            values.forEach { (key,label) -> buttons[key]?.apply {
                val on=key==selected
                setTextColor(if(on) PortraitStyle.onChipSelected else PortraitStyle.text)
                background=PortraitStyle.selectable(activity,if(on) PortraitStyle.chipSelected else PortraitStyle.raised,radius=if(segmented) 9 else 20)
                if(!dateTabs) setTypeface(null,if(on) Typeface.BOLD else Typeface.NORMAL)
                isSelected=on
                contentDescription="$label，${if(on) "已选择" else if(dateTabs) "查看新剧" else "查看榜单"}"
            } }
            centerAfterLayout(animate)
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            centerAfterLayout(false)
        }

        override fun onDetachedFromWindow() {
            cancelCenter()
            super.onDetachedFromWindow()
        }
    }

    fun rankPager(): PortraitFeedPager {
        lateinit var feed: PortraitFeedPager
        val tabs=column()
        // 两行保持各自的滚动容器，切换子榜只更新选中态，不重建类型行。
        val contentTabs=FeedTabs(true,choose=activity::switchRankContentPhone)
        val boardTabs=FeedTabs(false) { feed.selectPage(it) }
        tabs.addView(contentTabs,lp())
        tabs.addView(boardTabs,lp())
        fun updateTabs(key: String) {
            val contents=activity.mobileRankContentsPhone
            contentTabs.visibility=if(contents.size>1) View.VISIBLE else View.GONE
            contentTabs.update(contents.map { it.id to it.name },activity.phoneRankContentId)
            val boards=activity.mobileRankBoardsPhone
            boardTabs.visibility=if(boards.isNotEmpty()) View.VISIBLE else View.GONE
            boardTabs.update(boards.map { it.id to it.name },key)
        }
        feed=PortraitFeedPager(activity,"排行榜",tabs,
            keys={ activity.mobileRankBoardsPhone.map { it.id }.ifEmpty { listOf("_default") } },
            selected={ activity.mobileRankSelectedKeyPhone },
            select=activity::switchRankBoardPhone,
            updateTabs=::updateTabs,
        ) { key,page ->
            val body=column(); page.addBlock(body)
            val empty=PortraitUi.emptyHint(activity,"正在读取榜单…")
            body.addView(empty,lp())
            val adapter=PortraitUi.PosterGrid(activity,loadCover,{ series, cover -> activity.openDetailPhone(series, cover = cover) },
                { if(feed.isCurrent(key)) activity.loadMorePhone() },ranked=true,loadAheadScreens=1)
            page.addGrid(adapter)
            val error=text("",14f,PortraitStyle.muted).apply {
                gravity=Gravity.CENTER; setPadding(dp(16),dp(24),dp(16),dp(24))
                setOnClickListener { if(feed.isCurrent(key)) activity.retryRankPhone() }
            }
            page.addBlock(error)
            val update: ()->Unit={
                val page=activity.rankPagePhone(key)
                val items=page?.items.orEmpty()
                val current=key==activity.mobileRankSelectedKeyPhone
                val busy=current && activity.rankLoadingPhone
                val problem=activity.rankErrorPhone(key)
                empty.text=if(busy) "正在读取榜单…" else "这个榜单暂时是空的，下拉可重新加载"
                empty.visibility=if(items.isEmpty() && problem.isBlank()) View.VISIBLE else View.GONE
                error.text=problem; error.visibility=if(problem.isBlank()) View.GONE else View.VISIBLE
                adapter.submitItems(items,page?.cursor!=null && !busy && problem.isBlank())
            }
            update
        }
        return feed
    }

    /** 每个日期持有独立列表和滚动位置，Tab 与原生分页双向联动。 */
    fun newReleasesPager(): PortraitFeedPager {
        lateinit var feed: PortraitFeedPager
        val strip = FeedTabs(false, dateTabs = true) { feed.selectPage(it) }
        fun updateDates(selectedDay: String) {
            val days = activity.newReleaseDatesPhone
            val format = SimpleDateFormat("yyyyMMdd", Locale.CHINA).apply {
                timeZone = TimeZone.getTimeZone("Asia/Shanghai")
            }
            val today = NewReleaseCalendar.today()
            val yesterday = format.format(Calendar.getInstance(format.timeZone).apply { add(Calendar.DAY_OF_MONTH, -1) }.time)
            val tomorrow = format.format(Calendar.getInstance(format.timeZone).apply { add(Calendar.DAY_OF_MONTH, 1) }.time)
            val values = days.map { key ->
                val label = when (key) {
                    today -> "今天"
                    yesterday -> "昨天"
                    tomorrow -> "明天"
                    else -> "${key.substring(4, 6).toInt()}月${key.substring(6, 8).toInt()}日"
                }
                key to label
            }
            strip.update(values, selectedDay)
        }
        feed = PortraitFeedPager(activity, "新剧上线", strip,
            keys = { activity.newReleaseDatesPhone },
            selected = { activity.newReleaseDatePhone },
            select = { activity.chooseNewReleaseDayPhone(it) },
            updateTabs = ::updateDates,
        ) { key, page ->
            val body=column(); page.addBlock(body)
            val loading = PortraitUi.emptyHint(activity, "正在加载新剧…")
            body.addView(loading, lp())
            val empty = PortraitUi.emptyState(activity, R.drawable.ic_phone_grid, "这一天没有新剧", "换个日期看看，或下拉刷新")
            body.addView(empty, lp())
            val adapter = PortraitUi.PosterGrid(activity, loadCover, { series, cover -> activity.openDetailPhone(series, cover = cover) },
                { if (feed.isCurrent(key)) activity.loadMoreNewReleasesPhone() })
            page.addGrid(adapter)
            val error = text("", 14f, PortraitStyle.muted).apply {
                gravity = Gravity.CENTER
                setPadding(dp(16), dp(24), dp(16), dp(24))
                background = PortraitStyle.selectable(activity, Color.TRANSPARENT, radius = 10)
                setOnClickListener { if (feed.isCurrent(key)) activity.retryNewReleasesPhone() }
            }
            page.addBlock(error)
            val update: () -> Unit = {
                val page = activity.newReleasePagePhone(key)
                val items = page?.items.orEmpty().map { it.series }
                val selected = activity.newReleaseDatePhone == key
                val busy = if (selected) activity.newReleaseLoadingPhone else page == null
                val problem = if (selected) activity.newReleaseErrorPhone else ""
                loading.visibility = if (busy && items.isEmpty()) View.VISIBLE else View.GONE
                empty.visibility = if (!busy && problem.isBlank() && items.isEmpty()) View.VISIBLE else View.GONE
                error.text = problem
                error.visibility = if (problem.isNotBlank()) View.VISIBLE else View.GONE
                adapter.submitItems(items, page?.cursor != null && problem.isBlank())
            }
            update
        }
        return feed
    }

    private fun section(body: LinearLayout, title: String, horizontalPadding: Int) {
        body.addView(text(title, 20f).apply {
            setTypeface(null, Typeface.BOLD)
            setPadding(horizontalPadding, dp(16), horizontalPadding, dp(10))
        }, lp())
    }

    /** 本机与云端最近观看共用常驻页签，按剧集复用卡片与各自的横向滚动位置。 */
    fun mine(page: PortraitListPage): (Boolean) -> Unit {
        val body=column(); page.addBlock(body)
        // 列表外层已有缩进，页内元素补足到统一的 16dp 边距。
        val edge = dp(16) - page.horizontalContentPadding
        val head = row()
        val title = listPageTitle(page, "我的")
        val startPadding = title.paddingLeft
        head.addView(title, lp(0, -2).apply { weight = 1f })
        head.addView(ImageView(activity).apply {
            setImageResource(R.drawable.ic_more)
            setColorFilter(PortraitStyle.text)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            background = PortraitStyle.selectable(activity, Color.TRANSPARENT)
            contentDescription = "设置"
            setOnClickListener { activity.showPhoneSettings() }
        }, lp(dp(44), dp(44)).apply { gravity = Gravity.BOTTOM; rightMargin = dp(10) })
        body.addView(head, lp())

        val recent = column()
        // 与下方收藏页签保持相同的留白、标签间距和贯穿分割线，保留原有字号。
        val recentHeading = column().apply { setPadding(edge, dp(20), edge, dp(16)) }
        val recentHeadingRow = row()
        val recentTabs = listOf(false to "最近观看", true to "云端记录")
        val recentTabRow = row()
        val recentIndicatorHost = FrameLayout(activity).apply {
            addView(View(activity).apply { setBackgroundColor(PortraitStyle.outline) },
                FrameLayout.LayoutParams(-1, dp(1), Gravity.BOTTOM))
        }
        val recentTabViews = recentTabs.mapIndexed { index, (cloud, label) ->
            val button = text(label, 20f).apply {
                gravity = Gravity.CENTER
                minHeight = dp(44)
                setPadding(dp(2), dp(10), dp(2), dp(11))
                isFocusable = true
                background = PortraitStyle.selectable(activity, Color.TRANSPARENT, radius = 6)
                setOnClickListener { activity.selectMineHistoryTab(cloud) }
            }
            val marker = View(activity).apply {
                background = PortraitStyle.shape(activity, PortraitStyle.accent, radius = 2)
            }
            recentTabRow.addView(button, lp(-2, -2).apply { if (index > 0) leftMargin = dp(22) })
            recentIndicatorHost.addView(marker, FrameLayout.LayoutParams(0, dp(4), Gravity.BOTTOM))
            // 字体加粗或尺寸变化时，指示条始终跟随实际标签宽度。
            button.addOnLayoutChangeListener { view, _, _, _, _, _, _, _, _ ->
                val params = marker.layoutParams as FrameLayout.LayoutParams
                params.leftMargin = view.left
                params.width = view.width
                marker.layoutParams = params
            }
            button to marker
        }
        recentHeadingRow.addView(recentTabRow, lp(0, -2).apply { weight = 1f })
        val clearRecent = ImageView(activity).apply {
            setImageResource(R.drawable.ic_delete)
            setColorFilter(PortraitStyle.muted)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            background = PortraitStyle.selectable(activity, Color.TRANSPARENT, radius = 22)
            contentDescription = "删除全部本机播放记录"
            isFocusable = true
            setOnClickListener {
                lateinit var confirmation: AlertDialog
                val buttons = column()
                buttons.addView(PhoneDialog.button(activity, "删除", destructive = true) {
                    confirmation.dismiss()
                    activity.phoneLibrary.clearHistory()
                    activity.renderPhoneTab()
                }, lp())
                buttons.addView(PhoneDialog.button(activity, "取消") { confirmation.dismiss() }, lp().apply { topMargin = dp(10) })
                confirmation = PhoneDialog.sheet(activity, "删除播放记录", "是否删除全部本机播放记录？删除后无法恢复。", buttons)
                confirmation.show()
            }
        }
        recentHeadingRow.addView(clearRecent, lp(dp(44), dp(44)))
        recentHeading.addView(recentHeadingRow, lp())
        recentHeading.addView(recentIndicatorHost, lp(-1, dp(4)))
        recent.addView(recentHeading, lp())
        var displayedCloud = activity.mineCloudHistorySelected
        var restoreRecentScroll = true
        val strip = HorizontalScrollView(activity).apply { isHorizontalScrollBarEnabled = false }
        val cards = row().apply { gravity = Gravity.TOP; setPadding(startPadding, 0, dp(16), 0) }
        strip.addView(cards)
        // 切换来源与详情返回时，在卡片完成测量后恢复对应来源的位置。
        strip.viewTreeObserver.addOnPreDrawListener {
            if (restoreRecentScroll && strip.isShown) {
                strip.scrollTo(recentWatchScrollX[displayedCloud] ?: 0, 0)
                restoreRecentScroll = false
            }
            true
        }
        strip.viewTreeObserver.addOnScrollChangedListener {
            if (strip.isShown && !restoreRecentScroll) recentWatchScrollX[displayedCloud] = strip.scrollX
        }
        recent.addView(strip, lp())
        val emptyRecent = column().apply {
            gravity = Gravity.CENTER
            minimumHeight = dp(164)
            setPadding(startPadding, dp(16), edge, dp(16))
        }
        val recentHint = text("暂无最近观看", 14f, PortraitStyle.muted).apply { gravity = Gravity.CENTER }
        emptyRecent.addView(recentHint, lp())
        val recentAction = PhoneDialog.button(activity, "登录红果账号", primary = true) {
            val account = activity.phoneAccount
            if (account.signedIn) account.refreshHistory() else account.qrLogin(activity)
        }
        emptyRecent.addView(recentAction, lp(-2, -2).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = dp(12) })
        recent.addView(emptyRecent, lp())
        body.addView(recent, lp())
        val retainedCards = mutableMapOf<String, RecentWatchCard>()

        // 底部留出 16dp：指示条只有 4dp 高，列表内容若紧贴会显得挤在一起。
        val tabHost = column().apply { setPadding(edge, dp(20), edge, dp(16)) }
        // v2 改为下划线标签：比黑底胶囊轻，和下面的列表更协调。
        // 下划线用一条独立细线叠在标签底部，选中项换成强调色。
        val tabRow = row()
        // 指示条用圆角形状：高度 4dp、半径 2dp，恰好是半高，呈现胶囊形。
        val indicator = View(activity).apply {
            background = PortraitStyle.shape(activity, PortraitStyle.accent, radius = 2)
        }
        val indicatorHost = FrameLayout(activity)
        val contentTabs = listOf("favorites", "reservations", "offline")
        val tabButtons = listOf("收藏", "预约", "离线缓存").mapIndexed { index, label ->
            text(label, 15f).apply {
                gravity = Gravity.CENTER
                minHeight = dp(44)
                setPadding(dp(2), dp(10), dp(2), dp(11))
                isFocusable = true
                setOnClickListener { activity.selectMineContentTab(contentTabs[index]) }
                tabRow.addView(this, lp(-2, -2).apply { if (index > 0) leftMargin = dp(22) })
            }
        }
        // 底部发丝线贯穿整行，选中项的下划线压在它上面。
        indicatorHost.addView(View(activity).apply { setBackgroundColor(PortraitStyle.outline) },
            FrameLayout.LayoutParams(-1, dp(1), Gravity.BOTTOM))
        indicatorHost.addView(indicator, FrameLayout.LayoutParams(0, dp(4), Gravity.BOTTOM))
        val tabColumn = column()
        tabColumn.addView(tabRow, lp())
        tabColumn.addView(indicatorHost, lp(-1, dp(4)))
        tabHost.addView(tabColumn, lp())
        body.addView(tabHost, lp())
        val updateStatus = text("", 12f, PortraitStyle.muted).apply {
            setPadding(edge, 0, edge, dp(12))
            setOnClickListener { activity.checkFavoriteUpdates(force = true) }
        }
        body.addView(updateStatus, lp())
        val emptyFavorites = PortraitUi.emptyState(activity, R.drawable.ic_phone_star, "还没有收藏", "在剧集页点「收藏」，或者长按海报，想看的就存下来。")
        body.addView(emptyFavorites, lp())
        val emptyReservations = PortraitUi.emptyState(activity, R.drawable.ic_phone_star, "还没有预约", "在未上线的剧集页点「预约」，上线后在这里查看。")
        body.addView(emptyReservations, lp())
        val favoritesAdapter = PortraitUi.PosterGrid(activity, loadCover, { series, cover -> activity.openDetailPhone(series, cover = cover) }, null)
        page.addGrid(favoritesAdapter)
        val offline = PhoneOfflineLibrary(activity, page, loadCover)
        page.addBlock(offline.header)
        page.addRows(offline.adapter)
        var shownHistory: List<WatchProgress>? = null
        var shownRecentCloud: Boolean? = null
        var shownFavorites: List<Series>? = null
        return { _ ->
            val account = activity.phoneAccount
            val cloudSelected = activity.mineCloudHistorySelected
            // 登录态恢复后即可展示同一账号的磁盘快照，无需等待联网验证和下载。
            val cloudRows = if (cloudSelected) account.cloudRows() else emptyList()
            val cloudById = cloudRows.associateBy { it.series.id }
            val history = if (cloudSelected) cloudRows.map { cloud ->
                WatchProgress(cloud.series, cloud.episodeId, cloud.episodeIndex, cloud.position, cloud.duration,
                    cloud.duration > 0 && cloud.position >= cloud.duration, cloud.updatedAt)
            } else activity.phoneLibrary.history().take(30)
            val sourceChanged = shownRecentCloud != cloudSelected
            if (sourceChanged) {
                if (shownRecentCloud != null && strip.isShown && !restoreRecentScroll) {
                    recentWatchScrollX[displayedCloud] = strip.scrollX
                }
                displayedCloud = cloudSelected
                restoreRecentScroll = true
            }
            recentTabViews.forEachIndexed { index, (button, marker) ->
                val selected = recentTabs[index].first == cloudSelected
                button.isSelected = selected
                button.setTextColor(if (selected) PortraitStyle.text else PortraitStyle.muted)
                button.setTypeface(null, if (selected) Typeface.BOLD else Typeface.NORMAL)
                button.contentDescription = "${button.text}，${if (selected) "已选中" else "未选中"}"
                marker.visibility = if (selected) View.VISIBLE else View.INVISIBLE
            }
            clearRecent.visibility = if (!cloudSelected && history.isNotEmpty()) View.VISIBLE else View.INVISIBLE
            clearRecent.isEnabled = !cloudSelected && history.isNotEmpty()
            val problem = account.cloudHistoryError
            val fetching = account.cloudHistoryLoading
            strip.visibility = if (history.isEmpty()) View.GONE else View.VISIBLE
            emptyRecent.visibility = if (history.isEmpty()) View.VISIBLE else View.GONE
            recentHint.text = when {
                !cloudSelected -> "暂无最近观看"
                !account.signedIn && !account.cloudHistoryReady ->
                    if (account.isBusy) "" else "登录红果账号后查看云端记录"
                problem.isNotBlank() -> problem
                account.cloudHistoryReady -> "暂无云端记录"
                else -> ""
            }
            recentHint.visibility = if (recentHint.text.isNotEmpty()) View.VISIBLE else View.GONE
            recentAction.text = when {
                !account.signedIn -> "登录红果账号"
                problem.isNotBlank() -> "重新加载"
                else -> "刷新云端记录"
            }
            recentAction.visibility = if (cloudSelected && when {
                !account.signedIn -> !account.isBusy && !account.cloudHistoryReady
                else -> !fetching && (account.cloudHistoryReady || problem.isNotBlank())
            }) View.VISIBLE else View.GONE
            recentAction.isEnabled = if (account.signedIn) !fetching else !account.isBusy
            recentAction.alpha = if (recentAction.isEnabled) 1f else .5f
            if (shownHistory != history || sourceChanged) {
                val ids = history.map { it.series.id }.toSet()
                retainedCards.keys.filter { it !in ids }.forEach { id ->
                    retainedCards.remove(id)?.let { entry ->
                        activity.recyclePhoneCover(entry.card.image)
                        cards.removeView(entry.card)
                    }
                }
                history.forEachIndexed { index, watch ->
                    val entry = retainedCards.getOrPut(watch.series.id) { recentWatchCard(watch) }
                    if (cards.indexOfChild(entry.card) != index) {
                        cards.removeView(entry.card)
                        cards.addView(entry.card, index, lp(dp(96), -2).apply { rightMargin = dp(12) })
                    }
                    updateRecentWatchCard(entry, watch, cloudById[watch.series.id])
                }
                shownHistory = history
                shownRecentCloud = cloudSelected
                if (sourceChanged) strip.requestLayout()
            }
            val selectedTab = contentTabs.indexOf(activity.mineContentTab).coerceAtLeast(0)
            val offlineSelected = selectedTab == 2
            val reservationsSelected = selectedTab == 1
            val favorites = when {
                offlineSelected -> emptyList()
                reservationsSelected -> activity.phoneLibrary.reservations()
                else -> activity.phoneLibrary.availableFavorites()
            }
            updateStatus.text = activity.phoneFavoriteUpdateStatus
            // 刷新圈收起后，收藏和预约仍显示逐项检查进度与最终结果。
            updateStatus.visibility = if (!offlineSelected && favorites.isNotEmpty()) View.VISIBLE else View.GONE
            tabButtons.forEachIndexed { index, button ->
                val selected = index == selectedTab
                button.isSelected = selected
                if (button.tag != selected) {
                    button.tag = selected
                    // 下划线标签：选中项用正文色 + 加粗，未选中用弱化灰，不再有胶囊底色。
                    button.setTextColor(if (selected) PortraitStyle.text else PortraitStyle.muted)
                    button.setTypeface(null, if (selected) Typeface.BOLD else Typeface.NORMAL)
                }
                button.contentDescription = "${button.text}，${if (selected) "已选中" else "未选中"}"
            }
            // 下划线跟随选中项的实际位置与文字宽度。
            val selectedButton = tabButtons.getOrNull(selectedTab)
            val target = selectedButton?.let { "${it.left}:${it.width}" } ?: "0:0"
            if (indicator.tag != target) {
                indicator.tag = target
                // 首帧按钮还没测量（宽度为 0）时不立即定位，等按钮布局完成后再来一次，
                // 否则会把 0 当成最终结果，之后尺寸就绪也不会再更新。
                indicator.post {
                    val button = selectedButton ?: return@post
                    if (button.width > 0) {
                        val params = indicator.layoutParams as FrameLayout.LayoutParams
                        params.leftMargin = button.left
                        params.width = button.width
                        indicator.layoutParams = params
                        return@post
                    }
                    button.addOnLayoutChangeListener(object : View.OnLayoutChangeListener {
                        override fun onLayoutChange(
                            view: View, left: Int, top: Int, right: Int, bottom: Int,
                            oldLeft: Int, oldTop: Int, oldRight: Int, oldBottom: Int,
                        ) {
                            if (view.width <= 0) return
                            view.removeOnLayoutChangeListener(this)
                            val params = indicator.layoutParams as FrameLayout.LayoutParams
                            params.leftMargin = view.left
                            params.width = view.width
                            indicator.layoutParams = params
                            indicator.tag = "${view.left}:${view.width}"
                        }
                    })
                }
            }
            offline.update(offlineSelected)
            emptyFavorites.visibility = if (selectedTab == 0 && favorites.isEmpty()) View.VISIBLE else View.GONE
            emptyReservations.visibility = if (reservationsSelected && favorites.isEmpty()) View.VISIBLE else View.GONE
            if (shownFavorites != favorites) {
                favoritesAdapter.submitItems(favorites, false)
                shownFavorites = favorites
            }
        }
    }

    private class RecentWatchCard(val card: PortraitUi.PosterCard, val progress: ProgressBar,
        var watch: WatchProgress, var cloud: CloudProgress? = null)

    private fun recentWatchCard(watch: WatchProgress): RecentWatchCard {
        val card = PortraitUi.PosterCard(activity)
        card.title.textSize = 13f
        card.badge.textSize = 11f
        val progress = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000
            progressTintList = ColorStateList.valueOf(PortraitStyle.accent)
            progressBackgroundTintList = ColorStateList.valueOf(Color.argb(100, 255, 255, 255))
            visibility = View.GONE
        }
        card.poster.addView(progress, FrameLayout.LayoutParams(-1, dp(3), Gravity.BOTTOM).apply {
            leftMargin = dp(8); rightMargin = dp(8); bottomMargin = dp(7)
        })
        val entry = RecentWatchCard(card, progress, watch)
        card.setOnClickListener {
            activity.openDetailPhone(entry.watch.series, resume = entry.cloud != null, cover = card.image, cloud = entry.cloud)
        }
        card.setOnLongClickListener {
            val current = entry.watch
            val cloud = entry.cloud
            val menu = PopupMenu(PortraitStyle.popupContext(activity), card)
            menu.menu.add(0, 0, 0, "继续播放")
            if (cloud == null) menu.menu.add(0, 1, 1, "从最近观看中移除")
            menu.setOnMenuItemClickListener { item ->
                if (item.itemId == 0) activity.openDetailPhone(current.series, resume = true, cloud = cloud)
                else { activity.phoneLibrary.removeHistory(current.series.id); activity.renderPhoneTab() }
                true
            }
            menu.show()
            true
        }
        return entry
    }

    private fun updateRecentWatchCard(entry: RecentWatchCard, watch: WatchProgress, cloud: CloudProgress?) {
        val previous = entry.watch
        entry.watch = watch
        entry.cloud = cloud
        val card = entry.card
        card.image.transitionName = PosterSharedTransition.posterName(watch.series.id, source = if (cloud != null) "recent-cloud" else "recent")
        card.title.text = watch.series.title
        card.badge.text = when {
            cloud != null -> "云端 · 第 ${watch.episodeIndex + 1} 集"
            watch.completed -> "看完第 ${watch.episodeIndex + 1} 集"
            else -> "看到第 ${watch.episodeIndex + 1} 集"
        }
        card.contentDescription = "${watch.series.title}，${card.badge.text}"
        if (card.image.drawable == null) loadCover(card.image, watch.series.cover)
        else if (previous.series.cover != watch.series.cover) activity.updatePhoneCover(card.image, watch.series.cover)
        entry.progress.visibility = if (!watch.completed && watch.duration > 0) View.VISIBLE else View.GONE
        entry.progress.progress = if (watch.duration > 0) (watch.position * 1000 / watch.duration).toInt().coerceIn(0, 1000) else 0
    }

    fun favorites(page: PortraitListPage): (Boolean)->Unit {
        val body=column(); page.addBlock(body)
        body.addView(PortraitUi.pageTitle(activity, "收藏"), lp())
        val empty=PortraitUi.emptyState(activity, R.drawable.ic_phone_star, "还没有收藏", "在剧集页点「收藏」，或者长按海报，想看的就存下来。")
        body.addView(empty,lp())
        val adapter=PortraitUi.PosterGrid(activity,loadCover,{ series, cover -> activity.openDetailPhone(series, cover = cover) },null)
        page.addGrid(adapter)
        return { _ ->
            val items=activity.phoneLibrary.availableFavorites()
            empty.visibility=if(items.isEmpty()) View.VISIBLE else View.GONE
            adapter.submitItems(items,false)
        }
    }

    fun search(page: PortraitListPage, submit: (String) -> Unit): (Boolean) -> Unit {
        val body=column(); page.addBlock(body)
        var query = activity.phoneQueryText
        val title = listPageTitle(page, if (query.isBlank()) "热搜" else "“$query”")
        val horizontalPadding = title.paddingLeft
        body.addView(title, lp())
        val suggestions = column()
        val handler = Handler(Looper.getMainLooper())
        var pending: Runnable? = null
        var updatingInput = false
        val input = EditText(activity).apply {
            hint = "搜索${activity.phoneLibrary.contentType.label}"
            textSize = 15f
            setTextColor(PortraitStyle.text)
            setHintTextColor(PortraitStyle.muted)
            isSingleLine = true
            background = null
            setPadding(0, dp(11), dp(12), dp(11))
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            setText(activity.phoneSearchDraft)
        }
        fun search(value: String) {
            val clean = value.trim()
            if (clean.isBlank()) return
            if (clean.length > 80) {
                input.error = "搜索内容不能超过 80 个字"
                return
            }
            pending?.let { handler.removeCallbacks(it) }
            pending = null
            activity.cancelSearchSuggestions()
            suggestions.removeAllViews()
            (activity.getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as InputMethodManager)
                .hideSoftInputFromWindow(input.windowToken, 0)
            submit(clean)
        }
        val bar = row().apply { background = PortraitStyle.shape(activity, PortraitStyle.raised, radius = 12) }
        bar.addView(ImageView(activity).apply {
            setImageResource(R.drawable.ic_search)
            setColorFilter(PortraitStyle.muted)
            setPadding(dp(12), dp(12), dp(8), dp(12))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, lp(dp(40), dp(44)))
        bar.addView(input, lp(0, dp(44)).apply { weight = 1f })
        val clear = ImageView(activity).apply {
            setImageResource(R.drawable.ic_search_clear)
            setColorFilter(PortraitStyle.muted)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            background = PortraitStyle.selectable(activity, Color.TRANSPARENT, radius = 22)
            contentDescription = "清空搜索内容"
            isFocusable = true
            visibility = if (input.text.isEmpty()) View.INVISIBLE else View.VISIBLE
            setOnClickListener {
                input.text.clear()
                input.requestFocus()
                (activity.getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as InputMethodManager)
                    .showSoftInput(input, InputMethodManager.SHOW_IMPLICIT)
            }
        }
        bar.addView(clear, lp(dp(44), dp(44)))
        input.contentDescription = input.hint
        input.setOnEditorActionListener { _, action, event ->
            if (action == EditorInfo.IME_ACTION_SEARCH ||
                (event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)) {
                search(input.text.toString())
                true
            } else false
        }
        body.addView(bar, lp().apply { leftMargin = horizontalPadding; rightMargin = horizontalPadding; bottomMargin = dp(12) })
        body.addView(suggestions, lp())
        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                clear.visibility = if (s.isNullOrEmpty()) View.INVISIBLE else View.VISIBLE
                if (updatingInput) return
                pending?.let { handler.removeCallbacks(it) }
                pending = null
                activity.cancelSearchSuggestions()
                suggestions.removeAllViews()
                activity.phoneSearchDraft=s?.toString().orEmpty()
                val prefix = s?.toString()?.trim().orEmpty()
                if (prefix.isEmpty()) {
                    if (query.isNotBlank()) activity.clearPortraitSearch()
                    return
                }
                if (prefix == query) return
                val task = Runnable {
                    activity.loadPortraitSuggestions(prefix) { words ->
                        if (!input.isAttachedToWindow || input.text.toString().trim() != prefix) return@loadPortraitSuggestions
                        suggestions.removeAllViews()
                        val local = activity.phoneLibrary.searches().map { it.query }.filter { it.contains(prefix, ignoreCase = true) }
                        (words + local).distinct().take(8).forEach { word ->
                            suggestions.addView(text(word, 14f).apply {
                                setPadding(horizontalPadding, dp(13), horizontalPadding, dp(13))
                                background = PortraitStyle.selectable(activity, Color.TRANSPARENT)
                                setOnClickListener { search(word) }
                            }, lp())
                        }
                    }
                }
                pending = task
                handler.postDelayed(task, 300)
            }
            override fun afterTextChanged(s: Editable?) = Unit
        })
        input.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = Unit
            override fun onViewDetachedFromWindow(v: View) { pending?.let { handler.removeCallbacks(it) }; activity.cancelSearchSuggestions() }
        })
        val results=column()
        body.addView(results,lp())
        val errorBody=column()
        results.addView(errorBody,lp())
        val empty=PortraitUi.emptyHint(activity,"").apply {
            setPadding(horizontalPadding, paddingTop, horizontalPadding, paddingBottom)
        }
        results.addView(empty,lp())
        val adapter=PortraitUi.PosterGrid(activity,loadCover,{ series, cover -> activity.openDetailPhone(series, cover = cover) },
            { activity.loadMorePhone() })
        page.addGrid(adapter)
        val hotBody=column()
        page.addBlock(hotBody)
        val updateHotSearch=renderHotSearch(page,hotBody,horizontalPadding,::search)
        val historyBody=column()
        page.addBlock(historyBody)
        var shownError=""
        var shownHistory: List<String>?=null
        // 搜索与热搜共用原输入框，清空时只切换下方内容，避免焦点与输入法连接丢失。
        return { _ ->
            query=activity.phoneQueryText
            title.text=if(query.isBlank()) "热搜" else "“$query”"
            val draft=activity.phoneSearchDraft
            if(input.text.toString()!=draft) {
                updatingInput=true
                try {
                    input.setText(draft)
                    input.setSelection(input.text.length)
                } finally {
                    updatingInput=false
                }
            }
            val searching=query.isNotBlank()
            results.visibility=if(searching) View.VISIBLE else View.GONE
            val items=if(searching) activity.catalog else emptyList()
            val error=if(searching) activity.phoneSearchErrorPhone else ""
            if(shownError!=error) {
                shownError=error
                errorBody.removeAllViews()
                if(error.isNotBlank()) errorBody.addView(PortraitUi.messageBlock(activity,error) { submit(query) }.apply {
                    setPadding(horizontalPadding, paddingTop, horizontalPadding, paddingBottom)
                },lp())
            }
            empty.text=if(activity.phoneSearchActive) "正在搜索…"
                else "没有找到“$query”相关的${activity.phoneLibrary.contentType.label}，换个词试试"
            empty.visibility=if(items.isEmpty() && error.isBlank()) View.VISIBLE else View.GONE
            adapter.submitItems(items,searching && activity.hasMore && !activity.phoneSearchActive && error.isBlank())
            updateHotSearch(!searching)
            historyBody.visibility=if(searching) View.GONE else View.VISIBLE
            val history=if(searching) emptyList() else activity.phoneLibrary.searches().take(12).map { it.query }
            if(shownHistory!=history) {
                shownHistory=history
                historyBody.removeAllViews()
                if(history.isNotEmpty()) {
                    section(historyBody,"搜索历史",horizontalPadding)
                    history.forEach { recent ->
                        historyBody.addView(text(recent,14f).apply {
                            setPadding(horizontalPadding,dp(13),horizontalPadding,dp(13))
                            background=PortraitStyle.selectable(activity,Color.TRANSPARENT)
                            setOnClickListener { search(recent) }
                        },lp())
                    }
                }
            }
        }
    }

    /** 缓存首帧、联网刷新及切榜共用网格，只提交剧集差异。 */
    private fun renderHotSearch(page: PortraitListPage,body: LinearLayout,horizontalPadding: Int,search: (String)->Unit): (Boolean)->Unit {
        val loading=PortraitUi.emptyHint(activity,"正在加载热搜…").apply {
            setPadding(horizontalPadding, paddingTop, horizontalPadding, paddingBottom)
        }
        body.addView(loading,lp())
        val errorBody=column()
        body.addView(errorBody,lp())
        fun grid(ranked: Boolean): PortraitUi.PosterGrid {
            val adapter=PortraitUi.PosterGrid(activity,loadCover,{ series, cover -> activity.openDetailPhone(series, cover = cover) },null,ranked=ranked)
            page.addGrid(adapter)
            return adapter
        }
        val guesses=column()
        section(guesses,"猜你想搜",horizontalPadding)
        page.addBlock(guesses)
        val guessesAdapter=grid(false)
        val boards=column()
        val strip=HorizontalScrollView(activity).apply { isHorizontalScrollBarEnabled=false }
        val choices=row().apply { setPadding(horizontalPadding,dp(12),horizontalPadding,dp(8)) }
        strip.addView(choices)
        boards.addView(strip,lp())
        page.addBlock(boards)
        val boardAdapter=grid(true)
        val topics=column()
        page.addBlock(topics)
        val chips=linkedMapOf<String,TextView>()
        var shownBoards=emptyList<String>()
        var shownSelected=""
        var shownTopics: List<HotSearchTopic>?=null
        var shownError=""
        return { visible ->
            body.visibility=if(visible) View.VISIBLE else View.GONE
            topics.visibility=if(visible) View.VISIBLE else View.GONE
            val hot=activity.hotSearchPhone.takeIf { visible }
            loading.visibility=if(visible && activity.hotSearchLoadingPhone && hot==null) View.VISIBLE else View.GONE
            val error=if(visible) activity.hotSearchErrorPhone else ""
            if(shownError!=error) {
                shownError=error
                errorBody.removeAllViews()
                if(error.isNotBlank()) errorBody.addView(PortraitUi.messageBlock(activity,error,activity::retryHotSearchPhone).apply {
                    setPadding(horizontalPadding, paddingTop, horizontalPadding, paddingBottom)
                },lp())
            }
            val guessItems=hot?.guesses.orEmpty().map { it.series }
            guesses.visibility=if(guessItems.isEmpty()) View.GONE else View.VISIBLE
            guessesAdapter.submitItems(guessItems,false)
            val availableBoards=hot?.boards.orEmpty()
            boards.visibility=if(availableBoards.isEmpty()) View.GONE else View.VISIBLE
            val selected=availableBoards.firstOrNull { it.name==activity.phoneHotBoardName } ?: availableBoards.firstOrNull()
            val names=availableBoards.map { it.name }
            val rebuilt=names!=shownBoards
            if(rebuilt) {
                shownBoards=names
                choices.removeAllViews(); chips.clear()
                names.forEach { name ->
                    val chip=text(name,13f).apply {
                        gravity=Gravity.CENTER; setPadding(dp(14),dp(9),dp(14),dp(9))
                        setOnClickListener { activity.chooseHotBoardPhone(name) }
                    }
                    chips[name]=chip
                    choices.addView(chip,lp(-2,-2).apply { rightMargin=dp(6) })
                }
            }
            val selectedName=selected?.name.orEmpty()
            if(rebuilt || shownSelected!=selectedName) {
                shownSelected=selectedName
                chips.forEach { (name,chip) ->
                    val on=name==selectedName
                    chip.setTextColor(if(on) PortraitStyle.onChipSelected else PortraitStyle.text)
                    chip.background=PortraitStyle.selectable(activity,if(on) PortraitStyle.chipSelected else PortraitStyle.raised,radius=20)
                    chip.isSelected=on
                }
                strip.post { chips[shownSelected]?.let { strip.scrollTo((it.left-strip.width/2+it.width/2).coerceAtLeast(0),0) } }
            }
            val items=selected?.items.orEmpty().map { it.series }
            boardAdapter.submitItems(items,false)
            val nextTopics=selected?.topics.orEmpty()
            if(shownTopics!=nextTopics) {
                shownTopics=nextTopics
                topics.removeAllViews()
                nextTopics.forEachIndexed { index,topic ->
                    val line=row().apply {
                        setPadding(horizontalPadding,dp(14),horizontalPadding,dp(14))
                        background=PortraitStyle.selectable(activity,Color.TRANSPARENT)
                        setOnClickListener { search(topic.query) }
                        contentDescription="第 ${index+1} 名，${topic.title}，${topic.heat}"
                    }
                    line.addView(text("${index+1}",15f,PortraitStyle.accent),lp(dp(28),-2))
                    line.addView(text(topic.title,14f),lp(0,-2).apply { weight=1f })
                    if(topic.heat.isNotBlank()) line.addView(text(topic.heat,12f,PortraitStyle.muted),lp(-2,-2))
                    topics.addView(line,lp())
                }
            }
        }
    }
}
