// SPDX-License-Identifier: GPL-3.0-only
// Account endpoint shapes referenced from charlie901208/HGTV feat/phone-login, 2026-10-21.
package com.hongguotv.core

// 账户云端数据访问：封装账户相关请求与返回数据。

import java.io.IOException
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

data class AccountCredentials(
    val cookie: String,
    val deviceId: String = "",
    val installId: String = "",
    val device: Map<String, String> = emptyMap(),
    /** 由账号资料接口确认的用户身份，与登录票据的更新周期独立。 */
    val userId: String = "",
    val nickname: String = "",
) {
    /** 内容缓存只保存身份摘要，旧凭据未验证用户编号时仍按原 Cookie 摘要隔离。 */
    val cacheKey: String get() {
        val identity = if (userId.isNotBlank()) "user:$userId" else cookie
        return java.security.MessageDigest.getInstance("SHA-256").digest(identity.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 255) }
    }

    /** 账号会话覆盖同名游客字段，本机设备票据继续随请求携带。 */
    fun requestCookie(deviceCookie: String = ""): String {
        fun parse(value: String): Map<String, String> = value.split(';').mapNotNull { entry ->
            val separator = entry.indexOf('=')
            if (separator <= 0) null else entry.substring(0, separator).trim() to entry.substring(separator + 1).trim()
        }.toMap()
        val deviceValues = parse(deviceCookie)
        val values = deviceValues.toMutableMap().apply { putAll(parse(cookie)) }
        for (name in listOf("ttreq", "install_id")) deviceValues[name]?.let { values[name] = it }
        return values.entries.joinToString("; ") { (name, value) -> "$name=$value" }
    }
    fun toJson() =
        JSONObject()
            .put("cookie", cookie)
            .put("deviceId", deviceId)
            .put("installId", installId)
            .put("device", JSONObject(device))
            .put("userId", userId)
            .put("nickname", nickname)
            .toString()

    override fun toString() = "AccountCredentials([redacted])"

    companion object {
        fun fromJson(value: String): AccountCredentials {
            val json = JSONObject(value)
            val device = json.optJSONObject("device") ?: JSONObject()
            return AccountCredentials(
                json.getString("cookie"),
                json.str("deviceId"),
                json.str("installId"),
                device.keys().asSequence().associateWith { device.getString(it) },
                json.str("userId"),
                json.str("nickname"),
            )
        }
    }
}

internal object AccountCredentialsParser {
    fun parseHeader(value: String) = AccountCredentials(value)
}

data class CloudProfile(val id: String, val nickname: String)

data class CloudProgress(
    val series: Series,
    val episodeId: String,
    val episodeIndex: Int,
    val position: Long,
    val duration: Long,
    val updatedAt: Long,
    val episodeCount: Int = 0,
)

/** 只有服务端明确否定会话时才清除账号，普通网络失败保留本机登录态。 */
class AccountSessionExpiredException : IOException("登录态已过期，请重新登录")

internal fun requireAccountSession(root: JSONObject) {
    val data = root.optJSONObject("data")
    val messages = listOf(root.str("message"), root.str("description"),
        data?.str("message").orEmpty(), data?.str("description").orEmpty())
    if (messages.any { it.equals("session_expired", ignoreCase = true) }) throw AccountSessionExpiredException()
}

internal fun cloudResponse(response: okhttp3.Response): String {
    if (response.code == 401) throw AccountSessionExpiredException()
    if (!response.isSuccessful) throw IOException("账号请求失败（HTTP ${response.code}）")
    val body = response.body ?: throw IOException("账号接口响应为空")
    val limit = 2 * 1024 * 1024L
    if (body.contentLength() > limit) throw IOException("账号接口响应过大")
    val out = java.io.ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    val input = body.byteStream()
    while (out.size() <= limit) {
        val n = input.read(buffer)
        if (n < 0) break
        out.write(buffer, 0, n)
    }
    val bytes = out.toByteArray()
    if (bytes.size > limit) throw IOException("账号接口响应过大")
    val text = String(bytes, Charsets.UTF_8)
    if (text.isBlank()) throw IOException("账号接口返回空响应，请稍后重试")
    return text
}

/** 根据上传接口的响应统计成功、跳过和失败的进度。 */
data class CloudProgressSyncResult(
    val uploaded: List<CloudProgress>,
    val skipped: List<CloudProgress>,
    val failed: List<CloudProgress>,
)

data class CloudFavorite(val series: Series, val collectedAt: Long)

