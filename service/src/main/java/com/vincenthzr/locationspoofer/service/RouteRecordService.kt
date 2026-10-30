package com.vincenthzr.locationspoofer.service

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.vincenthzr.locationspoofer.data.route.EnvironmentSample
import com.vincenthzr.locationspoofer.data.route.RouteEnvironmentSampler
import com.vincenthzr.locationspoofer.data.route.RouteTrackRecorder
import com.vincenthzr.locationspoofer.data.repository.RouteRecordState
import com.vincenthzr.locationspoofer.utils.CoordinateUtils
import com.vincenthzr.locationspoofer.utils.EnvironmentScanner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/**
 * 录制**真实轨迹**的前台服务：把手机实际走过的位置按 1 Hz 采集下来，
 * 经 [RouteTrackRecorder] 过滤（精度 / 静止抖动 / 转弯 / 点数）后暂存在内存里，
 * 由界面读取并保存进"收藏路线"，之后就能当普通路线拿来模拟。
 *
 * 同时**顺手采集沿途环境数据**（WiFi / 基站 / 蓝牙指纹），经 [RouteEnvironmentSampler]
 * 节流后同样暂存在内存里。这样"走一遍真实路线"就同时得到了路线几何与沿途环境，
 * 之后任何经过这条走廊的模拟都能用上真实环境（匹配规则见 `CollectionRouteMatcher`），
 * 不需要再单独跑一遍路线采集。
 *
 * 几个刻意的设计：
 * - **前台服务 + 定位类型**：录制时用户多半把手机揣兜里、屏幕关掉，后台定位必须靠前台服务；
 *   通知里带"结束录制"按钮，不用回到 App 也能停。
 * - **坐标系**：采集到的是 WGS-84，存进去的一律转成 GCJ-02 —— 与地图选点、
 *   与注入端模拟用的是同一套坐标，不转就会出现几百米的偏差。
 * - **结果不随服务销毁**：`stopSelf()` / 进程回收都不清空轨迹与环境样本，只有显式 [discard] 才清，
 *   避免"录了半天，App 一挂全没了"。
 * - **环境样本只暂存不落库**：落库统一在用户**保存**路线时一次性完成。既有的"路线采集"
 *   是边采边落库，中途放弃就会在环境库里留下垃圾；录制这条路不走那个坑。
 */
class RouteRecordService : Service(), KoinComponent {

    companion object {
        const val ACTION_START = "ACTION_START_ROUTE_RECORD"
        const val ACTION_STOP = "ACTION_STOP_ROUTE_RECORD"

        private const val NOTIFICATION_ID = 1002
        private const val CHANNEL_ID = "RouteRecordChannel"

        /** 采样间隔：走路 1 Hz 足够，再密只是徒增点数 */
        private const val SAMPLE_INTERVAL_MS = 1_000L

        /** 通知刷新间隔：比采样慢一点，避免通知栏一直闪 */
        private const val NOTIFICATION_REFRESH_MS = 2_000L

        /**
         * 环境扫描周期。取 10 秒与既有的"路线采集"保持一致（一轮 WiFi+基站+蓝牙约 2–4 秒，
         * 占空比三成左右，走路时约每 14 米一处，对 50 米覆盖走廊来说粒度足够）。
         */
        private const val ENV_SCAN_INTERVAL_MS = 10_000L

        /** 等待第一个定位点（环境样本必须挂在真实坐标上）的最长时间 */
        private const val FIRST_FIX_TIMEOUT_MS = 30_000L

        private val recorder = RouteTrackRecorder()
        private val environmentSampler = RouteEnvironmentSampler()
        private val _state = MutableStateFlow(RouteRecordState())
        val state: StateFlow<RouteRecordState> = _state.asStateFlow()

        @Volatile var isRunning = false
            private set

        private var startedAtMs = 0L

        /** 已录制的轨迹（GCJ-02）。服务销毁后依然可读，直到 [discard] */
        fun recordedPoints() = recorder.snapshot()

        /** 沿途扫到的环境样本（GCJ-02）。同样只在内存里暂存，保存路线时由 App 落库 */
        fun recordedEnvironment() = environmentSampler.snapshot()

        fun discard() {
            recorder.clear()
            environmentSampler.clear()
            startedAtMs = 0L
            _state.value = RouteRecordState()
        }

        private fun reportError(message: String) {
            _state.value = _state.value.copy(recording = false, error = message)
        }
    }

    private lateinit var locationManager: LocationManager
    private var wakeLock: PowerManager.WakeLock? = null
    private var ticker: ScheduledExecutorService? = null
    private var lastNotificationAt = 0L

    /** 环境扫描用：抓取本身是挂起式的（蓝牙扫描固定 2 秒），所以走协程而不是线程池 */
    private val environmentScanner: EnvironmentScanner by inject()
    private val environmentScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var environmentJob: Job? = null

