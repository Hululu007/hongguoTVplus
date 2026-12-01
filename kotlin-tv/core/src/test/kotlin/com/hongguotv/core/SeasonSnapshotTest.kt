// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.core

import org.junit.Assert.assertEquals
import org.junit.Test

class SeasonSnapshotTest {
    private val first = Series("100", "测试剧")
    private val second = Series("200", "测试剧第二季")
    private val third = Series("300", "测试剧第三季")
    private val preview = third.copy(id = "301", release = ReleaseSchedule(), contentType = 1007)

    @Test fun `部分分季和空列表保留已知第三季`() {
        val known = listOf(first, second, third)
        val refreshed = second.copy(cover = "https://example.com/season2.jpg")
        assertEquals(listOf(first, refreshed, third), SeasonSnapshot.merge(known, listOf(first, refreshed)))
        assertEquals(known, SeasonSnapshot.merge(known, emptyList()))
    }

    @Test fun `正式作品替换旧预告且保留前两季`() {
        val published = SeasonSnapshot.merge(listOf(first, second, preview), listOf(third))
        assertEquals(listOf(first, second, third), published)
        assertEquals(published, SeasonSnapshot.merge(published, listOf(first, preview)))
        assertEquals(published, SeasonSnapshot.merge(published, listOf(preview.copy(id = third.id))))
    }

    @Test fun `从已保存条目补回旧快照丢失的第三季`() {
        val known = listOf(first, second)
        val unrelated = third.copy(id = "400", title = "其他剧第三季")
        assertEquals(known + third, SeasonSnapshot.merge(known, emptyList(), listOf(third, unrelated)))
        assertEquals(known, SeasonSnapshot.merge(known, emptyList(), listOf(third, third.copy(id = "401"))))
        assertEquals(listOf(first), SeasonSnapshot.merge(listOf(first), emptyList(), listOf(third)))
    }
}
