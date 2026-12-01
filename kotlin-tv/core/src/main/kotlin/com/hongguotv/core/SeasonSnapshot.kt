// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.core

import org.json.JSONArray
import org.json.JSONObject

/** 一个系列共用一份分季快照，包含当前季及尚未上线作品的排期。 */
data class CachedSeasons(val sourceId: String, val items: List<Series>, val savedAt: Long)

object SeasonSnapshot {
    const val MAX_AGE = 30 * 24 * 60 * 60 * 1000L
    const val MAX_GROUPS = 40
    const val MAX_ITEMS = 60
    private const val MAX_LENGTH = 500_000
    private val idPattern = Regex("[0-9]{1,30}")

    fun validId(id: String) = idPattern.matches(id) && id != "0"

    /** 未标季号沿用第一季口径，同季按 ID 排序，切季时不受当前条目插入位置影响。 */
    fun ordered(items: Collection<Series>): List<Series> = items.distinctBy { it.id }.sortedWith(
        compareBy<Series> { seriesSeasonNumber(it).let { number -> if (number == Int.MAX_VALUE) 1 else number } }
            .thenBy { it.id })

    /** 各季接口可能只返回部分条目，合并同系列的已知季，并用收藏恢复旧版丢失的季。 */
    fun merge(known: List<Series>, incoming: List<Series>, favorites: List<Series> = emptyList()): List<Series> {
        val rows = linkedMapOf<String, Series>()
        for (item in known + incoming) {
            val previous = rows[item.id]
            if (previous?.upcoming == false && item.upcoming) continue
            rows[item.id] = if (previous != null && item.seasonIndex == 0) {
                item.copy(seasonIndex = previous.seasonIndex)
            } else item
        }
        for (saved in favorites) {
            val current = rows[saved.id] ?: continue
            if (current.upcoming && !saved.upcoming) {
                rows[saved.id] = saved.copy(seasonIndex = saved.seasonIndex.takeIf { it > 0 } ?: current.seasonIndex)
            }
        }
        fun slot(item: Series) = ReservationMatch.familyName(item) to
            seriesSeasonNumber(item).let { if (it == Int.MAX_VALUE) 1 else it }
        val occupied = rows.values.groupBy(::slot)
        val established = occupied.keys.groupingBy { it.first }.eachCount().filterValues { it > 1 }.keys - ""
        // 至少有两季能对上，才用季号明确、身份唯一的收藏或预约补缺。
        if (established.isNotEmpty()) {
            val candidates = favorites.filter { it.id !in rows && seriesSeasonNumber(it) != Int.MAX_VALUE }
                .groupBy(::slot)
            for ((season, saved) in candidates) {
                val item = saved.singleOrNull() ?: continue
                if (season.first !in established) continue
                val previous = occupied[season].orEmpty()
                if (previous.isEmpty() || (!item.upcoming && previous.all { it.upcoming } &&
                        previous.any { ReservationMatch.matches(it, item) })) rows[item.id] = item
            }
        }
        val published = rows.values.filterNot { it.upcoming }
        return ordered(rows.values.filterNot { it.upcoming && ReservationMatch.select(it, published) != null })
    }

    fun retain(items: List<Series>) = items.filter { validId(it.id) && it.title.isNotBlank() }
        .distinctBy { it.id }.take(MAX_ITEMS).map { item ->
            item.copy(title = item.title.take(200), cover = item.cover.take(2048), description = item.description.take(500),
                badge = item.badge.take(200), tags = item.tags.take(200), release = item.release?.let { it.copy(note = it.note.take(500)) })
        }

    fun encode(cached: CachedSeasons): String = JSONObject().put("version", 1)
        .put("sourceId", cached.sourceId).put("savedAt", cached.savedAt)
        .put("items", JSONArray(retain(cached.items).map { it.toJson() })).toString()

    fun decode(value: String, now: Long): CachedSeasons? = runCatching {
        require(value.length <= MAX_LENGTH)
        val root = JSONObject(value)
        require(root.getInt("version") == 1)
        val sourceId = root.getString("sourceId")
        require(validId(sourceId))
        val savedAt = root.getLong("savedAt")
        require(savedAt > 0 && now - savedAt in 0..MAX_AGE)
        val rows = root.getJSONArray("items")
        require(rows.length() in 0..MAX_ITEMS)
        val items = (0 until rows.length()).map { Series.fromJson(rows.getJSONObject(it)) }
        require(items.all { validId(it.id) && it.title.isNotBlank() })
        require(items.distinctBy { it.id }.size == items.size)
        CachedSeasons(sourceId, retain(items), savedAt)
    }.getOrNull()
}

/** 官方季序优先，旧缓存缺少 season_index 时才从剧名补齐。 */
fun seriesSeasonNumber(series: Series): Int = series.seasonIndex.takeIf { it > 0 } ?: seasonNumber(series.title)
