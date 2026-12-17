package dev.sora.protohax

import android.annotation.SuppressLint
import android.app.Application
import dev.sora.protohax.relay.netty.log.NettyLoggerFactory
import dev.sora.protohax.relay.service.AppService
import dev.sora.protohax.ui.overlay.OverlayManager
import dev.sora.protohax.ui.theme.ThemeStore
import dev.sora.protohax.util.NetworkOptimizer
import io.netty.util.internal.logging.InternalLoggerFactory

class MyApplication : Application() {

    override fun onCreate() {
        super.onCreate()
		InternalLoggerFactory.setDefaultFactory(NettyLoggerFactory())
        instance = this
        NetworkOptimizer.applyStartupProperties(this)
        ThemeStore.load(this)
    }

    companion object {
        lateinit var instance: MyApplication
            private set

		@SuppressLint("StaticFieldLeak")
		val overlayManager = OverlayManager().also {
			AppService.addListener(it)
		}
    }
}
