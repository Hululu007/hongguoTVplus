// SPDX-License-Identifier: GPL-3.0-only
package com.huluwa.nativeapp

import android.app.Activity
import android.app.Application
import android.content.SharedPreferences
import android.os.Bundle
import com.hongguotv.core.HomeFeedChannel
import com.hongguotv.core.RecommendationRequestContext
import java.util.UUID

/** 推荐会话跨 Activity 复用；后台超过官方 SessionDurationConfig 默认的五分钟后更新。 */
internal object PortraitRecommendationSession : Application.ActivityLifecycleCallbacks {
    private const val BACKGROUND_SESSION_MILLIS = 5 * 60 * 1000L
    private var sessionUuid = UUID.randomUUID().toString()
    private var initialized = false
    private var launchCount = 0
    private var hasRenderedVideo = false
    private var firstVideoFeedRequest = true
    private var startedActivities = 0
    private var enteredBackgroundAt = 0L
    private lateinit var preferences: SharedPreferences

    /** 在资料库线程累计进程启动次数；旧版没有计数时按已使用用户迁移，不补造新用户标记。 */
    @Synchronized
    fun initialize(prefs: SharedPreferences, emptyLibrary: Boolean) {
        if (initialized) return
        preferences = prefs
        val established = prefs.getBoolean("recommendation-has-launched", false) || !emptyLibrary
        val previousCount = prefs.getInt("recommendation-launch-count", if (established) 2 else 0).coerceAtLeast(0)
        launchCount = if (previousCount == Int.MAX_VALUE) previousCount else previousCount + 1
        hasRenderedVideo = prefs.getBoolean("recommendation-video-rendered", false)
        prefs.edit().putInt("recommendation-launch-count", launchCount)
            .putBoolean("recommendation-has-launched", true).commit()
        initialized = true
    }

    /** 官方 has_series_mall_video_started 在真正出首帧时更新，预取及准备成功均不算。 */
    @Synchronized
    fun markVideoRendered() {
        if (!initialized || hasRenderedVideo) return
        hasRenderedVideo = true
        preferences.edit().putBoolean("recommendation-video-rendered", true).apply()
    }

    @Synchronized
    fun request(channel: HomeFeedChannel, screenWidthPx: Int, tabRequest: Boolean): RecommendationRequestContext {
        val firstVideo = tabRequest && channel == HomeFeedChannel.RECOMMEND && firstVideoFeedRequest
        val context = RecommendationRequestContext(sessionUuid, screenWidthPx,
            videoTabColdStart = launchCount == 2 && !hasRenderedVideo,
            firstVideoFeedRequest = firstVideo, firstAppLaunch = launchCount <= 1)
        if (firstVideo) firstVideoFeedRequest = false
        return context
    }

    @Synchronized
    override fun onActivityStarted(activity: Activity) {
        if (startedActivities++ == 0) {
            val elapsed = System.currentTimeMillis() - enteredBackgroundAt
            if (enteredBackgroundAt > 0L && elapsed >= BACKGROUND_SESSION_MILLIS) {
                sessionUuid = UUID.randomUUID().toString()
            }
            enteredBackgroundAt = 0L
        }
    }

    @Synchronized
    override fun onActivityStopped(activity: Activity) {
        startedActivities = (startedActivities - 1).coerceAtLeast(0)
        if (startedActivities == 0 && !activity.isChangingConfigurations) {
            enteredBackgroundAt = System.currentTimeMillis()
        }
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
    override fun onActivityResumed(activity: Activity) = Unit
    override fun onActivityPaused(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
    override fun onActivityDestroyed(activity: Activity) = Unit
}
