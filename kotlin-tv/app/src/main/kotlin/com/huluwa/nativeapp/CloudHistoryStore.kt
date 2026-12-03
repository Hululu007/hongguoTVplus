// SPDX-License-Identifier: GPL-3.0-only
package com.huluwa.nativeapp

import android.content.Context
import android.util.Base64
import com.hongguotv.core.AccountCredentials
import com.hongguotv.core.CloudProgress
import com.hongguotv.core.Series
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

/** 仅保存最后一次成功读取的云端记录；读写和序列化均由账号工作线程执行。 */
internal class CloudHistoryStore(context: Context) {
    private val prefs = context.getSharedPreferences("cloud_history_cache_v1", Context.MODE_PRIVATE)

    data class Snapshot(val ownerId: String, val rows: List<CloudProgress>)

    // 用登录态摘要绑定快照，冷启动尚未完成账号验证时也不会展示其他账号的缓存。
    private fun sessionKey(account: AccountCredentials): String = Base64.encodeToString(
        MessageDigest.getInstance("SHA-256").digest(account.cookie.toByteArray(Charsets.UTF_8)),
        Base64.NO_WRAP,
    )

    fun read(account: AccountCredentials): Snapshot? {
        val raw = prefs.getString("snapshot", null) ?: return null
        val json = JSONObject(raw)
        if (json.getInt("version") != 1 || json.getString("session") != sessionKey(account)) return null
        val ownerId = json.getString("ownerId")
        require(ownerId.isNotBlank())
        val items = json.getJSONArray("items")
        require(items.length() <= 50)
        val rows = (0 until items.length()).map { index ->
            val row = items.getJSONObject(index)
            CloudProgress(
                Series.fromJson(row.getJSONObject("series")),
                row.getString("episodeId"),
                row.getInt("episodeIndex"),
                row.getLong("position"),
                row.getLong("duration"),
                row.getLong("updatedAt"),
                row.optInt("episodeCount"),
            )
        }
        return Snapshot(ownerId, rows)
    }

    fun save(account: AccountCredentials, ownerId: String, rows: List<CloudProgress>) {
        val json = JSONObject()
            .put("version", 1)
            .put("session", sessionKey(account))
            .put("ownerId", ownerId)
            .put("savedAt", System.currentTimeMillis())
            .put("items", JSONArray(rows.take(50).map { row ->
                JSONObject()
                    .put("series", row.series.toJson())
                    .put("episodeId", row.episodeId)
                    .put("episodeIndex", row.episodeIndex)
                    .put("position", row.position)
                    .put("duration", row.duration)
                    .put("updatedAt", row.updatedAt)
                    .put("episodeCount", row.episodeCount)
            }))
        check(prefs.edit().putString("snapshot", json.toString()).commit()) { "保存云端记录缓存失败" }
    }

    fun clear() {
        check(prefs.edit().clear().commit()) { "清除云端记录缓存失败" }
    }
}
