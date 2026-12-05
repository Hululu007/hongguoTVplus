// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.core

import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.function.ThrowingRunnable
import java.util.ArrayDeque

class RecommendationsTest {
    @Test
    fun channelsRequestTheirOwnTabAndRetainTheServerContext() {
        for (channel in HomeFeedChannel.entries) {
            val endpoint = RecommendationEndpoint(recommendationTabs())
            val page = recommendationRepository(endpoint).recommendations(channel = channel)
            val request = endpoint.requests.single()
            assertEquals("/reading/bookapi/bookmall/tab/v", request.url.encodedPath)
            assertEquals(channel.tabType.toString(), request.url.queryParameter("tab_type"))
            assertEquals("3", request.url.queryParameter("client_req_type"))
            assertEquals("${channel.tabType}01", page.items.single().id)
            assertEquals(channel, page.cursor?.channel)
            assertEquals(0L, page.cursor?.offset)
            assertEquals(12L, page.cursor?.tabOffset)
            assertEquals("1234", page.cursor?.planId)
            assertEquals("feed-version", page.cursor?.versionTag)
        }
    }

    @Test
    fun bottomHomeRefreshUsesCellChangeAndResetsOffsetAndRequestSession() {
        val endpoint = RecommendationEndpoint(recommendationNext(true, 4))
        val cursor = RecommendationCursor("900", "old-session", "100", "2", 20,
            HomeFeedChannel.HUMAN, "1234", "feed-version")
        val page = recommendationRepository(endpoint).recommendations(cursor, refresh = true,
            filterIds = setOf("3901"), channel = HomeFeedChannel.HUMAN, bottomTabRefresh = true)
        val request = endpoint.requests.single()
        assertEquals("/reading/bookapi/bookmall/cell/change/v", request.url.encodedPath)
        assertEquals("39", request.url.queryParameter("tab_type"))
        assertEquals("1", request.url.queryParameter("client_req_type"))
        assertEquals("0", request.url.queryParameter("offset"))
        assertEquals("", request.url.queryParameter("session_id"))
        assertEquals("1234", request.url.queryParameter("plan_id"))
        assertEquals("feed-version", request.url.queryParameter("version_tag"))
        assertEquals("3901", request.url.queryParameter("filter_ids"))
        val action = JSONObject(request.url.queryParameter("refresh_action_info")!!)
        assertEquals(2, action.getInt("refresh_type"))
        assertEquals(4L, page.cursor?.offset)
        assertEquals("new-session", page.cursor?.sessionId)
        assertEquals(HomeFeedChannel.HUMAN, page.cursor?.channel)
    }

    @Test
    fun normalContinuationKeepsItsSessionOffsetAndChannel() {
        val endpoint = RecommendationEndpoint(recommendationNext(true, 24))
        val cursor = RecommendationCursor("900", "old-session", "100", "2", 20,
            HomeFeedChannel.HUMAN, "1234", "feed-version")
        val page = recommendationRepository(endpoint).recommendations(cursor, channel = HomeFeedChannel.HUMAN)
        val request = endpoint.requests.single()
        assertEquals("2", request.url.queryParameter("client_req_type"))
        assertEquals("20", request.url.queryParameter("offset"))
        assertEquals("old-session", request.url.queryParameter("session_id"))
        assertNull(request.url.queryParameter("refresh_action_info"))
        assertNull(request.url.queryParameter("limit"))
        assertNull(request.url.queryParameter("show_type"))
        assertEquals(24L, page.cursor?.offset)
        assertEquals("1234", page.cursor?.planId)
    }

    @Test
    fun lastPageRetainsTheContextNeededForBottomHomeRefresh() {
        val previous = RecommendationCursor("900", "old-session", "100", channel = HomeFeedChannel.COMIC)
        val page = RecommendationParser.next(recommendationNext(false, 0), previous)
        assertNull(page.cursor)
        assertEquals(HomeFeedChannel.COMIC, page.context?.channel)
        assertEquals("900", page.context?.cellId)
    }

