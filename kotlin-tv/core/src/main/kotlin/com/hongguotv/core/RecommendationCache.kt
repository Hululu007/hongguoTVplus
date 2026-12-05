// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.core

import org.json.JSONArray
import org.json.JSONObject

/** 对齐 FeedTabDataStrategyAgency.g：按推荐项身份维护本页消费队列，不落盘、不按作品编号合并。 */
class RecommendationConsumption {
    private val entries = ArrayDeque<Series>()

    fun record(series: Series) {
        if (entries.any { it === series }) return
        if (entries.size >= RecommendationMaterial.CONSUMED_RECORD_COUNT) entries.removeFirst()
        entries.addLast(series)
    }

    fun materials(pending: List<Series>): List<RecommendationMaterial> =
        (entries.toList() + pending).map(RecommendationMaterial::fromSeries)
}

/** 官方落地缓存保存下一条推荐及所属频道信息，消费队列与已展示列表不随缓存恢复。 */
data class RecommendationLandingSnapshot(
    val item: Series,
    val context: RecommendationCursor,
    val hasMore: Boolean,
    val savedAt: Long,
) {
    // 单列默认首屏交付缓存后，新 VM 的 cell 偏移从零开始，tab 偏移仍属于原频道上下文。
    val restoredContext: RecommendationCursor get() = context.copy(offset = 0L, accountGeneration = null)

    fun encode(): String {
        val cursor = JSONObject().put("cell_id", context.cellId).put("session_id", context.sessionId)
            .put("show_type", context.showType).put("client_template", context.clientTemplate)
            .put("offset", context.offset).put("tab_type", context.channel.tabType)
            .put("plan_id", context.planId).put("version_tag", context.versionTag)
            .put("tab_version", context.tabVersion).put("bottom_unlimited", context.bottomUnlimited)
            .put("tab_offset", context.tabOffset).put("nps_insert_rank_json", context.npsInsertRankJson)
            .put("first_screen_impression_gids", JSONArray(context.firstScreenImpressionGids))
            .put("rec_filter_infos", JSONArray(context.recFilterInfos))
        return JSONObject().put("schema", 1).put("savedAt", savedAt).put("item", item.toJson())
            .put("context", cursor).put("has_more", hasMore).toString()
    }

    companion object {
        // HGColdStartConfigServiceImpl 启用落地缓存，mo5.q 默认目标频道为 16、有效期为 24 小时。
        const val EXPIRE_MILLIS = 24 * 60 * 60 * 1000L

        fun decode(value: String, now: Long): RecommendationLandingSnapshot? = runCatching {
            require(value.length <= 2 * 1024 * 1024)
            val root = JSONObject(value)
            require(root.getInt("schema") == 1)
            val savedAt = root.getLong("savedAt")
            require(savedAt > 0 && now - savedAt in 0..EXPIRE_MILLIS)
            val item = Series.fromJson(root.getJSONObject("item"))
            require(item.id.matches(Regex("[0-9]{1,30}")) && item.id != "0" && item.title.isNotBlank())
            val data = root.getJSONObject("context")
            require(data.getInt("tab_type") == HomeFeedChannel.RECOMMEND.tabType)
            val gids = data.optJSONArray("first_screen_impression_gids") ?: JSONArray()
            val infos = data.optJSONArray("rec_filter_infos") ?: JSONArray()
            val context = RecommendationCursor(
                cellId = data.getString("cell_id"), sessionId = data.str("session_id"),
                showType = data.str("show_type"), clientTemplate = data.str("client_template"),
                offset = data.getLong("offset"), channel = HomeFeedChannel.RECOMMEND,
                planId = data.str("plan_id"), versionTag = data.str("version_tag"), tabVersion = data.str("tab_version"),
                bottomUnlimited = data.getBoolean("bottom_unlimited"), tabOffset = data.getLong("tab_offset"),
                npsInsertRankJson = data.str("nps_insert_rank_json"),
                firstScreenImpressionGids = (0 until gids.length()).map { gids.getLong(it) },
                recFilterInfos = (0 until infos.length()).map { infos.getString(it) },
            )
            require(context.offset >= 0 && context.tabOffset >= 0)
            RecommendationLandingSnapshot(item, context, root.getBoolean("has_more"), savedAt)
        }.getOrNull()
    }
}