data class CloudReservation(
    val series: Series,
    val online: Boolean,
    val publishAt: Long,
    val publishText: String = "",
)

/**
 * 账号相关请求。
 *
 * 登录态本身与设备无关，但请求仍需设备身份与签名：这些由本机 [RemoteSigner]
 * 本地注册并计算，不依赖任何外部服务。
 */
class CloudAccountClient(http: OkHttpClient, private val signer: RemoteSigner = RemoteSigner()) {
    private val http = http.newBuilder().cookieJar(okhttp3.CookieJar.NO_COOKIES)
        .followRedirects(false).followSslRedirects(false).build()
    /** 账号初始化用的匿名设备档案；取本机已注册的设备身份。 */
    fun registerDevice(): DeviceRegister.Registered? {
        val profile = runCatching { signer.profile() }.getOrNull() ?: return null
        return DeviceRegister.Registered(profile.deviceId, profile.installId)
    }

    private fun json(
        credentials: AccountCredentials,
        path: String,
        params: Map<String, String> = emptyMap(),
        body: ByteArray? = null,
        gzip: Boolean = false,
    ): JSONObject {
        // 以本机已注册身份为准，credentials 里的旧字段只作兜底。
        val device =
            linkedMapOf<String, String>().apply {
                putAll(credentials.device)
                if (credentials.deviceId.isNotBlank()) put("device_id", credentials.deviceId)
                if (credentials.installId.isNotBlank()) put("iid", credentials.installId)
            }
        val wireBody =
            if (gzip && body != null)
                java.io
                    .ByteArrayOutputStream()
                    .apply { java.util.zip.GZIPOutputStream(this).use { it.write(body) } }
                    .toByteArray()
            else body
        val signed =
            signer.sign("https://api5-normal-sinfonlinea.fqnovel.com$path", device + params, wireBody)
        val profile = signer.profile()
        val deviceCookie = (profile.cookies + ("install_id" to profile.installId)).entries
            .joinToString("; ") { (name, value) -> "$name=$value" }
        val request = Request.Builder().url(signed.url).header("User-Agent", profile.userAgent)
        signed.headers.forEach { (k, v) -> request.header(k, v) }
        request.header("Cookie", credentials.requestCookie(deviceCookie))
        if (wireBody != null)
            request.post(wireBody.toRequestBody("application/json; charset=utf-8".toMediaType()))
        if (gzip) request.header("Content-Encoding", "gzip")
        val transport =
            if (path == "/reading/bookapi/bookshelf/video/update/v1/")
                http.newBuilder().retryOnConnectionFailure(false).build()
            else http
        return transport.newCall(request.build()).execute().use { response ->
            val json = JSONObject(cloudResponse(response))
            requireAccountSession(json)
            val code = json.optInt("code", -1)
            if (code != 0) throw IOException("账号接口不可用（错误码 $code），请重新登录或稍后重试")
            json
        }
    }

    fun profile(credentials: AccountCredentials): CloudProfile {
        val data =
            json(credentials, "/reading/user/info/v1/").optJSONObject("data")
                ?: throw IOException("账号资料为空")
        val id = data.str("biz_user_id")
        if (id.isBlank() || id == "0") throw IOException("登录态未通过账号验证，请重新登录")
        return CloudProfile(id, data.str("user_name").ifBlank { "红果用户" })
    }

    fun readProgress(credentials: AccountCredentials): List<CloudProgress> {
        val data =
            json(
                credentials,
                "/reading/bookapi/read_progress/list/v1/",
                mapOf("book_types" to "2", "limit" to "50"),
            )
        val rows =
            data.optJSONArray("video_data")
                ?: data.optJSONObject("data")?.optJSONArray("video_data")
                ?: throw IOException("云端历史数据格式已变化")
        return parseProgress(rows)
    }

    fun history(credentials: AccountCredentials): List<CloudProgress> {
        val progress = readProgress(credentials)
        if (progress.isEmpty()) return emptyList()
        val details =
            json(
                    credentials,
                    "/reading/bookapi/multi-detail/v1/",
                    mapOf(
                        "book_id" to progress.map { it.series.id }.joinToString(","),
                        "book_type" to "2",
                    ),
                )
                .optJSONArray("data") ?: throw IOException("云端剧集资料格式已变化")
        val series =
            details.objects().associate { row ->
                row.str("book_id") to
                    Series(
                        row.str("book_id"),
                        row.str("book_name"),
                        cleanUrl(row.str("thumb_url")),
                        row.str("abstract"),
                        episodeBadge(row),
                    )
            }
        return progress.map {
            it.copy(series = series[it.series.id] ?: it.series.copy(title = "剧集 ${it.series.id}"))
        }
    }

