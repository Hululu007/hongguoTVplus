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

/** 保留服务端的推荐组及过滤信息；作品 ID 和推荐组 ID 不能互相替代。 */
data class RecommendationMaterial(
    val seriesId: String,
    val groupId: String = "",
    val recFilterInfo: String = "",
) {
    val filterId get() = groupId

    fun toJson(): JSONObject = JSONObject().put("series_id", seriesId).put("recommend_group_id", groupId)
        .apply { if (recFilterInfo.isNotBlank()) put("rec_filter_info", JSONObject(recFilterInfo)) }

    companion object {
        // 官方 VideoFeedFiterIdsCountConfig 的默认消费记录窗口。
        const val CONSUMED_RECORD_COUNT = 20

        fun fromSeries(series: Series): RecommendationMaterial = series.recommendation ?: RecommendationMaterial(series.id)

        fun fromJson(value: JSONObject): RecommendationMaterial? {
            val id = value.str("series_id")
            if (!id.matches(Regex("[0-9]{1,30}")) || id == "0") return null
            val info = value.optJSONObject("rec_filter_info")
            // 官方按字符串透传推荐组，不要求它能转换成 Long。
            val group = value.str("recommend_group_id")
            return RecommendationMaterial(id, group, info?.toString().orEmpty())
        }
    }
}

