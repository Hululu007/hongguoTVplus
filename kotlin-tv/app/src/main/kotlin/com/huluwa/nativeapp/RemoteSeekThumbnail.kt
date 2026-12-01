// SPDX-License-Identifier: GPL-3.0-only
package com.huluwa.nativeapp

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaCodec
import android.media.MediaDataSource
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.SystemClock
import androidx.annotation.RequiresApi
import com.hongguotv.core.RequestScope
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.TimeUnit

/** 只从播放源取目标位置的编码关键帧。服务端负责解码并返回 JPEG。 */
internal class RemoteSeekThumbnail(private val cacheDir: File) {
    private val url = BuildConfig.SEEK_PREVIEW_BASE_URL.toHttpUrlOrNull()?.newBuilder()
        ?.addPathSegments("api/public/hongguotv/seek-preview")?.build()
    private val http = OkHttpClient.Builder().connectTimeout(2, TimeUnit.SECONDS)
        .callTimeout(4, TimeUnit.SECONDS).followRedirects(false).followSslRedirects(false).build()
    private var retryAfter = 0L

    fun available() = url != null && SystemClock.elapsedRealtime() >= retryAfter

    @RequiresApi(23)
    fun frame(positionUs: Long, scope: RequestScope, source: MediaDataSource): Bitmap? {
        val endpoint = url ?: return null
        val clip = File.createTempFile("seek-preview-", ".mp4", cacheDir)
        try {
            if (!remux(source, positionUs, scope, clip) || clip.length() !in 12L..MAX_CLIP_BYTES) return null
            val request = Request.Builder().url(endpoint).post(clip.asRequestBody(MP4)).build()
            return scope.run {
                RequestScope.execute(http.newCall(request)) { response ->
                    if (response.code != 200) {
                        if (response.code in listOf(401, 403, 404, 405, 429)) {
                            retryAfter = SystemClock.elapsedRealtime() + 30_000
                            RuntimeLog.add("红果缩略图接口返回 HTTP ${response.code}")
                        }
                        return@execute null
                    }
                    val body = response.body ?: return@execute null
                    val length = body.contentLength()
                    if (length !in 1L..MAX_IMAGE_BYTES || body.contentType()?.subtype != "jpeg") return@execute null
                    val jpeg = body.source().readByteArray(length)
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, bounds)
                    if (bounds.outWidth !in 1..256 || bounds.outHeight !in 1..192) return@execute null
                    BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)
                }
            }
        } finally {
            clip.delete()
        }
    }

    @RequiresApi(23)
    private fun remux(source: MediaDataSource, positionUs: Long, scope: RequestScope, clip: File): Boolean {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(source)
            val track = (0 until extractor.trackCount).firstOrNull { index ->
                extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
            } ?: return false
            extractor.selectTrack(track)
            extractor.seekTo(positionUs, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
            scope.ensureActive()
            if ((extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) == 0) return false
            val frame = ByteBuffer.allocateDirect(MAX_FRAME_BYTES)
            val size = extractor.readSampleData(frame, 0)
            if (size !in 1..MAX_FRAME_BYTES) return false
            val format = extractor.getTrackFormat(track)
            val muxer = MediaMuxer(clip.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            try {
                val rotation = if (format.containsKey(MediaFormat.KEY_ROTATION)) format.getInteger(MediaFormat.KEY_ROTATION) else 0
                if (rotation in listOf(90, 180, 270)) muxer.setOrientationHint(rotation)
                val outputTrack = muxer.addTrack(format)
                muxer.start()
                frame.position(0)
                frame.limit(size)
                val info = MediaCodec.BufferInfo().apply { set(0, size, 0L, MediaCodec.BUFFER_FLAG_KEY_FRAME) }
                muxer.writeSampleData(outputTrack, frame, info)
                // 补一个空结束样本，给唯一的关键帧写入有效持续时间。
                info.set(0, 0, 33_333L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                muxer.writeSampleData(outputTrack, frame, info)
                muxer.stop()
                return true
            } finally {
                muxer.release()
            }
        } finally {
            extractor.release()
        }
    }

    private companion object {
        val MP4 = "video/mp4".toMediaType()
        const val MAX_FRAME_BYTES = 960 * 1024
        const val MAX_CLIP_BYTES = 1024L * 1024
        const val MAX_IMAGE_BYTES = 256L * 1024
    }
}
