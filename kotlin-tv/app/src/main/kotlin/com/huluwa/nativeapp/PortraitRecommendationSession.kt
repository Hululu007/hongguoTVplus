// SPDX-License-Identifier: GPL-3.0-only
package com.huluwa.nativeapp

import android.content.SharedPreferences
import com.hongguotv.core.HomeFeedChannel
import com.hongguotv.core.RecommendationRequestContext
import java.util.UUID

/** 推荐会话属于应用进程，Activity 重建、点击刷新和切频道均复用同一个 UUID。 */
internal object PortraitRecommendationSession {
    private val sessionUuid = UUID.randomUUID().toString()
    private var initialized = false
    private var firstAppLaunch = false
    private var coldStart = true
    private var firstVideoFeedRequest = true

    /** 在资料库加载线程记录首次安装启动；已有资料的升级用户不标记为新用户。 */
    @Synchronized
    fun initialize(prefs: SharedPreferences, emptyLibrary: Boolean) {
        if (initialized) return
        firstAppLaunch = emptyLibrary && !prefs.getBoolean("recommendation-has-launched", false)
        prefs.edit().putBoolean("recommendation-has-launched", true).commit()
        initialized = true
    }

    @Synchronized
    fun request(channel: HomeFeedChannel, screenWidthPx: Int): RecommendationRequestContext {
        val firstVideo = channel == HomeFeedChannel.RECOMMEND && firstVideoFeedRequest
        val context = RecommendationRequestContext(sessionUuid, screenWidthPx, coldStart, firstVideo, firstAppLaunch)
        coldStart = false
        if (firstVideo) firstVideoFeedRequest = false
        return context
    }
}
