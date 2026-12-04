// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.core

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URI
import java.net.URLDecoder

/** 搜索页的作品榜、热点话题榜和猜你想搜，分组以服务端目录为准。 */
data class HotSearchItem(val series: Series, val position: Int)
data class HotSearchTopic(val title: String, val query: String, val heat: String)
data class HotSearchBoard(val name: String, val items: List<HotSearchItem>, val topics: List<HotSearchTopic>)
data class HotSearchPage(val guesses: List<HotSearchItem>, val boards: List<HotSearchBoard>)
data class MobileRankBoard(
    val id: String, val name: String, val selected: Boolean,
    val panelSelectedItems: String = "", val backgroundSelectedItems: String = "",
)
data class MobileRankContent(val id: String, val name: String, val selected: Boolean, val boards: List<MobileRankBoard>)
/** 官方动态单元、榜单版本和默认筛选共同组成分页上下文，不跨进程保存。 */
data class MobileRankContext(
    val cellId: String, val rankVersion: String = "",
    val panelSelectedItems: String = "", val backgroundSelectedItems: String = "",
    val accountGeneration: Long = 0,
)
/** 游标仅可续接所属内容和榜单，记录已展示 ID，避免平台分页重复返回。 */
data class MobileRankCursor(
    val contentId: String, val boardId: String, val offset: Int, val sessionId: String, val seen: List<String>,
    val context: MobileRankContext? = null,
)
data class MobileRankPage(val contents: List<MobileRankContent>, val contentId: String, val boardId: String,
    val items: List<Series>, val cursor: MobileRankCursor?, val context: MobileRankContext? = null)

internal object MobileDiscoveryParser {
    private val idPattern = Regex("[0-9]{1,30}")
    private fun hotItems(rows: JSONArray?): List<HotSearchItem> = rows?.objects().orEmpty().mapNotNull { row ->
        val id = row.str("series_id")
        val title = seriesTitle(row.str("title"))
        if (id == "0" || !idPattern.matches(id) || title.isBlank()) return@mapNotNull null
        val count = row.optInt("episode_cnt")
        val badge = row.str("card_tips").ifBlank { row.str("rec_text") }.ifBlank { if (count > 0) "全 $count 集" else "" }
        Series(id, title, cleanUrl(row.str("cover")), badge = badge)
    }.distinctBy { it.id }.mapIndexed { index, series -> HotSearchItem(series, index + 1) }

    fun hot(root: JSONObject): HotSearchPage {
        val guesses = mutableListOf<HotSearchItem>()
        val boards = mutableListOf<HotSearchBoard>()
        for (cell in root.optJSONArray("data")?.objects().orEmpty()) {
            val raw = cell.opt("lynx_data")
            val cells = when (raw) {
                is JSONArray -> raw
                is String -> if (raw.isBlank()) continue else JSONArray(raw)
                else -> continue
            }
            for (row in cells.objects()) {
                guesses += hotItems(row.optJSONArray("video_data"))
                for (board in row.optJSONArray("cell_data")?.objects().orEmpty()) {
                    val items = hotItems(board.optJSONArray("video_data"))
                    val topics = board.optJSONArray("video_topic")?.objects().orEmpty().mapNotNull { topic ->
                        val title = seriesTitle(topic.str("title"))
                        if (title.isBlank()) return@mapNotNull null
                        val query = runCatching { URI(topic.str("url")).rawQuery.orEmpty().split('&')
                            .firstOrNull { it.substringBefore('=') == "directQueryWord" }
                            ?.substringAfter('=')?.let { URLDecoder.decode(it, "UTF-8") } }.getOrNull().orEmpty()
                        HotSearchTopic(title, query.ifBlank { title }, topic.optJSONArray("secondary_info_list")?.optJSONObject(0)?.str("content").orEmpty())
                    }
                    if (items.isNotEmpty() || topics.isNotEmpty()) boards += HotSearchBoard(board.str("cell_name").ifBlank { "热搜榜" }, items, topics)
                }
            }
        }
        if (guesses.isEmpty() && boards.isEmpty()) throw IOException("暂时没有热搜数据，请稍后重试")
        return HotSearchPage(guesses.distinctBy { it.series.id }, boards.distinctBy { it.name })
    }

    /** 榜单目录保留两级入口；额外面板与历史筛选沿用官方默认选项。 */
    internal fun rankContents(cell: JSONObject): List<MobileRankContent> =
        selectorItems(cell.optJSONObject("cell_selector")).mapNotNull { item ->
            val id = item.str("selector_item_id")
            val boards = selectorItems(item.optJSONObject("sub_cell_selector")).mapNotNull board@ { board ->
                val boardId = board.str("selector_item_id").takeIf { it.isNotBlank() } ?: return@board null
                MobileRankBoard(boardId, board.str("show_name"), board.optBoolean("is_selected"),
                    defaultSelection(board.optJSONObject("panel_selector"), fallbackToFirst = true),
                    defaultSelection(board.optJSONObject("background_selector")))
            }
            if (id.isBlank() || boards.isEmpty() || item.str("show_name").contains("演员")) null
            else MobileRankContent(id, item.str("show_name"), item.optBoolean("is_selected"), boards)
        }

    private fun selectorItems(selector: JSONObject?): List<JSONObject> {
        val outer = selector?.optJSONObject("outer_row")?.optJSONArray("items")?.objects().orEmpty()
        return outer.ifEmpty { selector?.optJSONArray("inner_rows")?.objects().orEmpty()
            .flatMap { it.optJSONArray("items")?.objects().orEmpty() } }.distinctBy { it.str("selector_item_id") }
    }

