package dev.sora.protohax.relay.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.WindowManager
import android.widget.Toast
import androidx.core.app.NotificationCompat
import dev.sora.protohax.MyApplication
import dev.sora.protohax.R
import dev.sora.protohax.relay.MinecraftRelay
import dev.sora.protohax.relay.RelayConfig
import dev.sora.protohax.ui.activities.MainActivity
import dev.sora.relay.utils.logError
import dev.sora.relay.utils.logInfo
import java.util.concurrent.Executors

/**
 * 前台服务：启动 Lumina 式局域网中继。
 *
 * 悬浮窗必须在服务一启动就显示，不能依赖中继绑定结果；中继绑定（包含可能的主机名 DNS
 * 解析）全部放到后台线程，避免主线程 NetworkOnMainThreadException / 阻塞导致悬浮窗不创建。
 */
class AppService : Service() {

    lateinit var windowManager: WindowManager

    private val relayExecutor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val relayLock = Any()

    @Volatile
    private var relayStartPending = false
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var lastNetworkDescription = ""
    private var watchdogRunning = false

    private val healthCheckRunnable = Runnable { runHealthCheck() }

    private val watchdogRunnable = object : Runnable {
        override fun run() {
            if (!isActive) return
            runHealthCheck()
            mainHandler.postDelayed(this, WATCHDOG_INTERVAL_MS)
        }
    }

    override fun onCreate() {
        val notificationManager = getSystemService(Service.NOTIFICATION_SERVICE) as NotificationManager
        if (notificationManager.getNotificationChannel(CHANNEL_ID) == null) {
            notificationManager.createNotificationChannel(NotificationChannel(
                CHANNEL_ID, getString(R.string.app_name), NotificationManager.IMPORTANCE_LOW))
        }

        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        MyApplication.overlayManager.currentContext = this
        registerNetworkMonitor()
    }

    override fun onDestroy() {
        logInfo("LAN relay service destroyed")
        mainHandler.removeCallbacks(watchdogRunnable)
        mainHandler.removeCallbacks(healthCheckRunnable)
        watchdogRunning = false
        unregisterNetworkMonitor()
        val wasActive = isActive
        isActive = false
        if (wasActive) {
            notifyServiceStopped()
        }
        runCatching { synchronized(relayLock) { MinecraftRelay.stopRelay() } }
            .onFailure { logError("stop relay on destroy", it) }
        relayExecutor.shutdownNow()
        MyApplication.overlayManager.currentContext = null
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // VPN 加速器/系统内存紧张导致进程被杀后，START_STICKY 会以 null intent 重启服务；
        // 此时按 ACTION_START 恢复中继，而不是直接放弃。
        when (intent?.action) {
            ACTION_STOP -> stopRelayService()
            else -> {
                if (intent == null) logInfo("relay service restarted by system (null intent), restoring")
                handleStart()
            }
        }
        return if (isActive) START_STICKY else START_NOT_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        logInfo("task removed from recents, keeping foreground relay service alive")
        super.onTaskRemoved(rootIntent)
    }

    private fun handleStart() {
        try {
            startForeground(1, createNotification())
        } catch (t: Throwable) {
            logError("startForeground", t)
            isActive = false
            stopSelf()
            return
        }

        isActive = true

        // 1) 先创建悬浮窗（入口图标 / 渲染层 / 菜单），不等待任何网络或中继绑定逻辑。
        notifyServiceStarted()

        // 2) 再在后台线程启动真实 RakNet 中继，DNS 解析与 bind 均不占用主线程。
        startRelayAsync()

        // 3) VPN 切换/系统后台限制时做周期性存活检查与自愈
        if (!watchdogRunning) {
            watchdogRunning = true
            mainHandler.removeCallbacks(watchdogRunnable)
            mainHandler.postDelayed(watchdogRunnable, WATCHDOG_INTERVAL_MS)
        }
    }

    private fun registerNetworkMonitor() {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                onNetworkEvent("onAvailable", network)
            }

