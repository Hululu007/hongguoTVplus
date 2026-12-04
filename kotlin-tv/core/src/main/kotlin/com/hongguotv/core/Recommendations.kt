// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.core

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

/** 官方 BookstoreTabType 的单列视频频道；与双列片库频道独立。 */
enum class HomeFeedChannel(val label: String, val tabType: Int) {
    COMIC("漫剧", 36),
    HUMAN("真人剧", 39),
    RECOMMEND("推荐", 16);
}

/** 每个频道持有自己的书城单元、计划、会话及服务端分页位置。 */
data class RecommendationCursor(
    val cellId: String,
    val sessionId: String,
    val showType: String,
    val clientTemplate: String = "",
    val offset: Long = 0L,
    val channel: HomeFeedChannel = HomeFeedChannel.RECOMMEND,
    val planId: String = "",
    val versionTag: String = "",
    val tabVersion: String = "",
    val bottomUnlimited: Boolean = true,
    val tabOffset: Long = 0L,
    val npsInsertRankJson: String = "",
)
data class RecommendationPage(
    val items: List<Series>,
    val cursor: RecommendationCursor?,
    val diagnostic: String = "",
    /** 末页仍保留刷新所需的书城单元上下文；cursor 仅表示是否还能续页。 */
    val context: RecommendationCursor? = cursor,
)

/** 解析官方 bookmall/tab 和 cell/change 中当前单列视频频道的数据。 */
internal object RecommendationParser {
    private fun rows(value: Any?): List<JSONObject> {
        return when (value) {
            is JSONArray -> value.objects()
            is JSONObject -> listOf(value)
            else -> emptyList()
        }
    }

    private fun series(row: JSONObject, fallback: JSONObject = row): Series? {
        var id = row.str("series_id_str")
        if (id.isBlank()) id = row.str("series_id")
        if (id.isBlank()) id = fallback.str("series_id_str")
        if (id.isBlank()) id = fallback.str("series_id")
        var name = row.str("series_title")
        if (name.isBlank()) name = row.str("title")
        if (name.isBlank()) name = fallback.str("title")
        val title = seriesTitle(name)
        if (id == "0" || !id.matches(Regex("[0-9]{1,30}")) || title.isBlank()) return null
        var count = row.optInt("episode_cnt", 0)
        if (count <= 0) count = row.optJSONArray("video_list")?.length() ?: 0
        return Series(id, title, cleanUrl(row.str("series_cover")), row.str("series_intro"),
            if (count > 0) "全 $count 集" else "")
    }

    private fun collect(cell: JSONObject, out: MutableList<Series>, depth: Int = 0) {
        if (depth > 12) return
        for (video in rows(cell.opt("video_data"))) {
            val detail = video.optJSONObject("video_detail") ?: video
            val item = series(detail, video)
            if (item != null) out.add(item)
            for (child in rows(detail.opt("video_detail_list"))) {
                val nested = series(child)
                if (nested != null) out.add(nested)
            }
        }
        for (detail in rows(cell.optJSONObject("video_detail")?.opt("video_detail_list"))) {
            val item = series(detail)
            if (item != null) out.add(item)
        }
        for (book in rows(cell.opt("book_data"))) {
            val id = book.str("book_id")
            val title = seriesTitle(book.str("book_name"))
            if (id == "0" || !id.matches(Regex("[0-9]{1,30}")) || title.isBlank()) continue
            val count = book.optInt("serial_count", 0)
            out.add(Series(id, title, cleanUrl(book.str("thumb_url")), book.str("abstract"),
                if (count > 0) "全 $count 集" else ""))
        }
        for (child in rows(cell.opt("cell_data"))) collect(child, out, depth + 1)
    }

    fun initial(root: JSONObject, channel: HomeFeedChannel = HomeFeedChannel.RECOMMEND): RecommendationPage {
        val data = root.optJSONObject("data") ?: throw IOException("${channel.label}频道数据暂不可用")
        val tabs = rows(data.opt("tab_item"))
        var selected: JSONObject? = null
        if (data.has("tab_index")) {
            selected = tabs.getOrNull(data.optInt("tab_index", 0))
        } else {
            for (tab in tabs) {
                if (tab.optInt("tab_type") == channel.tabType) {
                    selected = tab
                    break
                }
            }
        }
        val tab = selected ?: throw IOException("接口未返回${channel.label}频道，请稍后重试")
        if (tab.optInt("tab_type") != channel.tabType) throw IOException("响应频道与${channel.label}不一致")
        val cells = rows(tab.opt("cell_data"))
        val items = mutableListOf<Series>()
        var continuation: JSONObject? = null
        for (cell in cells) {
            val previousSize = items.size
            collect(cell, items)
            var id = cell.str("cell_id_str")
            if (id.isBlank()) id = cell.str("cell_id")
            if (id.isBlank() || id == "0" || cell.optInt("show_type") <= 0) continue
            val feedCell = cell.optInt("show_type") == 407
            if (continuation == null && (feedCell || items.size > previousSize) ||
                feedCell && continuation?.optInt("show_type") != 407) {
                continuation = cell
            }
        }
        val cell = continuation
        var id = cell?.str("cell_id_str").orEmpty()
        if (id.isBlank()) id = cell?.str("cell_id").orEmpty()
        var plan = tab.str("bookstore_id")
        if (plan.isBlank()) plan = tab.str("plan_id")
        val context = RecommendationCursor(
            cellId = if (id.isBlank()) "0" else id,
            sessionId = tab.str("session_id"),
            showType = cell?.str("show_type").orEmpty(),
            clientTemplate = tab.str("client_template"),
            // VideoTabVMModel 的单列 cell 偏移独立于 BookMallTabData.nextOffset，首屏后从 0 起步。
            offset = 0L,
            channel = channel,
            planId = plan,
            versionTag = tab.str("version_tag"),
            tabVersion = tab.str("tab_version"),
            bottomUnlimited = tab.optBoolean("bottom_unlimited", false),
            tabOffset = tab.optLong("next_offset", 0L),
            npsInsertRankJson = tab.optJSONObject("nps_insert_rank")?.toString().orEmpty(),
        )
        val cursor = if (context.bottomUnlimited || tab.optBoolean("has_more", false)) context else null
        val unique = items.distinctBy(Series::id)
        val diagnostic = "tab=${channel.tabType} cells=${cells.size} parsed=${unique.size} " +
            "cellChange=${context.bottomUnlimited} continuation=${cursor != null}"
        return RecommendationPage(unique, cursor, diagnostic, context)
    }

    fun next(root: JSONObject, previous: RecommendationCursor): RecommendationPage {
        val data = root.optJSONObject("data") ?: throw IOException("${previous.channel.label}分页数据暂不可用")
        val items = mutableListOf<Series>()
        val cell = data.optJSONObject("cell_view")
        if (cell != null) collect(cell, items)
        val offset = data.optLong("next_offset", 0L)
        // 官方直接写回响应会话，空字符串也会清除旧会话；has_more 独立于偏移是否增长。
        val context = previous.copy(offset = offset, sessionId = data.str("session_id"))
        val cursor = if (data.optBoolean("has_more", false)) context else null
        val unique = items.distinctBy(Series::id)
        val diagnostic = "tab=${previous.channel.tabType} change=${cell != null} cells=${rows(cell?.opt("cell_data")).size} " +
            "parsed=${unique.size} hasMore=${data.optBoolean("has_more", false)} offset=${previous.offset} next=$offset"
        return RecommendationPage(unique, cursor, diagnostic, context)
    }
}