    private fun defaultSelection(selector: JSONObject?, fallbackToFirst: Boolean = false): String {
        val rows = selector?.optJSONArray("inner_rows")?.objects().orEmpty()
            .flatMap { it.optJSONArray("items")?.objects().orEmpty() }
        val selected = rows.filter { it.optBoolean("is_selected") }
        // 官方面板没有选中项时取首项；榜单历史没有选中项时保持空值，由服务端决定。
        return selected.ifEmpty { if (fallbackToFirst) rows.take(1) else emptyList() }
            .map { it.str("selector_item_id") }.filter { it.isNotBlank() }.distinct().joinToString(",")
    }

    fun rank(
        root: JSONObject, requestedContent: String, requestedBoard: String, previous: MobileRankCursor?,
        directory: MobileRankPage? = null, requestContext: MobileRankContext? = null,
    ): MobileRankPage {
        val planCells = root.optJSONArray("data")?.objects()
        val data = if (planCells != null) root else root.optJSONObject("data")
            ?: throw IOException("排行榜数据暂不可用")
        val cell = if (planCells != null) {
            planCells.firstOrNull { it.optInt("show_type") == 505 && it.has("cell_selector") }
                ?: planCells.firstOrNull { it.has("cell_selector") }
        } else data.optJSONObject("cell_view")
        if (cell == null) throw IOException("排行榜目录暂不可用")
        val incoming = rankContents(cell)
        val contents = incoming.ifEmpty { directory?.contents.orEmpty() }
        val selectedContent = incoming.firstOrNull { it.selected }
            ?: contents.firstOrNull { it.id == requestedContent } ?: contents.firstOrNull()
        val content = selectedContent?.id ?: requestedContent.ifBlank { "all" }
        val selectedBoard = selectedContent?.boards?.firstOrNull { incoming.isNotEmpty() && it.selected }
            ?: selectedContent?.boards?.firstOrNull { it.id == requestedBoard }
            ?: selectedContent?.boards?.firstOrNull { it.selected } ?: selectedContent?.boards?.firstOrNull()
        val board = selectedBoard?.id ?: requestedBoard
        if (previous != null && (content != previous.contentId || board != previous.boardId)) {
            throw IOException("榜单已切换，请下拉刷新")
        }
        val oldContext = previous?.context ?: requestContext ?: directory?.context
        val cellId = cell.str("cell_id").takeUnless { it.isBlank() || it == "0" }
            ?: cell.str("cell_id_str").takeUnless { it.isBlank() || it == "0" }
            ?: oldContext?.cellId.orEmpty()
        if (!idPattern.matches(cellId) || cellId == "0") throw IOException("排行榜会话已失效，请下拉刷新")
        val sameSelection = previous != null && content == previous.contentId && board == previous.boardId
        // 官方把空版本视为清除；推荐榜通常不返回版本，不能继承此前的月榜版本。
        val rankVersion = if (planCells != null) cell.str("rank_version") else data.str("rank_version")
        val context = MobileRankContext(cellId, rankVersion,
            selectedBoard?.panelSelectedItems ?: (if (sameSelection) oldContext?.panelSelectedItems.orEmpty() else ""),
            selectedBoard?.backgroundSelectedItems ?: (if (sameSelection) oldContext?.backgroundSelectedItems.orEmpty() else ""))
        // 官方每个榜单卡片只取首条作品，并按卡片类型排除人物、推荐模块等内容。
        val items = cell.optJSONArray("cell_data")?.objects().orEmpty().mapNotNull { card ->
            if (card.optInt("show_type") !in setOf(505, 526, 649)) return@mapNotNull null
            val row = card.optJSONArray("video_data")?.optJSONObject(0) ?: return@mapNotNull null
            val id = row.str("series_id"); val title = seriesTitle(row.str("title"))
            if (id == "0" || !idPattern.matches(id) || title.isBlank()) return@mapNotNull null
            val count = row.optInt("episode_cnt")
            val info = row.optJSONArray("secondary_info_list")?.objects().orEmpty()
                .map { it.str("content") }.filter { it.isNotBlank() }.joinToString(" · ")
            Series(id, title, cleanUrl(row.str("cover")), row.str("video_desc"),
                row.optJSONObject("rec_text_item")?.str("RecommendText").orEmpty()
                    .ifBlank { info }.ifBlank { if (count > 0) "$count 集" else "" },
                release = ReleaseSchedule.fromSeries(row), contentType = row.optInt("content_type"),
                seasonIndex = row.optInt("season_index").coerceAtLeast(0))
        }.distinctBy { it.id }
        // plan 的分页字段在榜单单元内；cell/change 的分页字段在 data 内。
        val pagination = if (planCells != null) cell else data
        val offset = pagination.optInt("next_offset")
        val seen = (previous?.seen.orEmpty() + items.map { it.id }).distinct()
        val next = if (pagination.optBoolean("has_more") && items.isNotEmpty() && offset > (previous?.offset ?: 0) &&
            seen.size > previous?.seen.orEmpty().size && seen.size < 2000) {
            MobileRankCursor(content, board, offset,
                pagination.str("session_id").ifBlank { previous?.sessionId.orEmpty() }, seen, context)
        } else null
        val resolvedContents = contents.map { entry ->
            entry.copy(selected = entry.id == content, boards = if (entry.id == content) {
                entry.boards.map { it.copy(selected = it.id == board) }
            } else entry.boards)
        }
        return MobileRankPage(resolvedContents, content, board, items, next, context)
    }
}