    /** Read-only video shelf. Protocol reference: charlie901208/HGTV AccountParser.favorites. */
    fun favorites(credentials: AccountCredentials): List<CloudFavorite> =
        parseFavorites(json(credentials, "/reading/bookapi/bookshelf/video/info/v1/"))

    /**
     * Video shelf only (novel bookshelf/add can acknowledge without changing video favorites).
     * Protocol reference: HGTV videoShelf public request model. No automatic retry: callers must
     * read the shelf back before reporting success.
     */
    fun setFavorite(credentials: AccountCredentials, seriesId: String, add: Boolean) {
        require(seriesId.matches(Regex("[0-9]{1,30}"))) { "剧集编号无效" }
        val entry =
            JSONObject()
                .put("book_id", seriesId)
                .put("book_type", 2)
                .put("modify_time", System.currentTimeMillis())
                .put("video_shelf_operate_type", if (add) 0 else 1)
        if (!add) entry.put("group_name", "")
        val body =
            JSONObject()
                .put("is_cancelled", false)
                .put("update_bookshelf_video_list", JSONArray().put(entry))
        if (add)
            body.put(
                "shark_extra",
                JSONObject()
                    .put("enter_from", "MainFragmentActivity")
                    .put("previous_page", "")
                    .put("page_list", "MainFragmentActivity")
                    .put("is_active_behavior", "true")
                    .put("inactive_type", "0"),
            )
        json(
            credentials,
            "/reading/bookapi/bookshelf/video/update/v1/",
            body = body.toString().toByteArray(),
        )
    }

    /**
     * Protocol reference: charlie901208/HGTV feat/phone-login, accountReserves. Keep the two
     * upstream categories separate; an unpublished series is never playable. The upstream
     * pagination contract is unverified, so expose only this requested batch.
     */
    fun reservations(credentials: AccountCredentials, online: Boolean): List<CloudReservation> {
        val raw =
            json(
                credentials,
                "/reading/user/subscribe/list/v0/",
                mapOf(
                    "offset" to "0",
                    "limit" to "20",
                    "is_online" to online.toString(),
                    "tab_type" to "13",
                    "subscribe_order_type" to "0",
                    "swipe_type" to "0",
                    "need_calendar_schema" to "false",
                    "subscribe_offset" to "0",
                ),
            )
        val rows = parseReservations(raw, online)
        if (!online) return rows
        val missing =
            rows.filter { episodeTotal(it.series.badge) == 0 }.map { it.series.id }
        if (missing.isEmpty()) return rows
        // Optional batch metadata: its failure must not hide a valid reservation list.
        val totals =
            runCatching {
                    json(
                            credentials,
                            "/reading/bookapi/multi-detail/v1/",
                            mapOf("book_id" to missing.joinToString(","), "book_type" to "2"),
                        )
                        .optJSONArray("data")
                        ?.objects()
                        .orEmpty()
                        .associate { it.str("book_id") to episodeBadge(it) }
                }
                .getOrDefault(emptyMap())
        return rows.map { row ->
            totals[row.series.id]
                ?.takeIf { it.isNotBlank() }
                ?.let { row.copy(series = row.series.copy(badge = it)) } ?: row
        }
    }

    /** 使用已有云端缓存判断冲突，上传接口返回成功即完成，不额外查询平台进度。 */
    fun syncProgress(
        credentials: AccountCredentials,
        rows: List<CloudProgress>,
        knownHistory: List<CloudProgress>,
        canContinue: () -> Boolean,
    ): CloudProgressSyncResult {
        fun checkActive() {
            if (!canContinue()) throw java.util.concurrent.CancellationException("观看进度同步已取消")
        }
        fun samePosition(expected: CloudProgress, actual: CloudProgress) =
            expected.episodeId == actual.episodeId && expected.episodeIndex == actual.episodeIndex &&
                kotlin.math.abs(expected.position - actual.position) <= 1_000L
        fun newer(expected: CloudProgress, actual: CloudProgress) =
            actual.updatedAt / 1_000 > expected.updatedAt / 1_000

        checkActive()
        val known = knownHistory.associateBy { it.series.id }
        val skipped = mutableListOf<CloudProgress>()
        val attempted = mutableListOf<CloudProgress>()
        for (row in rows) {
            checkActive()
            val cloud = known[row.series.id]
            if (cloud != null && (samePosition(row, cloud) || newer(row, cloud))) {
                skipped += row
                continue
            }
            attempted += row
        }
        val uploaded = mutableListOf<CloudProgress>()
        val failed = mutableListOf<CloudProgress>()
        // 分批发送记录，按各批上传接口的响应统计结果。
        attempted.chunked(20).forEach { batch ->
            checkActive()
            val result = runCatching { uploadProgress(credentials, batch) }
            checkActive()
            result.fold(
                onSuccess = { uploaded += batch },
                onFailure = { error ->
                    if (error is AccountSessionExpiredException) throw error
                    failed += batch
                },
            )
        }
        return CloudProgressSyncResult(uploaded, skipped, failed)
    }