            override fun onLost(network: Network) {
                onNetworkEvent("onLost", network)
            }

            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                onNetworkEvent("onCapabilitiesChanged", network)
            }
        }
        try {
            cm.registerDefaultNetworkCallback(callback)
            networkCallback = callback
        } catch (t: Throwable) {
            logError("register network monitor failed", t)
        }
    }

    private fun unregisterNetworkMonitor() {
        val callback = networkCallback ?: return
        networkCallback = null
        runCatching {
            (getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager)
                ?.unregisterNetworkCallback(callback)
        }.onFailure { logError("unregister network monitor failed", it) }
    }

    private fun onNetworkEvent(event: String, network: Network) {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val caps = runCatching { cm?.getNetworkCapabilities(network) }.getOrNull()
        val vpn = caps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
        val wifi = caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        val cellular = caps?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true
        val desc = "vpn=$vpn wifi=$wifi cellular=$cellular"
        if (event != "onCapabilitiesChanged" || desc != lastNetworkDescription) {
            lastNetworkDescription = desc
            logInfo("[Network] $event $desc activeRelay=$isActive")
        }
        // 网络切换后给系统一点时间稳定路由，再做中继/前端存活检查
        if (isActive) {
            mainHandler.removeCallbacks(healthCheckRunnable)
            mainHandler.postDelayed(healthCheckRunnable, 900)
        }
    }

    private fun runHealthCheck() {
        if (!isActive || relayStartPending) return
        try {
            relayExecutor.execute {
                if (!isActive || relayStartPending) return@execute
                synchronized(relayLock) {
                    if (!isActive) return@execute
                    try {
                        MinecraftRelay.ensureRelayAlive()
                    } catch (t: Throwable) {
                        logError("relay health check", t)
                    }
                }
            }
        } catch (t: Throwable) {
            logError("schedule relay health check", t)
        }
    }

    private fun notifyServiceStarted() {
        serviceListeners.toList().forEach { listener ->
            try {
                listener.onServiceStarted()
            } catch (t: Throwable) {
                logError("start callback", t)
            }
        }
        logInfo("service callbacks finished (overlay requested)")
    }

    private fun notifyServiceStopped() {
        serviceListeners.toList().forEach { listener ->
            try {
                listener.onServiceStopped()
            } catch (t: Throwable) {
                logError("stop callback", t)
            }
        }
    }

    private fun startRelayAsync() {
        if (relayStartPending) return
        relayStartPending = true
        try {
            relayExecutor.execute {
                try {
                    synchronized(relayLock) {
                        if (!isActive) return@execute
                        MinecraftRelay.announceRelayUp()
                    }
                    if (isActive) {
                        logInfo("LAN relay ready on 0.0.0.0:${RelayConfig.LAN_PORT} -> ${RelayConfig.host()}:${RelayConfig.port()}")
                    } else {
                        runCatching { synchronized(relayLock) { MinecraftRelay.stopRelay() } }
                    }
                } catch (t: Throwable) {
                    logError("start relay", t)
                    val message = t.message ?: t.javaClass.simpleName
                    mainHandler.post {
                        Toast.makeText(
                            applicationContext,
                            getString(R.string.relay_start_failed, message),
                            Toast.LENGTH_LONG
                        ).show()
                    }
                } finally {
                    relayStartPending = false
                }
            }
        } catch (t: Throwable) {
            relayStartPending = false
            logError("schedule relay start", t)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun stopRelayService() {
        isActive = false
        mainHandler.removeCallbacks(watchdogRunnable)
        mainHandler.removeCallbacks(healthCheckRunnable)
        watchdogRunning = false
        notifyServiceStopped()
        runCatching { synchronized(relayLock) { MinecraftRelay.stopRelay() } }
            .onFailure { logError("stop relay", it) }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun createNotification(): Notification {
        val flag = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT

        val intent = Intent(this, MainActivity::class.java)
        intent.addCategory(Intent.CATEGORY_LAUNCHER)
        intent.action = Intent.ACTION_MAIN
        val pendingIntent = PendingIntent.getActivity(this, 0, intent, flag)

        val stopIntent = Intent(this, AppService::class.java).setAction(ACTION_STOP)
        val pendingIntent1 = PendingIntent.getService(this, 1, stopIntent, flag)

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(getString(R.string.proxy_notification, RelayConfig.LAN_PORT))
            .setSmallIcon(R.drawable.notification_icon)
            .setOngoing(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(pendingIntent)
            .addAction(R.drawable.notification_icon, getString(R.string.dashboard_fab_disconnect), pendingIntent1)
            .build()
    }

    companion object {
        const val ACTION_START = "dev.sora.protohax.relay.start"
        const val ACTION_STOP = "dev.sora.protohax.relay.stop"
        const val CHANNEL_ID = "dev.sora.protohax.NOTIFICATION_CHANNEL_ID"
        const val WATCHDOG_INTERVAL_MS = 15_000L
        const val VPN_MTU = 1500
        const val PRIVATE_VLAN4_CLIENT = "10.13.37.1"
        const val PRIVATE_VLAN6_CLIENT = "1337::1"

        @Volatile
        var isActive = false
        private val serviceListeners = mutableSetOf<ServiceListener>()

        fun addListener(listener: ServiceListener) {
            serviceListeners.add(listener)
        }

        fun removeListener(listener: ServiceListener) {
            serviceListeners.remove(listener)
        }
    }
}
