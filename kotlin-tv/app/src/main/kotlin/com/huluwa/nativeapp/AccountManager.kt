// SPDX-License-Identifier: GPL-3.0-only
package com.huluwa.nativeapp

// 账号状态与云端记录：安全保存登录凭证，读取平台历史，手动或自动上传本机观看进度。

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import android.widget.Toast
import com.hongguotv.core.*
import java.security.GeneralSecurityException
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.SecureRandom
import java.util.Calendar
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/** 登录凭据独立加密保存，不进入片单或本机数据导出。 */
private class AccountStore(private val context: Context) {
    private val prefs = context.getSharedPreferences("cloud_account_secure", Context.MODE_PRIVATE)
    private val alias = "hongguotv.cloud.account.v1"

    private fun key(): SecretKey {
        // Android 5 使用 RSA 包装 AES；系统升级后继续读取同一份密钥。
        if (Build.VERSION.SDK_INT < 23) return legacyKey()
        if (prefs.contains("wrapped_key") || prefs.contains("legacy_key")) return legacyKey()
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            .apply {
                init(
                    KeyGenParameterSpec.Builder(
                            alias,
                            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                        )
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .build()
                )
            }
            .generateKey()
    }

    private fun usesLegacyKey() = Build.VERSION.SDK_INT < 23 ||
        prefs.contains("wrapped_key") || prefs.contains("legacy_key")

    @Suppress("DEPRECATION")
    private fun legacyKey(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val rsaAlias = "$alias.rsa"
        val wrapped = prefs.getString("wrapped_key", null)
        if (!store.containsAlias(rsaAlias)) {
            check(wrapped == null) { "账号加密密钥已丢失，请重新登录" }
            val start = Calendar.getInstance()
            val end = Calendar.getInstance().apply { add(Calendar.YEAR, 30) }
            KeyPairGenerator.getInstance("RSA", "AndroidKeyStore").apply {
                initialize(android.security.KeyPairGeneratorSpec.Builder(context)
                    .setAlias(rsaAlias)
                    .setSubject(javax.security.auth.x500.X500Principal("CN=HongguoTV"))
                    .setSerialNumber(java.math.BigInteger.ONE)
                    .setStartDate(start.time)
                    .setEndDate(end.time)
                    .build())
            }.generateKeyPair()
        }
        val cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding")
        if (wrapped != null) {
            cipher.init(Cipher.DECRYPT_MODE, store.getKey(rsaAlias, null))
            return SecretKeySpec(cipher.doFinal(Base64.decode(wrapped, Base64.NO_WRAP)), "AES")
        }
        // 迁移历史兼容版的随机密钥，包装保存成功后才删除原值，保留原有登录态。
        val raw = prefs.getString("legacy_key", null)?.let { Base64.decode(it, Base64.NO_WRAP) }
            ?: ByteArray(32).also { SecureRandom().nextBytes(it) }
        cipher.init(Cipher.ENCRYPT_MODE, store.getCertificate(rsaAlias).publicKey)
        check(prefs.edit()
            .putString("wrapped_key", Base64.encodeToString(cipher.doFinal(raw), Base64.NO_WRAP))
            .remove("legacy_key")
            .commit()) { "初始化账号加密密钥失败" }
        return SecretKeySpec(raw, "AES")
    }

    fun read(): AccountCredentials? {
        val raw = prefs.getString("session", null) ?: return null
        val bytes = Base64.decode(raw, Base64.NO_WRAP)
        require(bytes.size >= 28) { "登录态数据不完整" }
        val legacy = usesLegacyKey()
        val secret = key()
        fun decrypt(ivSize: Int): ByteArray {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            val iv = bytes.copyOfRange(0, ivSize)
            cipher.init(Cipher.DECRYPT_MODE, secret, if (legacy || Build.VERSION.SDK_INT >= 26) {
                GCMParameterSpec(128, iv)
            } else {
                // 保留现有 API 24/25 Keystore 提供方的兼容参数。
                IvParameterSpec(iv)
            })
            return cipher.doFinal(bytes.copyOfRange(ivSize, bytes.size))
        }
        val plain = try {
            decrypt(12)
        } catch (error: GeneralSecurityException) {
            // 历史 Android 5 提供方可能生成 16 字节 IV；回退仍必须通过 GCM 校验。
            if (!legacy || bytes.size < 32) throw error
            decrypt(16)
        }
        return AccountCredentials.fromJson(String(plain, Charsets.UTF_8))
    }