    fun upload(credentials: AccountCredentials, progress: CloudProgress, episodeCount: Int) {
        uploadProgress(credentials, listOf(progress.copy(episodeCount = episodeCount)))
    }

    private fun uploadProgress(credentials: AccountCredentials, rows: List<CloudProgress>) {
        val books = JSONArray()
        rows.forEach { progress ->
            require(
                progress.series.id.matches(Regex("[0-9]{1,30}")) &&
                    progress.episodeId.matches(Regex("[0-9]{1,30}"))
            )
            books.put(
                JSONObject()
                    .put("book_id", progress.series.id)
                    .put("item_id", progress.episodeId)
                    .put("vid_index", progress.episodeIndex + 1)
                    .put("current_play_time", progress.position.coerceAtLeast(0))
                    .put("current_total_time", progress.duration.coerceAtLeast(0))
                    .put("episode_count", progress.episodeCount)
                    .put("read_timestamp_ms", progress.updatedAt)
                    .put("book_type", 2)
                    .put(
                        "progress_rate",
                        if (progress.duration > 0)
                            (progress.position.toDouble() / progress.duration)
                                .coerceIn(0.0, 1.0)
                                .toString()
                        else "0",
                    )
                    .put("player_cumulative_total_duration", progress.position.coerceAtLeast(0))
            )
        }
        val body =
            JSONObject()
                .put("books", books)
                .put("write_mode", 1)
                .toString()
                .toByteArray()
        json(credentials, "/reading/bookapi/read_progress/upload/v1/", body = body)
    }

