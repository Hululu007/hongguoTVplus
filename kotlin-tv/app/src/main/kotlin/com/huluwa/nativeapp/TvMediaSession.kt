// SPDX-License-Identifier: GPL-3.0-only
package com.huluwa.nativeapp

import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper

/** 仅在播放页位于前台时对系统媒体控制开放。 */
class TvMediaSession(
    context: Context,
    onPlay: () -> Unit,
    onPause: () -> Unit,
    onSeek: (Long) -> Unit,
    onStep: (Int) -> Unit,
    onSkip: (Int) -> Unit,
    onStop: () -> Unit,
) {
    private val session=MediaSession(context,"HongguoTV").apply {
        setCallback(object: MediaSession.Callback() {
            override fun onPlay()=onPlay.invoke()
            override fun onPause()=onPause.invoke()
            override fun onSeekTo(pos: Long)=onSeek(pos)
            override fun onFastForward()=onStep(1)
            override fun onRewind()=onStep(-1)
            override fun onSkipToNext()=onSkip(1)
            override fun onSkipToPrevious()=onSkip(-1)
            override fun onStop()=onStop.invoke()
        },Handler(Looper.getMainLooper()))
    }
    private var metadataKey=""
    fun update(title: String,episode: Int,duration: Long,position: Long,speed: Float,state: Int,previous: Boolean,next: Boolean,seekable: Boolean) {
        val key="$title/$episode/$duration"
        if(metadataKey!=key) {
            metadataKey=key
            session.setMetadata(MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE,title).putString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE,title)
                .putString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE,"第 ${episode+1} 集")
                .putLong(MediaMetadata.METADATA_KEY_DURATION,duration).build())
        }
        var actions=PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_STOP
        if(seekable) actions=actions or PlaybackState.ACTION_SEEK_TO or PlaybackState.ACTION_FAST_FORWARD or PlaybackState.ACTION_REWIND
        if(previous) actions=actions or PlaybackState.ACTION_SKIP_TO_PREVIOUS
        if(next) actions=actions or PlaybackState.ACTION_SKIP_TO_NEXT
        session.setPlaybackState(PlaybackState.Builder().setActions(actions).setState(state,position,if(state==PlaybackState.STATE_PLAYING) speed else 0f).build())
        session.isActive=true
    }
    fun deactivate() { session.isActive=false }
    fun release() { session.release() }
}