    @Test
    fun posterPullRefreshKeepsTheExistingRequestType() {
        val endpoint = RecommendationEndpoint(recommendationTabs())
        recommendationRepository(endpoint).recommendations(refresh = true)
        val request = endpoint.requests.single()
        assertEquals("/reading/bookapi/bookmall/tab/v", request.url.encodedPath)
        assertEquals("16", request.url.queryParameter("tab_type"))
        assertEquals("1026", request.url.queryParameter("client_req_type"))
    }

    @Test
    fun loggedInFeedUsesTheCurrentAccountCookie() {
        val endpoint = RecommendationEndpoint(recommendationTabs())
        val repository = recommendationRepository(endpoint)
        repository.feedAccount = AccountCredentials("sessionid=fixture-account")
        repository.recommendations(channel = HomeFeedChannel.COMIC)
        assertEquals("1", endpoint.requests.single().url.queryParameter("user_is_login"))
        val cookies = endpoint.requests.single().header("Cookie").orEmpty().split("; ").toSet()
        assertTrue("sessionid=fixture-account" in cookies)
        assertTrue("ttreq=fixture-guest" in cookies)
        assertTrue("install_id=1905892595382586" in cookies)
    }

    @Test
    fun changingAccountsRejectsTheOldCursorBeforeSendingAnotherRequest() {
        val endpoint = RecommendationEndpoint(recommendationTabs())
        val repository = recommendationRepository(endpoint)
        repository.feedAccount = AccountCredentials("sessionid=account-a", userId = "1001")
        val first = repository.recommendations()
        repository.feedAccount = AccountCredentials("sessionid=account-b", userId = "1002")
        assertThrows(IllegalArgumentException::class.java) { repository.recommendations(first.cursor) }
        assertEquals(1, endpoint.requests.size)
    }

    @Test
    fun refreshingTheSameUsersTicketKeepsTheCursorAndSendsTheNewTicket() {
        val endpoint = RecommendationEndpoint(recommendationTabs(), recommendationNext(true, 24))
        val repository = recommendationRepository(endpoint)
        repository.feedAccount = AccountCredentials("sessionid=old-ticket", userId = "1001")
        val first = repository.recommendations()
        repository.feedAccount = AccountCredentials("sessionid=new-ticket", userId = "1001")
        val next = repository.recommendations(first.cursor)
        assertEquals(first.cursor?.accountGeneration, next.cursor?.accountGeneration)
        val cookies = endpoint.requests[1].header("Cookie").orEmpty().split("; ").toSet()
        assertTrue("sessionid=new-ticket" in cookies)
        assertFalse("sessionid=old-ticket" in cookies)
    }

    @Test
    fun loggingOutAndBackIntoTheSameAccountInvalidatesTheOldCursor() {
        val endpoint = RecommendationEndpoint(recommendationTabs())
        val repository = recommendationRepository(endpoint)
        val account = AccountCredentials("sessionid=account-a", userId = "1001")
        repository.feedAccount = account
        val first = repository.recommendations()
        repository.feedAccount = null
        repository.feedAccount = account
        assertThrows(IllegalArgumentException::class.java) { repository.recommendations(first.cursor) }
        assertEquals(1, endpoint.requests.size)
    }

    @Test
    fun childTransportsAndReboundRepositoriesFollowTheCurrentAccount() {
        val endpoint = RecommendationEndpoint(recommendationTabs(), recommendationTabs())
        val repository = recommendationRepository(endpoint)
        val child = repository.childTransport(repository.http)
        val rebound = repository.rebind(FakeSigner(), null)
        repository.feedAccount = AccountCredentials("sessionid=account-a", userId = "1001")
        child.recommendations()
        repository.feedAccount = AccountCredentials("sessionid=account-b", userId = "1002")
        rebound.recommendations()
        assertTrue("sessionid=account-a" in endpoint.requests[0].header("Cookie").orEmpty().split("; "))
        assertTrue("sessionid=account-b" in endpoint.requests[1].header("Cookie").orEmpty().split("; "))
    }