/** 单次请求的不可变现场；会话跨页面复用，材料来自当前频道，可选曝光字段遵循官方开关。 */
data class RecommendationRequestContext(
    val sessionUuid: String,
    val screenWidthPx: Int,
    val videoTabColdStart: Boolean = false,
    val firstVideoFeedRequest: Boolean = false,
    val firstAppLaunch: Boolean = false,
    val materials: List<RecommendationMaterial> = emptyList(),
    val latestImpressionGids: List<String> = emptyList(),
    val firstScreenImpressionGids: List<Long> = emptyList(),
    // 官方 VideoFeedBottomBarFilterConfig 默认关闭，仅其推荐频道实验支路追加未渲染单元。
    val mergeResponseFilterInfos: Boolean = false,
    /** 本机请求归属检查，不作为官方接口参数发送。 */
    val accountKey: String? = null,
) {
    val filterIds: Set<String> get() = materials.mapNotNullTo(linkedSetOf()) {
        it.filterId.takeIf(String::isNotBlank)
    }

    fun appendTo(values: MutableMap<String, String>, refresh: Boolean, initial: Boolean,
        cellRequest: Boolean = false, serverFilterInfos: List<String> = emptyList()) {
        values["session_uuid"] = sessionUuid
        if (screenWidthPx > 0) values["screen_width_px"] = screenWidthPx.toString()
        values["bottom_tab_type"] = "7"
        if (initial) {
            values["video_tab_cold_start"] = if (videoTabColdStart) "1" else "0"
        }
        if (!cellRequest && firstVideoFeedRequest) values["is_video_feed_tab_first_request_cold_start"] = "true"
        // cold_start_session 表示首次安装启动，不能把每次杀进程重开都当成新用户。
        if (firstAppLaunch && (!cellRequest || values["offset"] == "0")) values["cold_start_session"] = "1"
        // 对齐 j24.d1.e：额外响应模型合并只用于推荐频道且受实验开关控制。
        val supplemental = if (mergeResponseFilterInfos && values["tab_type"] == "16") serverFilterInfos else emptyList()
        val infos = (materials.map { it.recFilterInfo } + supplemental)
            .filter(String::isNotBlank).map { JSONObject(it) }.distinctBy { it.toString() }
        if (infos.isNotEmpty()) values["rec_filter_info_list"] = JSONArray(infos).toString()
        if (cellRequest) values["first_screen_impression_gids"] = JSONArray(firstScreenImpressionGids).toString()
        if (refresh) {
            val action = JSONObject().put("refresh_type", 2).put("has_active_refresh", false)
            if (cellRequest) action.put("first_screen_impression_gids", JSONArray(firstScreenImpressionGids))
            // 官方 wi5.n.d：仅单列 cell 请求按频道、模板带近期曝光，tab 模型没有对应赋值。
            if (cellRequest && (values["tab_type"] in setOf("16", "39") || values["client_template"] == "7")) {
                action.put("latest_impression_gids", latestImpressionGids.joinToString(","))
            }
            values["refresh_action_info"] = action.toString()
        }
    }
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
    val firstScreenImpressionGids: List<Long> = emptyList(),
    val recFilterInfos: List<String> = emptyList(),
    /** 仅在本进程内使用，防止登录、退出或换号后复用其他身份的服务端游标。 */
    val accountGeneration: Long? = null,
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

    private fun filterInfo(row: JSONObject): JSONObject? {
        val sources = listOf(row.opt("rec_filter_info"), row.optJSONObject("cell_extra_data")?.opt("rec_filter_info"))
        for (raw in sources) {
            val info = when (raw) {
                is JSONObject -> raw
                is String -> runCatching { JSONObject(raw) }.getOrNull()
                else -> null
            }
            if (info != null) return info
        }
        return null
    }

    private fun collectFilterInfos(cells: List<JSONObject>, depth: Int = 0): List<String> {
        if (depth > 12) return emptyList()
        return cells.flatMap { cell ->
            listOfNotNull(filterInfo(cell)?.toString()) + collectFilterInfos(rows(cell.opt("cell_data")), depth + 1)
        }.distinct()
    }

    private fun withMaterial(item: Series, vararg rows: JSONObject): Series {
        var group = ""
        var info: JSONObject? = null
        for (row in rows) {
            if (group.isBlank()) group = row.str("recommend_group_id")
            if (info == null) info = filterInfo(row)
        }
        val value = JSONObject().put("series_id", item.id).put("recommend_group_id", group)
        if (info != null) value.put("rec_filter_info", info)
        return item.copy(recommendation = RecommendationMaterial.fromJson(value))
    }

    private fun collect(cell: JSONObject, out: MutableList<Series>, depth: Int = 0,
        ancestors: List<JSONObject> = emptyList()) {
        if (depth > 12) return
        for (video in rows(cell.opt("video_data"))) {
            val detail = video.optJSONObject("video_detail") ?: video
            val item = series(detail, video)
            if (item != null) out.add(withMaterial(item, detail, video, cell, *ancestors.toTypedArray()))
            for (child in rows(detail.opt("video_detail_list"))) {
                val nested = series(child)
                if (nested != null) out.add(withMaterial(nested, child, detail, video, cell, *ancestors.toTypedArray()))
            }
        }
        val detail = cell.optJSONObject("video_detail")
        if (detail != null) {
            val item = series(detail, cell)
            if (item != null) out.add(withMaterial(item, detail, cell, *ancestors.toTypedArray()))
            for (child in rows(detail.opt("video_detail_list"))) {
                val nested = series(child)
                if (nested != null) out.add(withMaterial(nested, child, detail, cell, *ancestors.toTypedArray()))
            }
        }
        for (book in rows(cell.opt("book_data"))) {
            val id = book.str("book_id")
            val title = seriesTitle(book.str("book_name"))
            if (id == "0" || !id.matches(Regex("[0-9]{1,30}")) || title.isBlank()) continue
            val count = book.optInt("serial_count", 0)
            val item = Series(id, title, cleanUrl(book.str("thumb_url")), book.str("abstract"),
                if (count > 0) "全 $count 集" else "")
            out.add(withMaterial(item, book, cell, *ancestors.toTypedArray()))
        }
        for (child in rows(cell.opt("cell_data"))) collect(child, out, depth + 1, listOf(cell) + ancestors)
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
            // 官方只在 video_episode 外层页采集前九个首屏组；当前三个单列频道不伪造该基线。
            recFilterInfos = collectFilterInfos(cells),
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
        val cells = listOfNotNull(data.optJSONObject("cell_view")) + rows(data.opt("cell_view_list"))
        for (cell in cells) collect(cell, items)
        val offset = data.optLong("next_offset", 0L)
        // 官方直接写回响应会话，空字符串也会清除旧会话；has_more 独立于偏移是否增长。
        val context = previous.copy(offset = offset, sessionId = data.str("session_id"),
            recFilterInfos = collectFilterInfos(cells))
        val cursor = if (data.optBoolean("has_more", false)) context else null
        val unique = items.distinctBy(Series::id)
        val diagnostic = "tab=${previous.channel.tabType} change=${cells.isNotEmpty()} cells=${cells.size} " +
            "parsed=${unique.size} hasMore=${data.optBoolean("has_more", false)} offset=${previous.offset} next=$offset"
        return RecommendationPage(unique, cursor, diagnostic, context)
    }
}
