package com.radium.inkwell

import android.app.Application
import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.ComponentCallbacks2
import com.radium.inkwell.core.cache.ReaderFileCaches
import com.radium.inkwell.data.repo.TranslationEngineInstaller
import com.radium.inkwell.ui.reader.ImageMemory
import com.radium.inkwell.update.UpdateInstaller
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import com.radium.inkwell.data.prefs.AppPrefs
import com.radium.inkwell.data.prefs.ReaderPrefs
import com.radium.inkwell.data.prefs.WebDavPrefs
import com.radium.inkwell.data.repo.BookSourceRepository
import com.radium.inkwell.data.repo.WebDavSyncScheduler
import com.radium.inkwell.data.repo.AUTO_SYNC_MIN_INTERVAL_MS
import com.radium.inkwell.data.repo.runAutoWebDavSync
import com.radium.inkwell.di.appModule
import com.radium.inkwell.util.RunLogRecorder
import com.radium.inkwell.util.UsageLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.delay
import com.radium.inkwell.data.repo.BookRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.serviceLoaderEnabled
import coil3.disk.DiskCache
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import com.radium.inkwell.core.source.guardPrivateNetwork
import okhttp3.OkHttpClient
import okio.Path.Companion.toOkioPath
import org.koin.android.ext.koin.androidContext
import org.koin.core.context.startKoin

class InkwellApp : Application(), SingletonImageLoader.Factory {

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun onCreate() {
        super.onCreate()
        val installed = runCatching { packageManager.getPackageInfo(packageName, 0) }.getOrNull()
        UsageLog.initialize(filesDir.resolve("logs/usage"), installed?.versionName ?: "unknown", installed?.longVersionCode)
        appScope.launch(Dispatchers.IO) { tracePreviousExit() }
        val koin = startKoin {
            androidContext(this@InkwellApp)
            modules(appModule)
        }.koin

        // 预热阅读设置 —— 这一行不是可有可无的。
        //
        // ReaderPrefs.settings 是 stateIn(Eagerly)，注释也一直写着"App 启动即预热"，
        // 但 Koin 的 single 是**懒**的：在此之前全 App 第一个注入它的就是 ReaderViewModel
        // 自己。于是预热永远赢不了自己的构造函数 —— VM 构造时读 .value 拿到的是占位默认值，
        // 用户真实的设置要等 DataStore 从磁盘读完（实测 ~90ms）才落地。结果是**每本书每次
        // 点开都排两遍版**：先按默认边距排一遍，再在 260ms 入场动画的正中间推翻重排，
        // 正文跟着跳一下 —— 白做的那一遍还正好跟动画抢主线程。
        //
        // 放在这里，磁盘那一读提前到冷启动；用户点书时 .value 已是真值，只排一遍。
        koin.get<ReaderPrefs>()
        // App 主题同理（AppPrefs.themeState）：MainActivity 要等它到了才放首帧，越早开读越不用等
        koin.get<AppPrefs>()
        appScope.launch { koin.get<BookRepository>().migrateSeriesManifests() }
        // 预热只做一次。先让首屏完成，后台启动的进程无需解码书源。
        val warmup = appScope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            delay(2_000)
            maintain {
                val repo = koin.get<BookSourceRepository>()
                sourceRepo = repo
                repo.prepareExistingNativeRules()
            }
        }

        // 开发者模式下的运行日志：开关跟着偏好走，设置页拨开关、关开发者模式都在这里生效。
        // 放得靠前 —— 越早起 logcat，越不用担心启动那段被系统缓冲区挤掉
        appScope.launch {
            val recorder = koin.get<RunLogRecorder>()
            koin.get<AppPrefs>().logRecording
                .distinctUntilChanged()
                .collect { on -> withContext(Dispatchers.IO) { if (on) recorder.start() else recorder.stop() } }
        }