    @Test
    fun anOldAccountsFilterContextCannotBeSentUnderANewAccount() {
        val endpoint = RecommendationEndpoint()
        val repository = recommendationRepository(endpoint)
        val previous = AccountCredentials("sessionid=account-a", userId = "1001")
        val context = RecommendationRequestContext("uuid", 1080, accountKey = previous.cacheKey,
            materials = listOf(RecommendationMaterial("3901", "old-account-group")))
        repository.feedAccount = AccountCredentials("sessionid=account-b", userId = "1002")
        assertThrows(IllegalArgumentException::class.java) { repository.recommendations(requestContext = context) }
        assertTrue(endpoint.requests.isEmpty())
    }

    @Test
    fun blankResponseSessionClearsThePreviousSession() {
        val previous = RecommendationCursor("900", "old-session", "407", offset = 20L)
        val response = recommendationNext(true, 20)
        response.getJSONObject("data").put("session_id", "")
        val page = RecommendationParser.next(response, previous)
        assertNotNull(page.cursor)
        assertEquals("", page.cursor?.sessionId)
        assertEquals(20L, page.cursor?.offset)
    }

    @Test
    fun anEmptyResponseDoesNotTriggerHiddenExtraRequests() {
        val response = recommendationNext(true, 24)
        response.getJSONObject("data").getJSONObject("cell_view").remove("video_data")
        val endpoint = RecommendationEndpoint(response)
        val previous = RecommendationCursor("900", "session", "407", offset = 20L)
        val page = recommendationRepository(endpoint).recommendations(previous)
        assertTrue(page.items.isEmpty())
        assertEquals(1, endpoint.requests.size)
        assertEquals(24L, page.cursor?.offset)
    }

    @Test
    fun anEmptyFirstPageIsDeliveredWithItsContinuation() {
        val response = recommendationTabs()
        val tabs = response.getJSONObject("data").getJSONArray("tab_item")
        for (index in 0 until tabs.length()) {
            tabs.getJSONObject(index).getJSONArray("cell_data").getJSONObject(0)
                .put("show_type", 407).remove("video_data")
        }
        val endpoint = RecommendationEndpoint(response)
        val page = recommendationRepository(endpoint).recommendations()
        assertTrue(page.items.isEmpty())
        assertNotNull(page.cursor)
        assertEquals(1, endpoint.requests.size)
    }

    @Test
    fun aBlankSessionIsAllowedOnTheNextRequest() {
        val endpoint = RecommendationEndpoint(recommendationNext(true, 24))
        val previous = RecommendationCursor("900", "", "407", offset = 20L)
        recommendationRepository(endpoint).recommendations(previous)
        assertEquals("", endpoint.requests.single().url.queryParameter("session_id"))
    }

    @Test
    fun nonInfiniteResponsesContinueThroughTheTabEndpoint() {
        val first = recommendationTabs()
        val last = recommendationTabs()
        val firstTabs = first.getJSONObject("data").getJSONArray("tab_item")
        val lastTabs = last.getJSONObject("data").getJSONArray("tab_item")
        for (index in 0 until firstTabs.length()) {
            firstTabs.getJSONObject(index).put("bottom_unlimited", false)
            lastTabs.getJSONObject(index).put("bottom_unlimited", false).put("has_more", false)
                .put("next_offset", 24)
        }
        val endpoint = RecommendationEndpoint(first, last)
        val repository = recommendationRepository(endpoint)
        val firstPage = repository.recommendations()
        val lastPage = repository.recommendations(firstPage.cursor)
        assertEquals(2, endpoint.requests.size)
        val request = endpoint.requests[1]
        assertEquals("/reading/bookapi/bookmall/tab/v", request.url.encodedPath)
        assertEquals("2", request.url.queryParameter("client_req_type"))
        assertEquals("12", request.url.queryParameter("offset"))
        assertEquals("first-session", request.url.queryParameter("session_id"))
        assertNull(lastPage.cursor)
        assertEquals(24L, lastPage.context?.tabOffset)
    }

