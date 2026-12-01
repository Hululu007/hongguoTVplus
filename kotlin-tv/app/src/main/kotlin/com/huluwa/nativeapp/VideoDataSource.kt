// SPDX-License-Identifier: GPL-3.0-only
package com.huluwa.nativeapp

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSpec
import com.hongguotv.core.EpisodeDiskCache
import com.hongguotv.core.MediaCrypto
import com.hongguotv.core.RemoteVideo
import java.io.RandomAccessFile

/** 播放取数：完整与部分缓存均按已落盘区间优先读取，缺口回落在线分块读取。 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class VideoDataSource(
    private val video: RemoteVideo,
    private val disk: () -> EpisodeDiskCache? = { null },
    private val readVideo: (Long, Int) -> ByteArray = video::read,
): BaseDataSource(!video.isLocal) {
    private var localInput: RandomAccessFile? = null
    private var position=0L
    private var remaining=0L
    private var opened=false
    private var uri: Uri?=null
    // 磁盘命中时用的元数据快照：解密索引与明文头随条目固定，不随在线地址刷新
    private var meta: EpisodeDiskCache.Meta?=null
    private var activeDisk: EpisodeDiskCache?=null
    private var diskUnavailable=false
    override fun open(spec: DataSpec): Long {
        transferInitializing(spec); uri=spec.uri; position=spec.position
        if(position>video.total) throw java.io.IOException("读取位置超出视频长度")
        remaining=if(spec.length==C.LENGTH_UNSET.toLong()) video.total-position else minOf(spec.length,video.total-position)
        meta=null; activeDisk=null; diskUnavailable=false
        // 本地 MP4 按本次打开复用文件句柄，避免提取器每次读取都重新打开文件。
        video.localFile?.let { file ->
            localInput = RandomAccessFile(file, "r")
            localInput?.seek(position)
        }
        opened=true; transferStarted(spec); return remaining
    }
    override fun read(target: ByteArray,targetOffset: Int,length: Int): Int {
        if(length==0) return 0
        if(remaining==0L) return C.RESULT_END_OF_INPUT
        val want=minOf(length.toLong(),remaining,64*1024L).toInt()
        localInput?.let { input ->
            val count = input.read(target, targetOffset, want)
            if (count <= 0) throw java.io.EOFException("离线视频提前结束")
            position += count; remaining -= count; bytesTransferred(count)
            return count
        }
        // 缓存池可在播放中开关；下载在媒体源打开后完成时，也应从后续读取开始命中。
        val cache=if (video.isLocal) null else disk()
        if(cache!==activeDisk) { activeDisk=cache; meta=null; diskUnavailable=false }
        if(cache!=null && !diskUnavailable) {
            val snapshot=meta ?: cache.readableMeta(video.info.idHint,video.info.qualityNumber)
                ?.takeIf { it.total==video.total && it.key.contentEquals(video.info.key) &&
                    it.header.contentEquals(video.preparedSnapshot().header) &&
                    it.samples.size==video.preparedSnapshot().samples.size }?.also { meta=it }
            if(snapshot!=null) {
                val count=cache.read(video.info.idHint,video.info.qualityNumber,position,target,targetOffset,want,snapshot)
                if(count>0) {
                    val decrypted=MediaCrypto.decrypt(target.copyOfRange(targetOffset,targetOffset+count),position,snapshot.key,snapshot.prepared)
                    decrypted.copyInto(target,targetOffset)
                    position+=count; remaining-=count; bytesTransferred(count); return count
                }
                // 落盘缓存 I/O 异常视为本次打开期间不可用，之后回落在线。
                if(count<0) diskUnavailable=true
            }
        }
        // 按提取器的读取量解密，避免只要几 KB 却同步等待并解密整块 2 MiB。
        val bytes=readVideo(position,want)
        if(bytes.isEmpty()) throw java.io.EOFException("视频分段意外结束")
        bytes.copyInto(target,targetOffset)
        position+=bytes.size; remaining-=bytes.size; bytesTransferred(bytes.size); return bytes.size
    }
    override fun getUri()=uri
    override fun close() {
        val input = localInput
        localInput = null; uri = null; meta = null; activeDisk = null
        try { input?.close() } finally {
            if (opened) { opened = false; transferEnded() }
        }
    }
}