        // 首次启动预置几条常见的广告净化规则（默认关闭，用户自己决定开哪条）
        appScope.launch {
            runCatching {
                koin.get<com.radium.inkwell.data.repo.ReplaceRuleRepository>().seedIfEmpty()
            }
        }

        // 冷启动静默同步（已配置 WebDAV 时）；失败不打扰用户。
        // 先把升级前留下的明文口令换成密文，再同步 —— 顺序要紧：同步会读口令，
        // 两件事都在这一个协程里顺序做，不会撞在一起。
        appScope.launch {
            runCatching {
                val webDavPrefs = koin.get<WebDavPrefs>()
                webDavPrefs.migrateSecrets()
                webDavPrefs.migrateOfficialDavUrl()
            }
            // 不推迟：换台设备接着读，靠的就是开 App 当场把对面的进度拉下来 —— 晚几秒，
            // 用户先点开书，读到的是旧进度，随后存下的「更新」的进度反而把对面盖掉。
            scheduleWebDavSync(koin)
            // 两边都没动时这一趟只是一次 HEAD（见 WebDavRepository.syncLocked），不怎么和首帧抢
            autoSync(koin, "startup")
        }

        // 正文缓存的全书架清理：进书时只清那一本，不再打开的书没人管（见 BookRepository.sweepContentCache）。
        // 同样让开冷启动；失败不打扰用户，下次启动再来
        appScope.launch(Dispatchers.IO) {
            delay(COLD_START_SWEEP_DELAY_MS)
            launch { maintain { ReaderFileCaches.maintain(cacheDir) } }
            maintain {
                if (cacheDir.resolve("updates").isDirectory || cacheDir.resolve("update-staging").isDirectory) {
                    koin.get<UpdateInstaller>().pruneInstalledDownloads(this@InkwellApp)
                }
            }
            maintain {
                if (cacheDir.resolve("translation-engine").isDirectory) {
                    koin.get<TranslationEngineInstaller>().pruneInstalledDownloads()
                }
            }
            maintain {
                val days = koin.get<AppPrefs>().cacheAutoPruneDays.first()
                koin.get<BookRepository>().sweepContentCache(days)
            }
            maintain {
                koin.get<com.radium.inkwell.data.source.SourceLoginSessions>()
                    .prune { koin.get<BookSourceRepository>().loginSessionIds() }
            }
        }