    @Test
    fun serverTabVersionAndRankMetadataRoundTripOnCellChange() {
        val endpoint = RecommendationEndpoint(recommendationTabs(), recommendationNext(true, 24))
        val repository = recommendationRepository(endpoint)
        val page = repository.recommendations()
        repository.recommendations(page.cursor)
        val request = endpoint.requests[1]
        assertEquals("tab-version", request.url.queryParameter("tab_version"))
        assertEquals(2, JSONObject(request.url.queryParameter("nps_insert_rank_json")!!).getInt("4"))
        assertEquals("7", request.url.queryParameter("client_template"))
        assertEquals("0", request.url.queryParameter("offset"))
    }

    @Test
    fun nestedDetailsKeepTheParentRecommendationGroupAndFilterInfoOnTheNextRequest() {
        val info = JSONObject().put("rec_group_id", 901)
            .put("content_type", "video").put("filter_id_map", JSONObject().put("series_id", "3902"))
        val nested = JSONObject().put("series_id", "3902").put("series_title", "嵌套推荐剧集")
        val detail = JSONObject().put("recommend_group_id", "group-parent")
            .put("video_detail_list", JSONArray().put(nested))
        val response = recommendationNext(true, 24)
        response.getJSONObject("data").getJSONObject("cell_view")
            .put("video_data", JSONObject().put("video_detail", detail))
            .put("cell_extra_data", JSONObject().put("rec_filter_info", info))
        val endpoint = RecommendationEndpoint(response, recommendationNext(false, 0))
        val repository = recommendationRepository(endpoint)
        val page = repository.recommendations(RecommendationCursor("900", "session", "407"))
        val material = RecommendationMaterial.fromSeries(page.items.single())
        assertEquals("group-parent", material.groupId)
        assertEquals(901L, JSONObject(material.recFilterInfo).getLong("rec_group_id"))
        repository.recommendations(page.cursor, requestContext = RecommendationRequestContext("session-uuid", 1080,
            materials = listOf(material)))
        val request = endpoint.requests[1]
        assertEquals("group-parent", request.url.queryParameter("filter_ids"))
        val sentInfo = JSONArray(request.url.queryParameter("rec_filter_info_list")!!).getJSONObject(0)
        assertEquals("3902", sentInfo.getJSONObject("filter_id_map").getString("series_id"))
    }

    @Test
    fun listResponsesKeepTheirItemsMetadataAndServerContinuation() {
        val first = recommendationCell("3902").put("recommend_group_id", "group-1")
        val second = recommendationCell("3903").put("recommend_group_id", "group-2")
        val response = recommendationNext(true, 24)
        response.getJSONObject("data").remove("cell_view")
        response.getJSONObject("data").put("cell_view_list", JSONArray().put(first).put(second))
        val page = RecommendationParser.next(response, RecommendationCursor("900", "session", "407"))
        assertEquals(listOf("3902", "3903"), page.items.map { it.id })
        assertEquals(listOf("group-1", "group-2"), page.items.map { it.recommendation?.groupId })
        assertEquals(24L, page.cursor?.offset)
        assertEquals("new-session", page.cursor?.sessionId)
    }

    @Test
    fun bookCardsInheritTheirCellFilterInfoEvenWhenTheDirectFieldIsNull() {
        val info = JSONObject().put("rec_group_id", 902).put("content_type", "book")
        val response = recommendationNext(false, 0)
        val cell = response.getJSONObject("data").getJSONObject("cell_view")
        cell.remove("video_data")
        cell.put("recommend_group_id", "group-book").put("rec_filter_info", JSONObject.NULL)
            .put("cell_extra_data", JSONObject().put("rec_filter_info", info.toString()))
            .put("book_data", JSONArray().put(JSONObject().put("book_id", "3904").put("book_name", "卡片推荐剧集")))
        val page = RecommendationParser.next(response, RecommendationCursor("900", "session", "407"))
        val material = RecommendationMaterial.fromSeries(page.items.single())
        assertEquals("group-book", material.groupId)
        assertEquals(902L, JSONObject(material.recFilterInfo).getLong("rec_group_id"))
        assertEquals(1, page.context?.recFilterInfos?.size)
    }

