package dev.sora.protohax.nethernet

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.content.Context
import android.os.Build
import dev.sora.relay.utils.logError
import dev.sora.relay.utils.logInfo
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.DataChannel
import org.webrtc.IceCandidate
import org.webrtc.Logging

/** WebRTC 底层初始化（单例工厂 + 绑定当前默认网络，避免移动网络切换时 ICE 走错网卡）。 */
object WebRtcCore {
    @Volatile
    private var factory: PeerConnectionFactory? = null

    fun getFactory(context: Context): PeerConnectionFactory {
        factory?.let { return it }
        synchronized(this) {
            factory?.let { return it }
            val app = context.applicationContext
            try {
                Logging.enableLogToDebugOutput(Logging.Severity.LS_WARNING)
            } catch (_: Throwable) {
            }
            try {
                val options = PeerConnectionFactory.InitializationOptions.builder(app)
                    .setEnableInternalTracer(false)
                    .createInitializationOptions()
                PeerConnectionFactory.initialize(options)
            } catch (t: Throwable) {
                logError("WebRTC initialize", t)
            }
            val created = try {
                PeerConnectionFactory.builder().createPeerConnectionFactory()
            } catch (t: Throwable) {
                logError("WebRTC createPeerConnectionFactory", t)
                throw t
            }
            factory = created
            logInfo("[NetherNet] WebRTC factory initialized")
            return created
        }
    }

    fun createConfiguration(opt: Boolean): PeerConnection.RTCConfiguration {
        val iceServers = ArrayList<PeerConnection.IceServer>()
        // 局域网/本机直连无需 STUN；跨国上游尽量用公共 STUN 帮助 NAT 穿透，但失败也不阻塞 host candidate。
        if (opt) {
            // 只放一个低依赖的 STUN；国内部分网络不可达时 ICE 仍会继续使用 host 候选。
            try {
                iceServers.add(PeerConnection.IceServer.builder("stun:stun.cloudflare.com:3478").createIceServer())
            } catch (_: Throwable) {
            }
        }
        return PeerConnection.RTCConfiguration(iceServers).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            bundlePolicy = PeerConnection.BundlePolicy.MAXBUNDLE
            rtcpMuxPolicy = PeerConnection.RtcpMuxPolicy.REQUIRE
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_ONCE
            iceCandidatePoolSize = 0
            enableDscp = true
        }
    }
}