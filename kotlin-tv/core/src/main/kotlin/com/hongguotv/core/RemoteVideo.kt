// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.core

import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.Closeable
import java.io.IOException
import java.io.File
import java.io.RandomAccessFile

/** One playback stream. No listening socket or local HTTP service.
 *  Reads are served from an in-memory chunk cache keyed by absolute offset. A daemon
 *  read-ahead thread keeps [aheadBytes] of upcoming chunks downloading in the background,
 *  so playback almost never waits on a network round trip. The reader path and the
 *  read-ahead thread may fetch different chunks in parallel; the same chunk is deduplicated. */
class RemoteVideo(
    private val http: OkHttpClient,
    val info: StreamInfo,
    private val chunkBytes: Int = 2*1024*1024,
    private val aheadBytes: Long = 8*1024*1024L,
): Closeable {
    companion object {
        /** 手动离线库已保存为明文 MP4，直接读私有文件，不请求播放地址或 CDN。 */
        fun fromFile(http: OkHttpClient, file: File, id: String, quality: Int): RemoteVideo {
            if (!file.isFile || file.length() <= 0) throw IOException("离线文件已丢失，请重新下载")
            return RemoteVideo(http, StreamInfo(file.toURI().toString(), null, "离线", idHint = id, qualityNumber = quality)).also {
                it.localFile = file
                it.total = file.length()
                it.prepared = MediaCrypto.Prepared(byteArrayOf(), emptyList())
            }
        }

        /** 直接复用落盘缓存保存的明文头与加密索引，起播无需重新访问取址接口和 CDN。 */
        internal fun fromPrepared(http: OkHttpClient, info: StreamInfo, length: Long, snapshot: MediaCrypto.Prepared): RemoteVideo {
            if (length <= 0 || snapshot.header.size.toLong() > length ||
                MediaCrypto.headerEnd(snapshot.header, length) != snapshot.header.size ||
                snapshot.samples.any { it.start < 0 || it.end <= it.start || it.end > length || it.iv.size != 16 || it.encryptedOffset < 0 } ||
                snapshot.samples.asSequence().zipWithNext().any { (a, b) -> a.end > b.start }) {
                throw IOException("本地视频索引异常")
            }
            return RemoteVideo(http, info, chunkBytes = 256 * 1024).also {
                it.total = length
                it.prepared = snapshot
                it.setPlaybackActive(false)
            }
        }
    }
    var localFile: File? = null
        private set
    val isLocal get() = localFile != null
    @Volatile private var closed=false
    private val calls=mutableSetOf<Call>()
    data class Range(val bytes: ByteArray,val total: Long)
    var total: Long=0; private set
    private lateinit var prepared: MediaCrypto.Prepared
    private val lock=Object()
    private val cache=HashMap<Long,ByteArray>()
    private val fetchingReads=mutableSetOf<Long>()
    private var fetchingAhead=-1L
    private var lastRead=0L
    private var aheadThread: Thread?=null
    private var readAheadEnabled=false
    private var playbackActive=true
    private var hitChunks=0
    private var missChunks=0
    private var readerChunks=0
    private var aheadChunks=0
    private var fetchedBytes=0L
    /** Playback-side counters. Pure JVM module: the app logs this, core never touches android.util.Log. */
    data class Stats(val readerChunks:Int,val aheadChunks:Int,val cacheHits:Int,val cacheMisses:Int,val fetchedBytes:Long) {
        val aheadShare: Int get() { val all=readerChunks+aheadChunks; return if(all==0) 0 else aheadChunks*100/all }
        override fun toString()="$readerChunks reader / $aheadChunks ahead chunks, hit=$cacheHits miss=$cacheMisses, aheadShare=$aheadShare%, fetched=${fetchedBytes/1048576}MB"
    }
    fun stats(): Stats = synchronized(lock) { Stats(readerChunks,aheadChunks,hitChunks,missChunks,fetchedBytes) }

    private fun range(start: Long,end: Long): Range {
        if(closed) throw IOException("播放请求已取消")
        require(start>=0 && end>=start && end-start<8*1024*1024)
        val request=Request.Builder().url(info.url).header("User-Agent",VendorConstants.VIDEO_UA).header("Referer","https://novel.snssdk.com/").header("Range","bytes=$start-$end").header("Accept-Encoding","identity").build()
        val call=http.newCall(request)
        synchronized(calls) { if(closed) throw IOException("播放请求已取消"); calls+=call }
        try {
            return RequestScope.execute(call) { response ->
                if(response.code!=206) throw IOException("视频服务器不支持分段读取（HTTP ${response.code}）")
                val match=Regex("bytes (\\d+)-(\\d+)/(\\d+)").matchEntire(response.header("Content-Range").orEmpty()) ?: throw IOException("视频分段响应异常")
                val (begin,finish,size)=match.destructured
                val full=size.toLong(); val last=minOf(end,full-1)
                if(begin.toLong()!=start || finish.toLong()!=last || full<=0) throw IOException("视频分段范围不匹配")
                if(total!=0L && full!=total) throw IOException("视频资源已变化，请重试")
                val n=(last-start+1).toInt(); val body=response.body ?: throw IOException("视频分段为空")
                val bytes=body.source().readByteArray(n.toLong())
                Range(bytes,full)
            }
        } finally { synchronized(calls) { calls-=call } }
    }
    private fun fetchChunk(start: Long): Range {
        val end=if(total>0) minOf(total,start+chunkBytes)-1 else start+chunkBytes-1L
        return range(start,end)
    }
    private fun inFlightLocked(start: Long)=start in fetchingReads || fetchingAhead==start
    /** Fetch one chunk into the cache from the reader path; waits out an in-flight duplicate. */
    private fun readChunk(start: Long) {
        synchronized(lock) {
            if(closed) throw IOException("播放请求已取消")
            try { while(!closed && inFlightLocked(start) && !cache.containsKey(start)) lock.wait(500) }
            catch(e: InterruptedException) { throw IOException("播放请求已取消") }
            if(closed) throw IOException("播放请求已取消")
            if(cache.containsKey(start)) return
            fetchingReads+=start
        }
        try {
            val chunk=fetchChunk(start)
            synchronized(lock) { if(total==0L) total=chunk.total; if(!closed) cache[start]=chunk.bytes; fetchingReads.remove(start); readerChunks++; fetchedBytes+=chunk.bytes.size; lock.notifyAll() }
        } catch(e: Throwable) {
            synchronized(lock) { fetchingReads.remove(start); lock.notifyAll() }
            throw e
        }
    }
    private fun cached(k: Long)=synchronized(lock) { cache.containsKey(k) }
    /** Chunk bytes from cache. A concurrent eviction (backward seek while read-ahead advances) may drop a
     *  chunk between planning and assembly, so re-fetch instead of trusting the map. */
    private fun chunkOrFetch(k: Long): ByteArray {
        synchronized(lock) { cache[k] }?.let { return it }
        readChunk(k)
        return synchronized(lock) { cache[k] } ?: throw IOException("视频缓存块丢失")
    }
    /** [initialBytes] 传 16KB 到分块大小之间的小值时走轻量首读（对齐参考项目 indexPrefix）：
     *  一次小 range 取索引前缀，容器头更大时再按需续读；默认 0 保持整块读并写入分块缓存。 */
    @Synchronized fun prepare(initialBytes: Int = 0): RemoteVideo {
        if(::prepared.isInitialized) return this
        if(initialBytes in 16 * 1024 until chunkBytes) {
            val head=range(0,(initialBytes-1).toLong())
            if(total==0L) total=head.total
            val end=MediaCrypto.headerEnd(head.bytes,total)
            val header=if(end>head.bytes.size) head.bytes+range(head.bytes.size.toLong(),end-1L).bytes else head.bytes.copyOf(end)
            prepared=MediaCrypto.prepare(header,info.key)
            if(prepared.samples.any { it.end>total }) throw IOException("视频样本超出资源大小")
            return this
        }
        readChunk(0L)
        val first=chunkOrFetch(0L)
        val end=MediaCrypto.headerEnd(first,total)
        val header=if(end>first.size) first+range(first.size.toLong(),end-1L).bytes else first.copyOf(end)
        prepared=MediaCrypto.prepare(header,info.key)
        if(prepared.samples.any { it.end>total }) throw IOException("视频样本超出资源大小")
        return this
    }
    /** 整集落盘缓存用的索引快照：只在 prepare 之后调用，返回改写后的明文头与加密样本索引。 */
    @Synchronized fun preparedSnapshot(): MediaCrypto.Prepared {
        check(::prepared.isInitialized) { "prepare 尚未完成" }
        return prepared
    }
    /** 相邻集只准备索引和媒体开头的一个分块，不启动持续预读。 */
    @Synchronized fun preload(): RemoteVideo {
        prepare()
        val mediaStart=prepared.header.size.toLong()
        if(mediaStart<total) readChunk(mediaStart-mediaStart%chunkBytes)
        return this
    }
    /** Bounded warm-up: parses the header, keeps the first chunk resident, starts read-ahead. */
    @Synchronized fun warm(): RemoteVideo {
        prepare()
        synchronized(lock) { lastRead=0; playbackActive=true; readAheadEnabled=true; ensureAheadLocked(); lock.notifyAll() }
        return this
    }
    /** 相邻集的读取由 Media3 的样本时长目标限制，不启动额外的 8 MiB 后台预读。 */
    fun setPlaybackActive(active: Boolean) {
        if (isLocal) return
        synchronized(lock) {
            if(playbackActive==active) return
            playbackActive=active
            if(!active) { readAheadEnabled=false; evictLocked() }
            lock.notifyAll()
        }
    }
    /** 暂存上一集时停止后台预读，只留开头与最后读取的分块，继续观看时由 read 自动恢复。 */
    fun pauseReadAhead(cancelReads: Boolean=false) {
        synchronized(lock) { readAheadEnabled=false; evictLocked(); lock.notifyAll() }
        // 旧媒体源已移除时中断它尚未返回的读取，缓存及索引继续供新的媒体源使用。
        if(cancelReads) synchronized(calls) { calls.toList().forEach { it.cancel() } }
    }
    private fun ensureAheadLocked() {
        if(aheadBytes<=0 || aheadThread!=null || closed || total<=chunkBytes) return
        val thread=Thread({ aheadLoop() },"RemoteVideo-ahead")
        thread.isDaemon=true; aheadThread=thread; thread.start()
    }
    private fun nextMissingLocked(): Long {
        if(!readAheadEnabled || total<=0) return -1
        val target=minOf(total,lastRead+aheadBytes)
        var at=lastRead-lastRead%chunkBytes
        while(at<target) {
            // prepare 已保留完整索引，不再为 MP4 提取器重新下载索引覆盖的分块。
            if((!::prepared.isInitialized || at+chunkBytes>prepared.header.size) && !cache.containsKey(at) && !inFlightLocked(at)) return at
            at+=chunkBytes
        }
        return -1
    }
    private fun evictLocked() {
        val floor=lastRead-lastRead%chunkBytes
        cache.keys.filter { it!=0L && (if(readAheadEnabled) it<floor || it>=floor+aheadBytes+chunkBytes else it!=floor) }.forEach { cache.remove(it) }
    }
    private fun aheadLoop() {
        while(true) {
            val next: Long
            try {
                next=synchronized(lock) {
                    var candidate=-1L
                    while(!closed && candidate<0L) {
                        candidate=nextMissingLocked()
                        if(candidate<0L) lock.wait()
                    }
                    if(closed) -1L else { fetchingAhead=candidate; candidate }
                }
            } catch(e: InterruptedException) { return }
            if(next<0) return
            try {
                val chunk=fetchChunk(next)
                synchronized(lock) { if(total==0L) total=chunk.total; if(!closed) { cache[next]=chunk.bytes; evictLocked() }; fetchingAhead=-1L; aheadChunks++; fetchedBytes+=chunk.bytes.size; lock.notifyAll() }
            } catch(e: Throwable) {
                synchronized(lock) { fetchingAhead=-1L; lock.notifyAll() }
                if(closed) return
                // 预读失败不影响播放：读取方会自行同步补拉，这里退避后继续
                try { Thread.sleep(1500) } catch(interrupted: InterruptedException) { return }
            }
        }
    }
    fun read(start: Long,length: Int): ByteArray {
        require(length in 1..chunkBytes && start>=0)
        if(closed) throw IOException("播放请求已取消")
        if(start>=total) return byteArrayOf()
        localFile?.let { file ->
            val result = ByteArray(minOf(length.toLong(), total - start).toInt())
            RandomAccessFile(file, "r").use { input -> input.seek(start); input.readFully(result) }
            return result
        }
        val end=minOf(total,start+length)
        synchronized(lock) {
            if(closed) throw IOException("播放请求已取消")
            lastRead=start; readAheadEnabled=playbackActive; if(readAheadEnabled) ensureAheadLocked(); lock.notifyAll()
        }
        val raw=ByteArray((end-start).toInt())
        var pos=start; var written=0
        if(pos<prepared.header.size) {
            val count=(minOf(end,prepared.header.size.toLong())-pos).toInt()
            prepared.header.copyInto(raw,0,pos.toInt(),pos.toInt()+count)
            pos+=count; written+=count
        }
        while(pos<end) {
            val k=pos-pos%chunkBytes
            if(cached(k)) synchronized(lock) { hitChunks++ } else synchronized(lock) { missChunks++ }
            val chunk=chunkOrFetch(k)
            val from=(pos-k).toInt()
            val count=minOf(chunk.size-from,(end-pos).toInt())
            if(count<=0) throw IOException("视频分段数据不完整")
            System.arraycopy(chunk,from,raw,written,count); written+=count; pos+=count
        }
        val decrypted=MediaCrypto.decrypt(raw,start,info.key,prepared)
        synchronized(lock) { lastRead=end-1; evictLocked(); lock.notifyAll() }
        return decrypted
    }
    /** 缩略图读取复用主播放器已有分块，额外下载只保存在本次抽帧内，不改变正片预读位置。 */
    fun previewReader(networkBudgetBytes: Int): (Long, Int) -> ByteArray {
        val previewChunks = mutableMapOf<Long, ByteArray>()
        var budget = networkBudgetBytes
        return read@{ start, length ->
            if (closed) throw IOException("预览片源已关闭")
            if (start >= total) return@read byteArrayOf()
            val end = minOf(start + length, total)
            val bytes = ByteArray((end - start).toInt())
            var position = start
            if (position < prepared.header.size) {
                val count = (minOf(end, prepared.header.size.toLong()) - position).toInt()
                prepared.header.copyInto(bytes, 0, position.toInt(), position.toInt() + count)
                position += count
            }
            while (position < end) {
                val key = position - position % chunkBytes
                val chunk = synchronized(lock) { cache[key] } ?: previewChunks[key] ?: run {
                    val cost = minOf(total - key, chunkBytes.toLong()).toInt()
                    if (cost > budget) throw IOException("目标预览尚未缓存")
                    budget -= cost
                    fetchChunk(key).bytes.also { previewChunks[key] = it }
                }
                val offset = (position - key).toInt()
                val count = minOf(chunk.size - offset, (end - position).toInt())
                if (count <= 0) throw IOException("预览分段数据不完整")
                chunk.copyInto(bytes, (position - start).toInt(), offset, offset + count)
                position += count
            }
            MediaCrypto.decrypt(bytes, start, info.key, prepared)
        }
    }

    override fun close() {
        synchronized(lock) { closed=true; lock.notifyAll() }
        aheadThread?.interrupt()
        synchronized(calls) { closed=true; calls.toList().forEach { it.cancel() }; calls.clear() }
    }
}