    @Test
    fun serverRepeatedSeriesRemainInTheirOriginalPositions() {
        val first = recommendationCell("3902").put("recommend_group_id", "group-first")
        val repeated = recommendationCell("3902").put("recommend_group_id", "group-repeated")
        val response = recommendationNext(true, 24)
        response.getJSONObject("data").put("cell_view", JSONObject().put("cell_data", JSONArray().put(first).put(repeated)))
        val page = RecommendationParser.next(response, RecommendationCursor("900", "session", "407"))
        assertEquals(listOf("3902", "3902"), page.items.map { it.id })
        assertEquals(listOf("group-first", "group-repeated"), page.items.map { it.recommendation?.groupId })
        val context = RecommendationRequestContext("uuid", 1080,
            materials = page.items.map(RecommendationMaterial::fromSeries))
        val request = linkedMapOf("tab_type" to "16")
        context.appendTo(request, refresh = false, initial = false)
        assertEquals(listOf("group-first", "group-repeated"), context.filterIds)
    }

    @Test
    fun filterMaterialsKeepTheOfficialQueueOrderAndRepeatedGroups() {
        val info = "{\"rec_group_id\":901,\"content_type\":\"video\"}"
        val material = RecommendationMaterial("3902", "group", info)
        val context = RecommendationRequestContext("uuid", 1080, materials = listOf(material, material))
        val endpoint = RecommendationEndpoint(recommendationNext(true, 24))
        recommendationRepository(endpoint).recommendations(RecommendationCursor("900", "session", "407"), requestContext = context)
        val request = endpoint.requests.single()
        assertEquals("group,group", request.url.queryParameter("filter_ids"))
        assertEquals(2, JSONArray(request.url.queryParameter("rec_filter_info_list")!!).length())
    }

    @Test
    fun aCursorCannotBeUsedForAnotherChannel() {
        val endpoint = RecommendationEndpoint()
        val repository = recommendationRepository(endpoint)
        val cursor = RecommendationCursor("900", "session", "100", channel = HomeFeedChannel.COMIC)
        assertThrows(IllegalArgumentException::class.java, WrongRecommendationChannel(repository, cursor))
        assertTrue(endpoint.requests.isEmpty())
    }
}

private class WrongRecommendationChannel(
    private val repository: ContentRepository,
    private val cursor: RecommendationCursor,
) : ThrowingRunnable {
    override fun run() {
        repository.recommendations(cursor, channel = HomeFeedChannel.HUMAN)
    }
}

private class RecommendationEndpoint(vararg bodies: JSONObject) : Interceptor {
    val requests = ArrayList<Request>()
    private val responses = ArrayDeque<String>()

    init {
        for (body in bodies) responses.addLast(body.toString())
    }

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        requests.add(request)
        return Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
            .body(responses.removeFirst().toResponseBody()).build()
    }
}

private fun recommendationRepository(endpoint: RecommendationEndpoint): ContentRepository {
    return ContentRepository(http = OkHttpClient.Builder().addInterceptor(endpoint).build(), signer = FakeSigner())
}

private fun recommendationTabs(): JSONObject {
    val tabs = JSONArray()
    for (channel in HomeFeedChannel.entries) {
        tabs.put(JSONObject().put("tab_type", channel.tabType).put("session_id", "first-session")
            .put("bookstore_id", "1234").put("version_tag", "feed-version").put("next_offset", 12)
            .put("client_template", 7).put("bottom_unlimited", true).put("has_more", true)
            .put("tab_version", "tab-version").put("nps_insert_rank", JSONObject().put("4", 2))
            .put("cell_data", JSONArray().put(recommendationCell("${channel.tabType}01"))))
    }
    return JSONObject().put("code", 0).put("data", JSONObject().put("tab_item", tabs))
}

private fun recommendationNext(hasMore: Boolean, offset: Int): JSONObject {
    return JSONObject().put("code", 0).put("data", JSONObject().put("cell_view", recommendationCell("3902"))
        .put("next_offset", offset).put("session_id", "new-session").put("has_more", hasMore))
}

private fun recommendationCell(id: String): JSONObject {
    return JSONObject().put("cell_id_str", "900").put("show_type", 100)
        .put("video_data", JSONObject().put("video_detail", JSONObject()
            .put("series_id", id).put("series_title", "频道测试剧集").put("episode_cnt", 10)))
}