        // 退到后台时再同步一次。
        //
        // 从前**只有**冷启动同步：你读完书退出 App，这一程的进度根本没传上去 ——
        // 换台设备接着读，进度还停在上次开 App 的位置。而"读完退出"恰恰是进度变化最大的时刻。
        ProcessLifecycleOwner.get().lifecycle.addObserver(
            object : DefaultLifecycleObserver {
                override fun onStart(owner: LifecycleOwner) {
                    ImageMemory.foreground()
                    warmup.start()
                    UsageLog.event("app.foreground")
                }

                override fun onStop(owner: LifecycleOwner) {
                    UsageLog.event("app.background")
                    warmup.cancel()
                    ImageMemory.background()
                    appScope.launch(Dispatchers.IO) { maintain { ReaderFileCaches.trim(cacheDir) } }
                    // 先把任务交给系统。普通协程继续尝试一次，系统任务负责进程被回收、Doze
                    // 或网络切换后的补偿执行。
                    appScope.launch {
                        scheduleWebDavSync(koin)
                        autoSync(koin, "background")
                    }
                }
            }
        )
    }

    /** 只采集系统提供的结构化原因。历史可能已清除，不能从上次日志中断推断 ANR。 */
    private fun tracePreviousExit() {
        val exit = try {
            getSystemService(ActivityManager::class.java)
                .getHistoricalProcessExitReasons(packageName, 0, 8)
                .firstOrNull { it.processName == Application.getProcessName() }
        } catch (_: RuntimeException) {
            UsageLog.event("app.previous_exit", "reason" to "unavailable")
            return
        }
        val age = exit?.let { System.currentTimeMillis() - it.timestamp }
        if (exit == null || age == null || age !in 0L..604_800_000L) {
            UsageLog.event("app.previous_exit", "reason" to "no_recent_record")
            return
        }
        val reason = when (exit.reason) {
            ApplicationExitInfo.REASON_ANR -> "anr"
            ApplicationExitInfo.REASON_LOW_MEMORY -> "low_memory"
            ApplicationExitInfo.REASON_CRASH -> "crash"
            ApplicationExitInfo.REASON_CRASH_NATIVE -> "native_crash"
            ApplicationExitInfo.REASON_USER_REQUESTED -> "user_requested"
            ApplicationExitInfo.REASON_USER_STOPPED -> "user_stopped"
            ApplicationExitInfo.REASON_SIGNALED -> "signaled"
            ApplicationExitInfo.REASON_EXIT_SELF -> "self"
            ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "resource_usage"
            ApplicationExitInfo.REASON_UNKNOWN -> "unknown"
            else -> "other"
        }
        UsageLog.event("app.previous_exit", "reason" to reason, "reason_code" to exit.reason,
            "age_ms" to age, "importance" to exit.importance, "pss_kb" to exit.pss, "rss_kb" to exit.rss)
    }

    private var lastTrimLevel = -1
    private var lastTrimTime = 0L

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        ImageMemory.trim(level)
        val now = android.os.SystemClock.elapsedRealtime()
        if (level != ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN &&
            (level != lastTrimLevel || now - lastTrimTime >= 60_000)
        ) {
            lastTrimLevel = level
            lastTrimTime = now
            UsageLog.event("app.memory.trim", "level" to level)
        }
        if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND ||
            level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL
        ) {
            sourceRepo?.trimRules()
        }
    }

    @Volatile private var sourceRepo: BookSourceRepository? = null

    /** 各类维护相互独立，某个缓存不可读时继续处理其余目录。 */
    private suspend fun maintain(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // 私有缓存可重建，下一轮再试。
        }
    }

    override fun newImageLoader(context: PlatformContext): ImageLoader =
        ImageLoader.Builder(context)
            // 当前唯一的网络组件在下面显式注册，避免重复发现无网络限制的默认工厂。
            .serviceLoaderEnabled(false)
            .memoryCache { ImageMemory.newCoverCache() }
            .diskCache {
                DiskCache.Builder()
                    .directory(cacheDir.resolve("coil").toOkioPath())
                    .maxSizeBytes(50L * 1024 * 1024)
                    .build()
            }
            .components {
                // 封面地址来自书源（第三方），同样不许打到内网。从前走 Coil 默认的 OkHttp 客户端：
                // coverUrl 写成 http://192.168.1.1/… 就是一次对路由器后台的盲 GET —— 不少路由器的
                // 改设置接口就是 GET。装上与书源抓取同一套拦截
                add(OkHttpNetworkFetcherFactory(callFactory = { OkHttpClient.Builder().guardPrivateNetwork().build() }))
            }
            .build()

    /**
     * 静默同步。失败不打扰用户 —— 自动同步是背景行为，网络不好就下次再说，
     * 弹个错误提示只会让人莫名其妙。
     *
     * 两次同步至少隔 [AUTO_SYNC_MIN_INTERVAL_MS]：来回切前后台会反复触发 onStop，
     * 每次都全量传一遍纯属浪费流量。
     */
    private suspend fun autoSync(koin: org.koin.core.Koin, trigger: String) {
        runAutoWebDavSync(koin, trigger)
    }

    /** 仅为已配置且开启自动同步的 WebDAV 注册系统任务，配置读取失败也不能影响前台。 */
    private suspend fun scheduleWebDavSync(koin: org.koin.core.Koin) {
        maintain {
            val config = koin.get<WebDavPrefs>().config.first()
            WebDavSyncScheduler.refresh(this@InkwellApp, config)
        }
    }

    private companion object {
        const val COLD_START_SWEEP_DELAY_MS = 10_000L
    }
}