    fun save(credentials: AccountCredentials) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        val legacy = usesLegacyKey()
        val secret = key()
        if (legacy) {
            val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
            cipher.init(Cipher.ENCRYPT_MODE, secret, GCMParameterSpec(128, iv))
        } else {
            // 新系统的 Keystore 继续自行生成 IV，保持标准版原有加密方式。
            cipher.init(Cipher.ENCRYPT_MODE, secret)
        }
        check(cipher.iv.size == 12) { "账号加密格式不兼容" }
        val raw = cipher.iv + cipher.doFinal(credentials.toJson().toByteArray(Charsets.UTF_8))
        check(prefs.edit().putString("session", Base64.encodeToString(raw, Base64.NO_WRAP)).commit()) {
            "保存登录态失败"
        }
    }

    fun clear() {
        check(prefs.edit().clear().commit()) { "清除登录态失败" }
    }
}

/**
 * 账号管理器：登录、云端历史拉取及本机观看进度同步。
 * 本机与云端记录分别保留；开启自动同步后，后台上传实际播放产生的进度。
 * 同步结果以平台回读为准，云端数据不回写本机。
 */
class AccountManager(
    private val context: Context,
    private val library: Library,
    /** 与内容/播放共用同一台匿名设备：平台按 device_id + iid 放行，各模块不能各注册一台。 */
    signer: com.hongguotv.core.RemoteSigner,
) {
    private companion object {
        const val AUTO_SYNC_INTERVAL_MS = 60_000L
    }
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { task -> Thread(task, "hongguotv-account") }
    private val http =
        okhttp3.OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .callTimeout(30, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    private val client = CloudAccountClient(http, signer)
    private val store = AccountStore(context)
    private val historyStore by lazy { CloudHistoryStore(context.applicationContext) }
    private val syncPrefs by lazy {
        context.applicationContext.getSharedPreferences("cloud_progress_sync_v1", Context.MODE_PRIVATE)
    }
    @Volatile private var autoSyncGeneration = 0
    private val autoSyncPending = linkedMapOf<String, WatchProgress>()
    private val autoSyncQueued = linkedMapOf<String, WatchProgress>()
    private var autoSyncTasks = 0
    private var autoSyncScheduled = false
    private val autoSyncTask = Runnable {
        autoSyncScheduled = false
        flushAutoSync()
    }
    @Volatile private var generation = 0
    @Volatile private var closed = false
    private var credentials: AccountCredentials? = null
    private var profile: CloudProfile? = null
    private var cloudHistory = emptyList<CloudProgress>()
    private var historyOwnerId: String? = null
    private var historyLoaded = false
    private var historyLoading = false
    private var historyError = ""
    private var status = "未登录"
    private var busy = false
    var onAccountChanged: (() -> Unit)? = null

    /** 推荐个性化用的当前凭据；未登录为 null。 */
    val feedCredentials get() = credentials

    val signedIn get() = credentials != null && profile != null

    /** 账号卡与账号中心展示用的昵称；未登录时给出明确兜底，不把内部状态串进标题。 */
    val displayName: String get() = profile?.nickname?.takeIf { it.isNotBlank() } ?: "红果用户"

    /** 云端观看记录数量；只在账号 UI 读取，避免各页面重复解析 accountLabel。 */
    val cloudCount: Int get() = cloudRows().size
    val cloudHistoryLoading: Boolean get() = historyLoading
    val cloudHistoryError: String get() = historyError
    val cloudHistoryReady: Boolean get() = historyLoaded

    val accountLabel: String get() {
        val p = profile
        return when {
            credentials == null -> "红果账号 · 未登录"
            p == null -> "红果账号 · 验证中"
            else -> "${p.nickname} · 云端 ${cloudRows().size} 部"
        }
    }
    val syncStatus get() = status

    /** 账号卡的简短状态文案，不改动内部 status 的详细进度说明。 */
    val cardStatus: String get() = when {
        signedIn -> "已登录"
        busy || accountLabel.contains("验证中") -> "连接中"
        status.contains("过期") -> "已过期"
        else -> "未登录"
    }
    val isBusy get() = busy

    /** 只同步到已登录的红果账号；默认开启，手动关闭的偏好随应用重启保留。 */
    var autoSyncEnabled: Boolean
        get() = StartupSettings.int("accountAutoSync", 1) == 1
        set(value) {
            if (autoSyncEnabled == value) return
            StartupSettings.set("accountAutoSync", if (value) 1 else 0)
            resetAutoSync()
            if (value) {
                val latest = if (library.isLoaded) library.history().firstOrNull() else null
                StartupSettings.set("accountAutoSyncSince", (latest?.updatedAt ?: System.currentTimeMillis()).toString())
                StartupSettings.set("accountAutoSyncOwner", profile?.id.orEmpty())
                resumeAutoSync()
            }
            status = when {
                !value -> "自动同步已关闭"
                signedIn -> "自动同步已开启，观看进度将同步到红果账号"
                else -> "自动同步已开启，登录红果账号后生效"
            }
            toast(status)
        }

    init {
        library.onProgressSaved = ::autoSyncProgress
        restore()
    }

    private fun resetAutoSync() {
        autoSyncGeneration++
        main.removeCallbacks(autoSyncTask)
        autoSyncScheduled = false
        autoSyncPending.clear()
        autoSyncQueued.clear()
        autoSyncTasks = 0
    }

    /** 登录与本机数据均就绪后，恢复本账号自开启开关以来尚未确认的进度。 */
    fun resumeAutoSync() {
        val user = profile ?: return
        if (closed || !autoSyncEnabled || !signedIn || !library.isLoaded) return
        val owner = StartupSettings.string("accountAutoSyncOwner")
        if (owner != user.id) {
            resetAutoSync()
            StartupSettings.set("accountAutoSyncOwner", user.id)
            // 切换账号只接收后续播放产生的进度，不把上一个账号的待同步记录传给新账号。
            if (owner.isNotBlank()) StartupSettings.set("accountAutoSyncSince", System.currentTimeMillis().toString())
        }
        val since = StartupSettings.string("accountAutoSyncSince").toLongOrNull()
            ?: (library.history().firstOrNull()?.updatedAt ?: System.currentTimeMillis()).also {
                // 默认开启同样持久化起点，重启后才能继续处理尚未确认的进度。
                StartupSettings.set("accountAutoSyncSince", it.toString())
            }
        val rows = library.history().filter { it.updatedAt >= since && it.position > 0 }
        val token = generation
        val syncToken = autoSyncGeneration
        worker.execute {
            val pending = rows.filter { it.updatedAt > syncPrefs.getLong("${user.id}:${it.series.id}", 0L) }
            main.post {
                if (closed || token != generation || syncToken != autoSyncGeneration || !autoSyncEnabled) return@post
                pending.forEach { old ->
                    library.progress(old.series.id)?.takeIf { it.updatedAt >= old.updatedAt }?.let {
                        autoSyncProgress(it, immediate = false)
                    }
                }
                flushAutoSync(immediate = true)
            }
        }
    }

    /** 普通检查点合并到每 1 分钟一次；暂停、切集和离开播放时立即提交最新快照。 */
    private fun autoSyncProgress(progress: WatchProgress, immediate: Boolean) {
        if (closed || !autoSyncEnabled || !signedIn || progress.position <= 0) return
        if (!progress.series.id.matches(Regex("[0-9]{1,30}")) || !progress.episodeId.matches(Regex("[0-9]{1,30}"))) return
        if (autoSyncQueued[progress.series.id] != progress) autoSyncPending[progress.series.id] = progress
        if (immediate || progress.completed) flushAutoSync(immediate = true)
        else scheduleAutoSync(AUTO_SYNC_INTERVAL_MS)
    }

    /** 网络恢复时立即重试当前账号仍在等待的进度。 */
    fun retryAutoSync() {
        flushAutoSync(immediate = true)
    }

    private fun scheduleAutoSync(delay: Long) {
        if (closed || autoSyncScheduled || autoSyncTasks > 0 || autoSyncPending.isEmpty()) return
        autoSyncScheduled = true
        main.postDelayed(autoSyncTask, delay)
    }

    private fun cloudProgress(progress: WatchProgress): CloudProgress {
        val count = Regex("\\d+").findAll(progress.series.badge).lastOrNull()?.value?.toIntOrNull() ?: 0
        return CloudProgress(progress.series, progress.episodeId, progress.episodeIndex,
            progress.position, progress.duration, progress.updatedAt, count)
    }

    private fun rememberSynced(userId: String, result: CloudProgressSyncResult) {
        val edit = syncPrefs.edit()
        (result.uploaded + result.skipped).forEach { row ->
            val key = "$userId:${row.series.id}"
            edit.putLong(key, maxOf(syncPrefs.getLong(key, 0L), row.updatedAt))
        }
        // 进度回读确认后再保存检查点，网络失败的记录在下次启动时仍会恢复。
        check(edit.commit()) { "保存云端同步检查点失败" }
    }

    /** 这里的进度只能来自平台回读，剧名与封面复用本机已有元数据。 */
    private fun acceptCloudProgress(rows: List<CloudProgress>) {
        val known = cloudHistory.associate { it.series.id to it.series }.toMutableMap()
        if (library.isLoaded) library.history().forEach { known[it.series.id] = it.series }
        cloudHistory = rows.map { row ->
            row.copy(series = known[row.series.id] ?: row.series.copy(title = "剧集 ${row.series.id}"))
        }.distinctBy { it.series.id }.sortedByDescending { it.updatedAt }
        historyLoaded = true
        historyError = ""
        persistCloudHistory()
    }

    /** 固定主线程快照后排入账号工作线程，后台写 SP 不阻塞卡片展示。 */
    private fun persistCloudHistory() {
        val account = credentials ?: return
        val user = profile ?: return
        val rows = cloudHistory
        val token = generation
        historyOwnerId = user.id
        worker.execute {
            if (token != generation) return@execute
            runCatching { historyStore.save(account, user.id, rows) }
                .onFailure { Log.w("HongguoTV", "保存云端记录缓存失败", it) }
        }
    }

    private fun clearCloudHistory() {
        cloudHistory = emptyList()
        historyOwnerId = null
        historyLoaded = false
        historyLoading = false
        historyError = ""
    }

    private fun flushAutoSync(immediate: Boolean = false) {
        val account = credentials ?: return
        val user = profile ?: return
        if (closed || !autoSyncEnabled || autoSyncPending.isEmpty() || (!immediate && autoSyncTasks > 0)) return
        main.removeCallbacks(autoSyncTask)
        autoSyncScheduled = false
        val rows = autoSyncPending.values.toList()
        autoSyncPending.clear()
        rows.forEach { autoSyncQueued[it.series.id] = it }
        val token = generation
        val syncToken = autoSyncGeneration
        autoSyncTasks++
        // 与账号操作共用串行工作线程；只捕获不可变进度，后台不访问主线程持有的片库。
        worker.execute {
            if (token != generation || syncToken != autoSyncGeneration) return@execute
            val result = runCatching {
                client.syncProgress(account, rows.map(::cloudProgress)) {
                    token == generation && syncToken == autoSyncGeneration
                }.also { rememberSynced(user.id, it) }
            }
            main.post {
                if (closed || token != generation || syncToken != autoSyncGeneration) return@post
                autoSyncTasks--
                val retry = result.fold(
                    onSuccess = { confirmed ->
                        acceptCloudProgress(confirmed.history)
                        status = if (confirmed.failed.isEmpty()) "观看进度已自动同步到红果账号"
                            else "部分观看进度尚未在云端确认，将自动重试"
                        val ids = confirmed.failed.map { it.series.id }.toSet()
                        rows.filter { it.series.id in ids }
                    },
                    onFailure = { error ->
                        status = "自动同步暂未完成，将自动重试：${safeError(error)}"
                        Log.w("HongguoTV", "Automatic progress sync failed", error)
                        rows
                    },
                )
                retry.forEach { row ->
                    // 在途期间已经提交的新位置优先，失败的旧快照不能盖回新进度。
                    if ((autoSyncQueued[row.series.id]?.updatedAt ?: 0L) <= row.updatedAt &&
                        (autoSyncPending[row.series.id]?.updatedAt ?: 0L) <= row.updatedAt) {
                        autoSyncPending[row.series.id] = row
                    }
                }
                scheduleAutoSync(AUTO_SYNC_INTERVAL_MS)
            }
        }
    }

    private fun restore() {
        val token = generation
        worker.execute {
            val saved = runCatching { store.read() }
            val cached = saved.getOrNull()?.let { account ->
                runCatching { historyStore.read(account) }
                    .onFailure { Log.w("HongguoTV", "读取云端记录缓存失败", it) }
                    .getOrNull()
            }
            main.post {
                if (closed || token != generation) return@post
                credentials = saved.getOrNull()
                cached?.let {
                    cloudHistory = it.rows
                    historyOwnerId = it.ownerId
                    historyLoaded = true
                }
                status = when {
                    credentials != null -> "登录态已恢复，正在验证…"
                    saved.isFailure -> "登录态无法读取，请重新登录"
                    else -> "未登录"
                }
                changed()
                if (credentials != null) validateAndRefresh()
            }
        }
    }

    private fun validateAndRefresh() {
        val account = credentials ?: return
        if (busy || closed) return
        busy = true
        status = "正在验证登录态…"
        val token = generation
        changed()
        worker.execute {
            if (closed || token != generation) return@execute
            val result = runCatching { client.profile(account) }
            main.post {
                if (closed || token != generation) return@post
                busy = false
                result
                    .onSuccess { user ->
                        if (historyOwnerId != null && historyOwnerId != user.id) {
                            clearCloudHistory()
                            worker.execute {
                                runCatching { historyStore.clear() }
                                    .onFailure { Log.w("HongguoTV", "清除云端记录缓存失败", it) }
                            }
                        }
                        profile = user
                        status = "已登录，正在读取云端历史…"
                        changed()
                        refreshHistory()
                        resumeAutoSync()
                    }
                    .onFailure { error ->
                        Log.w("HongguoTV", "Account validation failed", error)
                        // token 过期，清除登录态
                        credentials = null
                        profile = null
                        clearCloudHistory()
                        worker.execute {
                            runCatching { store.clear(); historyStore.clear() }
                                .onFailure { Log.w("HongguoTV", "清除过期账号缓存失败", it) }
                        }
                        status = "登录态已过期，请重新登录"
                        changed()
                    }
            }
        }
    }

    /** 拉取云端历史，仅作只读展示：不合并不回写本机记录。 */
    fun refreshHistory(onDone: (() -> Unit)? = null) {
        val account = credentials ?: run { onDone?.invoke(); return }
        if (closed || historyLoading) { onDone?.invoke(); return }
        val token = generation
        historyLoading = true
        historyError = ""
        status = "正在读取云端观看历史…"
        changed()
        worker.execute {
            if (closed || token != generation) { main.post { onDone?.invoke() }; return@execute }
            val result = runCatching { client.history(account) }
            main.post {
                if (closed || token != generation) { onDone?.invoke(); return@post }
                historyLoading = false
                result
                    .onSuccess { rows ->
                        cloudHistory = rows.distinctBy { it.series.id }
                            .sortedByDescending { it.updatedAt }
                        historyLoaded = true
                        persistCloudHistory()
                        status = "已读取 ${cloudHistory.size} 部云端观看记录"
                        changed()
                    }
                    .onFailure { error ->
                        historyError = "云端记录加载失败：${safeError(error)}"
                        status = historyError
                        changed()
                    }
                onDone?.invoke()
            }
        }
    }

    /** 云端观看记录（只读）：按更新时间倒序，只保留有播放进度的。 */
    fun cloudRows(): List<CloudProgress> =
        if (credentials == null) emptyList() else cloudHistory.filter { it.position > 0 }

    /** 手动同步使用最新的平台记录判定冲突，只有回读确认的进度才计入成功。 */
    fun syncLocalToCloud(onDone: (pushed: Int, skipped: Int, failed: Int) -> Unit) {
        val account = credentials ?: run { toast("未登录"); return }
        val user = profile ?: run { toast("请先登录红果账号"); return }
        if (closed || busy) { toast("账号操作进行中，请稍候"); return }
        if (!library.isLoaded) { toast("观看记录还在加载，请稍候再试"); return }
        // 片库只在主线程读取，避免播放保存进度时与后台快照竞争。
        val rows = library.history().filter { it.position > 0 }.map(::cloudProgress)
        if (rows.isEmpty()) { onDone(0, 0, 0); return }
        busy = true
        status = "正在把本机记录同步到红果账号…"
        val token = generation
        worker.execute {
            if (closed || token != generation) return@execute
            val result = runCatching {
                client.syncProgress(account, rows) { !closed && token == generation }
                    .also { rememberSynced(user.id, it) }
            }
            main.post {
                if (closed || token != generation) return@post
                busy = false
                result.onSuccess { confirmed ->
                    acceptCloudProgress(confirmed.history)
                    status = "同步完成：已确认 ${confirmed.uploaded.size} 部，跳过 ${confirmed.skipped.size} 部，未确认 ${confirmed.failed.size} 部"
                    onDone(confirmed.uploaded.size, confirmed.skipped.size, confirmed.failed.size)
                }.onFailure { error ->
                    status = "同步未完成：${safeError(error)}"
                    Log.w("HongguoTV", "Manual progress sync failed", error)
                    onDone(0, 0, rows.size)
                }
            }
        }
    }

    fun showLoginDialog(activity: android.app.Activity) {
        if (closed || busy) {
            toast("账号操作进行中，请稍候")
            return
        }
        // 手机竖屏的「我的」和设置页共用新的账号中心；电视端仍保留原来的紧凑选项弹窗，
        // 避免改变遥控器上的入口层级。
        if (PhoneUi.shouldUse(activity)) {
            showPhoneAccountDialog(activity)
            return
        }
        val choices = if (signedIn) listOf("刷新云端记录", "同步本机到云端", "退出红果账号") else listOf("扫码登录")
        TvDialog.choose(
            activity,
            profile?.let { "红果账号 · ${it.nickname}" } ?: "红果账号",
            choices,
            onChoice = { index ->
                if (!signedIn) {
                    qrLogin(activity)
                } else when (index) {
                    0 -> refreshHistory()
                    1 -> syncLocalToCloud { pushed, skipped, failed ->
                        toast(
                            when {
                                failed > 0 -> "同步完成：已确认 $pushed 部，$failed 部未确认或失败"
                                pushed > 0 -> "已上传 $pushed 部到云端${if (skipped > 0) "，$skipped 部云端已是最新" else ""}"
                                else -> "云端已是最新，无需上传"
                            }
                        )
                    }
                    2 -> logout()
                }
            },
        ).show()
    }

    /** 手机账号中心。状态变化后由 MainActivity 重建当前页面；弹窗里的动作只负责触发。 */
    fun showPhoneAccountDialog(activity: android.app.Activity) {
        if (closed || busy) {
            toast("账号操作进行中，请稍候")
            return
        }
        AccountUi.accountDialog(
            activity = activity,
            name = displayName,
            signedIn = signedIn,
            cloudCount = cloudCount,
            status = status,
            onLogin = { qrLogin(activity) },
            onRefresh = { refreshHistory() },
            onSync = { syncLocalToCloud { pushed, skipped, failed ->
                toast(
                    when {
                        failed > 0 -> "同步完成：已确认 $pushed 部，$failed 部未确认或失败"
                        pushed > 0 -> "已上传 $pushed 部到云端${if (skipped > 0) "，$skipped 部云端已是最新" else ""}"
                        else -> "云端已是最新，无需上传"
                    }
                )
            } },
            onLogout = { logout() },
        ).show()
    }

    /** 双按钮结果弹窗：主按钮执行 action，次按钮返回账号页（可选）。 */
    private fun actionDialog(
        activity: android.app.Activity,
        title: String,
        message: String,
        actionLabel: String,
        onAction: () -> Unit,
        backToAccount: Boolean = true,
    ) {
        if (PhoneDialog.shouldUse(activity)) {
            val content = PhoneUi.column(activity)
            lateinit var dialog: android.app.AlertDialog
            content.addView(PhoneDialog.button(activity, actionLabel, primary = true) {
                dialog.dismiss(); onAction()
            }, PhoneUi.lp())
            if (backToAccount) content.addView(PhoneDialog.button(activity, "返回账号") {
                dialog.dismiss(); showLoginDialog(activity)
            }, PhoneUi.lp().apply { topMargin = PhoneUi.dp(activity, 10) })
            dialog = PhoneDialog.sheet(activity, title, message, content)
            dialog.show()
            return
        }
        val dp = { v: Int -> (v * activity.resources.displayMetrics.density).toInt() }
        val content = android.widget.LinearLayout(activity).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            addView(TvDialog.title(activity, title))
            addView(TvDialog.body(activity, message))
        }
        val buttons = android.widget.LinearLayout(activity).apply {
            orientation = android.widget.LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.END
            setPadding(0, dp(14), 0, 0)
        }
        val dialog = android.app.AlertDialog.Builder(activity)
            .setView(TvDialog.card(activity, content))
            .create()
        if (backToAccount) {
            val back = TvDialog.capsuleButton(activity, "返回") {}
            buttons.addView(back, android.widget.LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(12) })
            back.setOnClickListener { dialog.dismiss(); showLoginDialog(activity) }
        }
        val action = TvDialog.capsuleButton(activity, actionLabel) {}
        buttons.addView(action)
        content.addView(buttons)
        TvDialog.styleWindow(activity, dialog) { action.requestFocus() }
        action.setOnClickListener { dialog.dismiss(); onAction() }
        dialog.show()
    }

    fun qrLogin(activity: android.app.Activity) {
        if (closed || busy) { toast("账号操作进行中，请稍候"); return }
        val login = WebLogin(http)
        task(
            { login.qr() },
            { qr ->
                val bitmap = android.graphics.BitmapFactory.decodeByteArray(qr.image, 0, qr.image.size)
                if (bitmap == null) {
                    toast("登录二维码无法显示，请重试")
                    return@task
                }
                val dp = { v: Int -> (v * activity.resources.displayMetrics.density).toInt() }
                val panel = AccountUi.qrDialogBody(activity, bitmap)
                val buttons = android.widget.LinearLayout(activity).apply {
                    orientation = android.widget.LinearLayout.HORIZONTAL
                    gravity = android.view.Gravity.END
                    setPadding(0, dp(14), 0, 0)
                }
                val phone = PhoneDialog.shouldUse(activity)
                val dialog = if (phone) PhoneDialog.sheet(activity, "扫码登录红果账号", "使用红果 App 扫码并确认登录", panel)
                    else android.app.AlertDialog.Builder(activity).setView(TvDialog.card(activity, panel)).create()
                val cancel = if (phone) PhoneDialog.button(activity, "取消") { dialog.dismiss() }
                    else TvDialog.capsuleButton(activity, "取消") { dialog.dismiss() }
                if (phone) {
                    panel.addView(cancel, PhoneUi.lp().apply { topMargin = dp(16) })
                } else {
                    buttons.addView(cancel)
                    panel.addView(buttons)
                    TvDialog.styleWindow(activity, dialog, widthDp = 352, capPx = (activity.resources.displayMetrics.heightPixels * 0.9f).toInt()) { cancel.requestFocus() }
                }
                dialog.show()
                val token = generation
                val deadline = android.os.SystemClock.elapsedRealtime() + qr.expiresIn.coerceIn(1, 300) * 1000L
                var cancelled = false
                busy = true
                status = "等待手机确认扫码登录"
                changed()
                dialog.setOnDismissListener {
                    cancelled = true
                    login.cancel()
                    if (token == generation) {
                        busy = false
                        status = "已取消扫码登录"
                        changed()
                    }
                }
                fun closeQr() {
                    cancelled = true
                    dialog.setOnDismissListener(null)
                    login.cancel()
                    if (token == generation) busy = false
                    dialog.dismiss()
                }
                fun poll() {
                    if (cancelled || closed || token != generation) return
                    if (android.os.SystemClock.elapsedRealtime() >= deadline) {
                        closeQr()
                        status = "二维码已过期，请重新扫码"
                        changed()
                        actionDialog(activity, "二维码已过期", "请刷新二维码，再用手机红果 App 扫码确认。", "刷新二维码", { qrLogin(activity) }, backToAccount = false)
                        return
                    }
                    worker.execute {
                        val result = runCatching {
                            if (login.poll()) validateAccount(login.credentials()) else null
                        }
                        main.post {
                            if (cancelled || closed || token != generation) return@post
                            result
                                .onSuccess { account ->
                                    if (account != null) {
                                        closeQr()
                                        status = "扫码已确认，正在保存登录状态"
                                        changed()
                                        task(
                                            { store.save(account.first); account },
                                            { acceptAccount(it.first, it.second) },
                                            { failure ->
                                                actionDialog(activity, "登录状态保存失败", safeError(failure), "重新扫码", { qrLogin(activity) })
                                            },
                                        )
                                    } else main.postDelayed({ poll() }, 2000)
                                }
                                .onFailure {
                                    closeQr()
                                    status = safeError(it)
                                    changed()
                                    actionDialog(activity, "扫码登录未完成", status, "重新扫码", { qrLogin(activity) })
                                }
                        }
                    }
                }
                main.postDelayed({ poll() }, 1500)
            },
        )
    }

    private fun validateAccount(web: AccountCredentials): Pair<AccountCredentials, CloudProfile> {
        val device = client.registerDevice() ?: throw java.io.IOException("账号设备初始化失败")
        val next = web.copy(deviceId = device.deviceId, installId = device.installId)
        val account = client.profile(next)
        return next to account
    }

    private fun acceptAccount(next: AccountCredentials, account: CloudProfile) {
        resetAutoSync()
        credentials = next
        profile = account
        clearCloudHistory()
        generation++
        worker.execute {
            runCatching { historyStore.clear() }
                .onFailure { Log.w("HongguoTV", "清除旧账号记录缓存失败", it) }
        }
        status = "已登录，正在读取云端历史…"
        changed()
        toast("已登录 ${account.nickname}")
        refreshHistory()
        resumeAutoSync()
    }

    private fun logout() {
        resetAutoSync()
        generation++
        busy = false
        credentials = null
        profile = null
        clearCloudHistory()
        http.dispatcher.cancelAll()
        status = "已退出账号"
        changed()
        worker.execute {
            val result = runCatching { store.clear(); historyStore.clear() }
            main.post { toast(if (result.isSuccess) status else "清除登录态失败，请重试退出") }
        }
    }

    private fun <T> task(
        action: () -> T,
        success: (T) -> Unit,
        failure: (Throwable) -> Unit = { toast(safeError(it)) },
    ) {
        if (busy || closed) return
        busy = true
        val token = generation
        status = "正在连接红果账号…"
        changed()
        worker.execute {
            if (closed || token != generation) return@execute
            val result = runCatching(action)
            main.post {
                if (closed || token != generation) return@post
                busy = false
                result.onSuccess(success).onFailure {
                    status = safeError(it)
                    changed()
                    failure(it)
                }
            }
        }
    }

    private fun toast(value: String) {
        if (!closed) Toast.makeText(context, value, Toast.LENGTH_LONG).show()
    }

    private fun safeError(error: Throwable) = when (error) {
        is java.net.SocketTimeoutException -> "账号接口连接超时，请稍后重试"
        is java.net.UnknownHostException -> "无法连接账号接口，请检查网络"
        else -> error.message.orEmpty().replace(Regex("https?://\\S+"), "[地址]").take(150).ifBlank { "账号操作失败" }
    }

    private fun changed() {
        onAccountChanged?.invoke()
    }

    /** 检测账号登录态：同步调 profile 接口验证 token 是否有效；未登录直接返回提示。 */
    fun checkAccountHealth(): String {
        val cred = credentials ?: return "未登录，跳过"
        val user = client.profile(cred)
        return "登录态有效 · ${user.nickname}"
    }

    /** 检测云端历史接口：同步调 history 接口；未登录直接返回提示。 */
    fun checkCloudHistory(): String {
        val cred = credentials ?: return "未登录，跳过"
        val rows = client.history(cred)
        return "返回 ${rows.size} 条云端观看记录"
    }

    fun destroy() {
        if (closed) return
        // 退出时排入最后一个检查点，清理网络资源必须排在这些上传之后。
        flushAutoSync(immediate = true)
        onAccountChanged = null
        library.onProgressSaved = null
        main.removeCallbacks(autoSyncTask)
        autoSyncScheduled = false
        closed = true
        worker.execute {
            http.dispatcher.cancelAll()
            http.connectionPool.evictAll()
            http.dispatcher.executorService.shutdown()
        }
        worker.shutdown()
    }
}
