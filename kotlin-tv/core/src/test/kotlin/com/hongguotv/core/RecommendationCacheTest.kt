// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.core

import org.junit.Assert.*
import org.junit.Test

class RecommendationCacheTest {
    @Test
    fun `消费队列只保留本次会话的二十条并追加全部待播放材料`() {
        val consumed = RecommendationConsumption()
        for (index in 1..25) consumed.record(item(index))
        val pending = (26..175).map(::item)
        val materials = consumed.materials(pending)
        assertEquals((6..175).map { it.toString() }, materials.map { it.seriesId })
        assertTrue(RecommendationConsumption().materials(emptyList()).isEmpty())
    }

    @Test
    fun `回滑同一推荐项不改变消费顺序不同推荐项允许同作品再次出现`() {
        val queue = RecommendationConsumption()
        val first = item(1)
        val second = item(2)
        queue.record(first)
        queue.record(second)
        queue.record(first)
        queue.record(first.copy())
        assertEquals(listOf("1", "2", "1"), queue.materials(emptyList()).map { it.seriesId })
    }

    @Test
    fun `单条落地缓存恢复完整频道上下文且不携带上个进程的账号代次`() {
        val now = 1_800_000_000_000L
        val cursor = RecommendationCursor("900", "server-session", "407", "7", 40L,
            planId = "100", versionTag = "version", tabVersion = "tab-version", tabOffset = 12,
            npsInsertRankJson = "{\"4\":2}", recFilterInfos = listOf("{\"rec_group_id\":1001}"), accountGeneration = 9)
        val cache = RecommendationLandingSnapshot(item(1), cursor, true, now)
        val restored = RecommendationLandingSnapshot.decode(cache.encode(), now + 1000)!!
        assertEquals(cache.item, restored.item)
        assertEquals(cursor.copy(accountGeneration = null), restored.context)
        assertEquals(0L, restored.restoredContext.offset)
        assertEquals(12L, restored.restoredContext.tabOffset)
        assertTrue(restored.hasMore)
    }

    @Test
    fun `默认落地缓存有效期边界为二十四小时`() {
        val now = 1_800_000_000_000L
        val cache = RecommendationLandingSnapshot(item(1), RecommendationCursor("900", "session", "407"), true, now)
        assertNotNull(RecommendationLandingSnapshot.decode(cache.encode(), now + RecommendationLandingSnapshot.EXPIRE_MILLIS))
        assertNull(RecommendationLandingSnapshot.decode(cache.encode(), now + RecommendationLandingSnapshot.EXPIRE_MILLIS + 1))
    }

    @Test
    fun `漫剧和真人剧不能冒充默认推荐落地缓存`() {
        val now = 1_800_000_000_000L
        for (channel in listOf(HomeFeedChannel.COMIC, HomeFeedChannel.HUMAN)) {
            val cache = RecommendationLandingSnapshot(item(1), RecommendationCursor("900", "session", "407", channel = channel), true, now)
            assertNull(RecommendationLandingSnapshot.decode(cache.encode(), now))
        }
    }

    private fun item(index: Int) = Series(index.toString(), "推荐剧集$index",
        recommendation = RecommendationMaterial(index.toString(), "group-$index"))
}
