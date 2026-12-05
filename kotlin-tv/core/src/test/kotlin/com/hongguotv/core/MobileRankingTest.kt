// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.core

import okhttp3.OkHttpClient
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class MobileRankingTest {
    private fun repository(answer: (Request) -> JSONObject) = ContentRepository(
        OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200)
                .message("OK").body(answer(chain.request()).toString().toResponseBody()).build()
        }.build(), signer = FakeSigner())

    private fun option(id: String, selected: Boolean = false) = JSONObject()
        .put("selector_item_id", id).put("show_name", id).put("is_selected", selected)

    private fun selector(vararg items: JSONObject) = JSONObject()
        .put("inner_rows", JSONArray().put(JSONObject().put("items", JSONArray(items.toList()))))

    private fun cell(boardId: String = "human_hot_play", id: String = "101", directory: Boolean = true): JSONObject {
        val cell = JSONObject().put("show_type", 505).put("cell_id", "999001")
            .put("rank_version", "版本一").put("session_id", "榜单会话").put("next_offset", 10).put("has_more", true)
            .put("cell_data", JSONArray().put(JSONObject().put("show_type", 505).put("video_data", JSONArray()
                .put(JSONObject().put("series_id", id).put("title", "榜单作品$id").put("episode_cnt", 30)
                    .put("content_type", 7).put("season_index", 1)))))
        if (directory) {
            val boards = JSONArray().put(option("human_hot_play", boardId == "human_hot_play"))
                .put(option("human_peak", boardId == "human_peak")
                    .put("panel_selector", selector(option("all"), option("selected_category", true)))
                    .put("background_selector", selector(option("latest"), option("selected_period", true))))
            cell.put("cell_selector", JSONObject().put("outer_row", JSONObject().put("items", JSONArray()
                .put(option("human", true).put("sub_cell_selector", JSONObject()
                    .put("outer_row", JSONObject().put("items", boards)))))))
        }
        return cell
    }

    private fun plan(cell: JSONObject) = JSONObject().put("code", 0).put("data", JSONArray().put(cell))
    private fun next(cell: JSONObject) = JSONObject().put("code", 0).put("data", JSONObject()
        .put("cell_view", cell).put("next_offset", 20).put("has_more", true)
        .put("session_id", "续页会话").put("rank_version", "版本二"))

    @Test fun `首屏从官方计划取得动态单元并使用切榜和翻页各自的动作参数`() {
        var requests = 0
        val repo = repository { request ->
            requests++
            val query = request.url
            when (requests) {
                1 -> {
                    assertEquals("/reading/bookapi/plan/v1/", query.encodedPath)
                    assertEquals("video_ranklist", query.queryParameter("from"))
                    assertEquals("26", query.queryParameter("bookstore_tab_type"))
                    assertNull(query.queryParameter("cell_id"))
                    plan(cell())
                }
                2 -> {
                    assertEquals("/reading/bookapi/bookmall/cell/change/v1/", query.encodedPath)
                    assertEquals("999001", query.queryParameter("cell_id"))
                    assertEquals("1", query.queryParameter("unlimited_selector_change_type"))
                    assertEquals("10", query.queryParameter("offset"))
                    assertEquals("版本一", query.queryParameter("rank_version"))
                    assertEquals("榜单会话", query.queryParameter("session_id"))
                    assertEquals("", query.queryParameter("filter_ids"))
                    next(cell(id = "102", directory = false))
                }
                else -> {
                    assertEquals("2", query.queryParameter("unlimited_selector_change_type"))
                    assertEquals("2", query.queryParameter("client_req_type"))
                    assertEquals("0", query.queryParameter("offset"))
                    assertEquals("版本二", query.queryParameter("rank_version"))
                    assertEquals("human_peak", query.queryParameter("sub_selected_items"))
                    assertEquals("selected_category", query.queryParameter("panel_selected_items"))
                    assertEquals("selected_period", query.queryParameter("background_selected_items"))
                    assertNull(query.queryParameter("filter_ids"))
                    next(cell("human_peak", "103"))
                }
            }
        }
        val first = repo.mobileRanking()
        assertEquals("human", first.contentId)
        val second = repo.mobileRanking("human", "human_hot_play", first.cursor)
        assertEquals(2, second.contents.single().boards.size)
        repo.mobileRanking("human", "human_peak")
        assertEquals(3, requests)
    }

    @Test fun `额外筛选取官方默认值且无选中项时面板回退首项而历史保持默认`() {
        val raw = cell("human_peak")
        val board = raw.getJSONObject("cell_selector").getJSONObject("outer_row").getJSONArray("items")
            .getJSONObject(0).getJSONObject("sub_cell_selector").getJSONObject("outer_row").getJSONArray("items").getJSONObject(1)
        board.put("panel_selector", selector(option("first_category"), option("second_category")))
            .put("background_selector", selector(option("latest"), option("older")))
        val first = MobileDiscoveryParser.rank(plan(raw), "human", "human_peak", null)
        val firstContext = checkNotNull(first.cursor?.context)
        assertEquals("first_category", firstContext.panelSelectedItems)
        assertEquals("", firstContext.backgroundSelectedItems)
        val continuation = MobileDiscoveryParser.rank(next(cell("human_peak", "102", directory = false)),
            "human", "human_peak", first.cursor, first)
        val nextContext = checkNotNull(continuation.cursor?.context)
        assertEquals("first_category", nextContext.panelSelectedItems)
        assertEquals("版本二", nextContext.rankVersion)
    }

    @Test fun `只展示榜单类型的首条作品且展示快照不保存服务端分页上下文`() {
        val raw = cell()
        val cards = raw.getJSONArray("cell_data")
        cards.getJSONObject(0).getJSONArray("video_data")
            .put(JSONObject().put("series_id", "102").put("title", "同卡片的附带作品"))
        cards.put(JSONObject().put("show_type", 1).put("video_data", JSONArray()
            .put(JSONObject().put("series_id", "103").put("title", "其他模块的作品"))))
        val page = MobileDiscoveryParser.rank(plan(raw), "", "", null)
        assertEquals(listOf("101"), page.items.map { it.id })
        assertNull(MobileRankSnapshot.retain(page).context)
        assertNull(MobileRankSnapshot.retain(page).cursor)
        val restored = checkNotNull(MobileRankSnapshot.decode(MobileRankSnapshot.encode(page, 1000), 1001)).page
        assertEquals(7, restored.items.single().contentType)
        assertEquals(1, restored.items.single().seasonIndex)
        assertNull(restored.context)
    }

    @Test fun `续页选择发生变化时拒绝把另一个榜的作品合并进当前榜`() {
        val first = MobileDiscoveryParser.rank(plan(cell()), "", "", null)
        assertThrows(IOException::class.java) {
            MobileDiscoveryParser.rank(next(cell("human_peak", "102")), "human", "human_hot_play", first.cursor, first)
        }
    }

    @Test fun `推荐榜明确返回空版本时清除此前月榜的版本`() {
        val first = MobileDiscoveryParser.rank(plan(cell()), "", "", null)
        val response = next(cell(id = "102", directory = false))
        response.getJSONObject("data").put("rank_version", "")
        val result = MobileDiscoveryParser.rank(response, "human", "human_hot_play", first.cursor, first)
        assertEquals("", checkNotNull(result.cursor?.context).rankVersion)
    }

    @Test fun `切换内容类型时榜单版本按页签隔离`() {
        fun directory(content: String, board: String, version: String): JSONObject {
            val raw = cell(board)
            val entries = raw.getJSONObject("cell_selector").getJSONObject("outer_row").getJSONArray("items")
            entries.getJSONObject(0).put("is_selected", content == "human")
            entries.put(option("comic_series_rank", content == "comic_series_rank")
                .put("sub_cell_selector", JSONObject().put("outer_row", JSONObject().put("items", JSONArray()
                    .put(option("comic_series_hot_rank", true))))))
            return raw.put("rank_version", version)
        }
        var requests = 0
        val repo = repository { request ->
            requests++
            when (requests) {
                1 -> plan(directory("human", "human_hot_play", ""))
                2 -> {
                    assertEquals("human_peak", request.url.queryParameter("sub_selected_items"))
                    next(directory("human", "human_peak", "月榜版本"))
                        .also { it.getJSONObject("data").put("rank_version", "月榜版本") }
                }
                else -> {
                    assertEquals("comic_series_rank", request.url.queryParameter("selected_items"))
                    assertEquals("", request.url.queryParameter("rank_version"))
                    next(directory("comic_series_rank", "comic_series_hot_rank", ""))
                        .also { it.getJSONObject("data").put("rank_version", "") }
                }
            }
        }
        repo.mobileRanking()
        repo.mobileRanking("human", "human_peak")
        val comic = repo.mobileRanking("comic_series_rank", "comic_series_hot_rank")
        assertEquals("comic_series_rank", comic.contentId)
        assertEquals("", comic.context!!.rankVersion)
    }

    @Test fun `已登录榜单首屏切榜续页都发送当前账号而非游客票据`() {
        val cookie = "sessionid=fixture-account; uid_tt=fixture-user"
        var requests = 0
        val repo = repository { request ->
            requests++
            assertEquals("1", request.url.queryParameter("user_is_login"))
            val sent = request.header("Cookie").orEmpty().split("; ").toSet()
            assertTrue(sent.containsAll(cookie.split("; ")))
            assertTrue("ttreq=fixture-guest" in sent)
            when (requests) {
                1 -> plan(cell())
                2 -> next(cell(id = "102", directory = false))
                else -> next(cell("human_peak", "103"))
            }
        }
        repo.feedAccount = AccountCredentials(cookie)
        val first = repo.mobileRanking()
        assertTrue(first.context!!.accountGeneration > 0)
        repo.mobileRanking("human", "human_hot_play", first.cursor)
        repo.mobileRanking("human", "human_peak")
        assertEquals(3, requests)
    }

    @Test fun `登录退出后重新建立榜单会话并拒绝旧身份的分页游标`() {
        val cookie = "sessionid=fixture-account"
        val logins = mutableListOf<String?>()
        val repo = repository { request ->
            logins += request.url.queryParameter("user_is_login")
            if (logins.size == 2) assertTrue(cookie in request.header("Cookie").orEmpty().split("; "))
            else assertFalse(request.header("Cookie").orEmpty().contains("fixture-account"))
            plan(cell())
        }
        val guest = repo.mobileRanking()
        repo.feedAccount = AccountCredentials(cookie)
        assertThrows(IllegalArgumentException::class.java) { repo.mobileRanking(cursor = guest.cursor) }
        val signedIn = repo.mobileRanking()
        repo.feedAccount = null
        assertThrows(IllegalArgumentException::class.java) { repo.mobileRanking(cursor = signedIn.cursor) }
        repo.mobileRanking()
        assertEquals(listOf("0", "1", "0"), logins)
    }

    @Test fun `真实签名保留请求登录标记且不沿用设备档案的游客标记`() {
        val store = InMemorySignerProfileStore()
        store.save(SignerProfile(VendorConstants.device + mapOf(
            "device_id" to "1905892595378490", "iid" to "1905892595382586", "user_is_login" to "0"), VendorConstants.APP_UA))
        val signer = RemoteSigner(store = store)
        for (login in listOf("1", "0")) {
            val signed = signer.sign("https://example.com/reading/bookapi/plan/v1/", mapOf("user_is_login" to login))
            assertEquals(login, signed.url.toHttpUrl().queryParameter("user_is_login"))
        }
    }

}