    /** 最近一个被采纳的轨迹点，环境样本就挂在这个坐标上 */
    @Volatile private var lastAcceptedLat: Double? = null
    @Volatile private var lastAcceptedLng: Double? = null

    private val listener = object : LocationListener {
        override fun onLocationChanged(location: Location) = accept(location)
        override fun onProviderEnabled(provider: String) {}
        override fun onProviderDisabled(provider: String) {}
        @Deprecated("Android 的兼容回调，新系统走 onLocationChanged")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
    }

    override fun onCreate() {
        super.onCreate()
        locationManager = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> stopRecording()
            else -> startRecording()
        }
        return START_STICKY
    }

    @SuppressLint("WakelockTimeout")
    private fun startRecording() {
        if (isRunning) return
        if (!hasLocationPermission()) {
            reportError("missing-location-permission")
            stopSelf()
            return
        }

        startForegroundCompat()
        acquireWakeLock()
        recorder.clear()
        environmentSampler.clear()
        lastAcceptedLat = null
        lastAcceptedLng = null
        startedAtMs = System.currentTimeMillis()
        isRunning = true
        _state.value = RouteRecordState(recording = true)
        requestUpdates()
        startTicker()
        startEnvironmentScanning()
    }

    private fun stopRecording() {
        isRunning = false
        stopUpdates()
        ticker?.shutdownNow()
        ticker = null
        environmentJob?.cancel()
        environmentJob = null
        releaseWakeLock()
        // 保留已录制的点与环境样本：由界面读取后保存或丢弃
        _state.value = _state.value.copy(
            recording = false,
            points = recorder.size,
            distanceM = recorder.totalDistanceM,
            durationSec = durationSec(),
            environmentSamples = environmentSampler.size,
            environmentTruncated = environmentSampler.truncated
        )
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun durationSec(): Long =
        if (startedAtMs == 0L) 0L else ((System.currentTimeMillis() - startedAtMs).coerceAtLeast(0L)) / 1000L

    @SuppressLint("MissingPermission")
    private fun requestUpdates() {
        val providers = buildList {
            if (locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER)) add(LocationManager.GPS_PROVIDER)
            if (locationManager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) add(LocationManager.NETWORK_PROVIDER)
        }
        if (providers.isEmpty()) {
            reportError("location-disabled")
            isRunning = false
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }
        try {
            providers.forEach { provider ->
                locationManager.requestLocationUpdates(
                    provider, SAMPLE_INTERVAL_MS, 0f, listener, Looper.getMainLooper()
                )
            }
            // 先用上次已知点把起点补上，用户按下"录制"时可能还没等到第一个 fix
            providers.firstNotNullOfOrNull { runCatching { locationManager.getLastKnownLocation(it) }.getOrNull() }
                ?.let { accept(it) }
        } catch (error: Throwable) {
            reportError("location-request-failed:${error.javaClass.simpleName}")
            isRunning = false
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun stopUpdates() {
        runCatching { locationManager.removeUpdates(listener) }
    }

    /** 采到一个点：WGS-84 → GCJ-02 → 过滤 → 更新状态 */
    private fun accept(location: Location) {
        if (!isRunning) return
        val gcj = CoordinateUtils.wgs84ToGcj02(location.latitude, location.longitude)
        val accepted = recorder.add(gcj.lat, gcj.lng, location.accuracy.toDouble())
        if (accepted) {
            // 环境样本挂在"最近一个被采纳的轨迹点"上：被过滤掉的抖动点不要拿去做采样坐标，
            // 否则会在同一个地方按抖动幅度反复触发采样
            lastAcceptedLat = gcj.lat
            lastAcceptedLng = gcj.lng
        }
        _state.value = _state.value.copy(
            recording = true,
            points = recorder.size,
            distanceM = recorder.totalDistanceM,
            durationSec = durationSec(),
            accuracyM = location.accuracy.toDouble(),
            lat = if (accepted) gcj.lat else _state.value.lat,
            lng = if (accepted) gcj.lng else _state.value.lng,
            environmentSamples = environmentSampler.size,
            environmentTruncated = environmentSampler.truncated,
            error = null
        )
        refreshNotification()
    }

    /**
     * 环境采样循环：等第一个定位点 → 按 [ENV_SCAN_INTERVAL_MS] 扫一轮 WiFi / 基站 / 蓝牙。
     *
     * 走协程而不是线程池，是因为扫描本身是挂起式的（蓝牙扫描固定等 2 秒），
     * 这样每轮严格串行，不会出现两轮扫描叠在一起把设备列表互相污染。
     */
    private fun startEnvironmentScanning() {
        environmentJob?.cancel()
        environmentJob = environmentScope.launch {
            // 环境样本必须挂在真实坐标上：还没拿到第一个 fix 时先等（最多等 30 秒）
            val waitStartedAt = System.currentTimeMillis()
            while (isActive && isRunning && lastAcceptedLat == null &&
                System.currentTimeMillis() - waitStartedAt < FIRST_FIX_TIMEOUT_MS
            ) {
                delay(500L)
            }
            while (isActive && isRunning) {
                runCatching { scanEnvironmentOnce() }
                    .onFailure { it.printStackTrace() }
                delay(ENV_SCAN_INTERVAL_MS)
            }
        }
    }

    /** 扫一轮。三路各自失败都不影响其它两路（[EnvironmentScanner] 内部已各自兜底） */
    private suspend fun scanEnvironmentOnce() {
        val lat = lastAcceptedLat ?: return
        val lng = lastAcceptedLng ?: return
        val wifiJson = environmentScanner.scanWifi()
        val cellJson = environmentScanner.scanCell()
        val bluetoothJson = environmentScanner.scanBluetooth()
        environmentSampler.add(
            EnvironmentSample(
                lat = lat,
                lng = lng,
                wifiJson = wifiJson,
                cellJson = cellJson,
                bluetoothJson = bluetoothJson,
                timestamp = System.currentTimeMillis()
            )
        )
        // 无论是否被采纳（间距不足 / 三路全空会被丢）都把最新计数同步出去，
        // 让界面上的"已采 N 处"是真实落点数量
        _state.value = _state.value.copy(
            environmentSamples = environmentSampler.size,
            environmentTruncated = environmentSampler.truncated
        )
    }

    private fun startTicker() {
        ticker?.shutdownNow()
        ticker = Executors.newSingleThreadScheduledExecutor { runnable ->
            Thread(runnable, "LocationSpoofer-RouteRecord").apply { isDaemon = true }
        }.also { executor ->
            executor.scheduleWithFixedDelay({
                if (!isRunning) return@scheduleWithFixedDelay
                _state.value = _state.value.copy(
                    durationSec = durationSec(),
                    points = recorder.size,
                    distanceM = recorder.totalDistanceM
                )
                refreshNotification()
            }, NOTIFICATION_REFRESH_MS, NOTIFICATION_REFRESH_MS, TimeUnit.MILLISECONDS)
        }
    }

    private fun hasLocationPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, android.Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(this, android.Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    private fun startForegroundCompat() {
        val notification = buildNotification()
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            lastNotificationAt = System.currentTimeMillis()
        } catch (error: Throwable) {
            error.printStackTrace()
        }
    }

    private fun refreshNotification() {
        val now = System.currentTimeMillis()
        if (now - lastNotificationAt < NOTIFICATION_REFRESH_MS) return
        lastNotificationAt = now
        runCatching {
            getSystemService(NotificationManager::class.java)
                .notify(NOTIFICATION_ID, buildNotification())
        }
    }

    private fun buildNotification(): android.app.Notification {
        val state = _state.value
        val launchIntent = packageManager.getLaunchIntentForPackage(packageName) ?: Intent()
        val contentIntent = PendingIntent.getActivity(
            this, 0, launchIntent.apply { flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this, 1,
            Intent(this, RouteRecordService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.route_record_title))
            .setContentText(
                getString(
                    R.string.route_record_content,
                    state.points,
                    formatDistance(state.distanceM),
                    formatDuration(state.durationSec)
                )
            )
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setContentIntent(contentIntent)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, getString(R.string.route_record_stop), stopIntent)
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
        // 手机在兜里、屏幕黑着，通知栏是唯一能确认"环境数据也在采"的地方
        if (state.environmentSamples > 0) {
            builder.setSubText(getString(R.string.route_record_env_subtext, state.environmentSamples))
        }
        return builder.build()
    }

    private fun formatDistance(meters: Double): String =
        if (meters >= 1000.0) String.format(Locale.US, "%.2f km", meters / 1000.0)
        else String.format(Locale.US, "%.0f m", meters)

    private fun formatDuration(seconds: Long): String =
        String.format(Locale.US, "%02d:%02d", seconds / 60, seconds % 60)

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.route_record_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply { setShowBadge(false) }
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun acquireWakeLock() {
        try {
            if (wakeLock == null) {
                wakeLock = (getSystemService(Context.POWER_SERVICE) as PowerManager)
                    .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "LocationSpoofer:RouteRecordWakeLock")
                    .apply { setReferenceCounted(false) }
            }
            if (wakeLock?.isHeld == false) wakeLock?.acquire(2 * 60 * 60 * 1000L)
        } catch (error: Throwable) {
            error.printStackTrace()
        }
    }

    private fun releaseWakeLock() {
        runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
        wakeLock = null
    }

    override fun onDestroy() {
        super.onDestroy()
        isRunning = false
        stopUpdates()
        ticker?.shutdownNow()
        ticker = null
        environmentJob?.cancel()
        environmentJob = null
        releaseWakeLock()
        // 注意：这里刻意不清空 recorder / environmentSampler —— 结果要留给界面保存。
        // 也刻意**不**取消 environmentScope：同一实例可能被再次 start（停止与下一次开始挨得很近时），
        // 取消掉会让第二次录制静默地再也扫不到环境数据
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