    companion object {
        /** badge（如「全 50 集」「更新至 12 集」）里的总集数，无法解析时按 0 处理。 */
        private fun episodeTotal(badge: String) =
            Regex("\\d+").findAll(badge).lastOrNull()?.value?.toIntOrNull() ?: 0

        private fun episodeBadge(row: JSONObject): String {
            val count =
                listOf("episode_cnt", "episode_count", "drama_chapter_number")
                    .map { row.optInt(it) }
                    .firstOrNull { it > 0 } ?: 0
            return if (count > 0) "全 $count 集" else ""
        }

        fun parseFavorites(raw: JSONObject): List<CloudFavorite> {
            val data = raw.optJSONObject("data") ?: throw IOException("账户收藏数据格式已变化")
            if (!data.has("video_shelf_info")) throw IOException("账户收藏列表格式已变化")
            val rows =
                if (data.isNull("video_shelf_info")) JSONArray()
                else data.optJSONArray("video_shelf_info") ?: throw IOException("账户收藏列表格式已变化")
            val result =
                rows.objects().mapNotNull { row ->
                    val video = row.optJSONObject("video_data") ?: row
                    val id =
                        video
                            .str("series_id")
                            .ifBlank { row.str("series_id") }
                            .ifBlank { row.str("book_id") }
                    val title =
                        row.str("series_title")
                            .ifBlank { video.str("title") }
                            .ifBlank { row.str("book_name") }
                    if (!id.matches(Regex("[0-9]{1,30}")) || title.isBlank()) return@mapNotNull null
                    val cover =
                        row.str("series_cover_url")
                            .ifBlank { video.str("cover") }
                            .ifBlank { video.str("cover_url") }
                            .ifBlank { video.str("thumb_url") }
                            .ifBlank { row.str("thumb_url") }
                    val count =
                        video.optInt(
                            "episode_cnt",
                            video.optInt("episode_count", row.optInt("episode_cnt")),
                        )
                    val tags =
                        runCatching {
                                JSONArray(row.str("category_schema"))
                                    .objects()
                                    .map { it.str("name") }
                                    .filter(String::isNotBlank)
                                    .take(5)
                                    .joinToString(" · ")
                            }
                            .getOrDefault("")
                            .ifBlank { video.str("category") }
                    val stamp =
                        row.optLong("collect_time").coerceAtLeast(0).let {
                            if (it in 1..9999999999L) it * 1000 else it
                        }
                    CloudFavorite(
                        Series(
                            id,
                            title,
                            cleanUrl(cover),
                            row.str("series_intro")
                                .ifBlank { video.str("video_desc") }
                                .ifBlank { row.str("abstract") },
                            if (count > 0) "全 $count 集" else "",
                            tags,
                        ),
                        stamp,
                    )
                }
            if (rows.length() > 0 && result.isEmpty()) throw IOException("账户收藏条目格式已变化")
            return result.sortedByDescending { it.collectedAt }.distinctBy { it.series.id }
        }

        fun parseReservations(raw: JSONObject, online: Boolean): List<CloudReservation> {
            val data = raw.optJSONObject("data") ?: throw IOException("预约数据格式已变化，请稍后重试")
            // A null list is the upstream's empty category; missing/non-array data is an error.
            if (!data.has("subscribe_items")) throw IOException("预约列表格式已变化，请稍后重试")
            val rows =
                if (data.isNull("subscribe_items")) JSONArray()
                else data.optJSONArray("subscribe_items") ?: throw IOException("预约列表格式已变化，请稍后重试")
            val result =
                rows
                    .objects()
                    .mapNotNull { row ->
                        val video =
                            row.optJSONObject("subscribe_data")
                                ?: row.optJSONObject("video_data")
                                ?: row
                        val seriesId =
                            video
                                .str("series_id")
                                .ifBlank { row.str("series_id") }
                                .ifBlank { row.str("book_id") }
                        // Unpublished entries use a flat reservation item, without a playable
                        // series ID.
                        // Namespace that key so it can never be mistaken for a playback ID.
                        val id =
                            if (seriesId.matches(Regex("[0-9]{1,30}"))) seriesId
                            else if (
                                !online &&
                                    video === row &&
                                    row.str("item_id").matches(Regex("[0-9]{1,30}"))
                            )
                                "reservation:" + row.str("item_id")
                            else return@mapNotNull null
                        val title =
                            row.str("series_title")
                                .ifBlank { video.str("title") }
                                .ifBlank { video.str("book_name") }
                                .ifBlank { row.str("name") }
                        if (title.isBlank()) return@mapNotNull null
                        if (row.has("is_online") && row.optBoolean("is_online") != online)
                            return@mapNotNull null
                        val cover =
                            row.str("series_cover_url")
                                .ifBlank { video.str("cover") }
                                .ifBlank { video.str("cover_url") }
                                .ifBlank { video.str("thumb_url") }
                        val schedule = ReleaseSchedule.fromItem(row)
                        val stamp = schedule.publishAt
                        val series =
                            Series(
                                id,
                                title,
                                cleanUrl(cover),
                                video
                                    .str("video_desc")
                                    .ifBlank { row.str("abstract") }
                                    .ifBlank { row.str("item_desc") },
                                if (online)
                                    episodeBadge(video)
                                        .ifBlank { episodeBadge(row) }
                                        .ifBlank { "已上线" }
                                else schedule.label,
                                video.str("category"),
                                if (online) null else schedule,
                                reservationContentType(row, video, online),
                                video.optInt("season_index", row.optInt("season_index")).coerceAtLeast(0),
                            )
                        CloudReservation(series, online, stamp, row.str("expected_rec_text"))
                    }
                    .distinctBy { it.series.id }
            if (rows.length() > 0 && result.isEmpty()) throw IOException("预约条目格式已变化，请稍后重试")
            return result
        }

        fun parseProgress(rows: JSONArray): List<CloudProgress> =
            rows
                .objects()
                .mapNotNull { row ->
                    val id = row.str("series_id").ifEmpty { row.str("book_id") }
                    val episode = row.str("vid")
                    if (!id.matches(Regex("[0-9]{1,30}")) || !episode.matches(Regex("[0-9]{1,30}")))
                        return@mapNotNull null
                    val stamp =
                        row.optLong("last_watch_time").let {
                            if (it in 1..9999999999L) it * 1000 else it
                        }
                    CloudProgress(
                        Series(id, ""),
                        episode,
                        (row.optInt("vid_index", 1) - 1).coerceAtLeast(0),
                        row.optLong("current_play_time").coerceAtLeast(0),
                        row.optLong("current_total_time").coerceAtLeast(0),
                        stamp,
                        row.optInt("episode_count").coerceAtLeast(0),
                    )
                }
                .distinctBy { it.series.id }
                .sortedByDescending { it.updatedAt }
    }
}
