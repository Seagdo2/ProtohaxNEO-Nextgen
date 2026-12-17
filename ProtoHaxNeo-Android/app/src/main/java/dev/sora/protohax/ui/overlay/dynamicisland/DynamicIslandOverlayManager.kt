package dev.sora.protohax.ui.overlay.dynamicisland

import android.app.Service
import android.content.Context
import android.graphics.Color
import android.hardware.input.InputManager
import android.os.Build
import android.view.WindowManager
import androidx.compose.ui.platform.compositionContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import dev.sora.protohax.ui.components.screen.settings.Settings
import dev.sora.protohax.ui.theme.MyApplicationTheme
import kotlinx.coroutines.launch

/** 管理 LuminaCN 灵动岛悬浮窗的添加、复用与移除。 */
object DynamicIslandOverlayManager {
    var currentContext: Context? = null
        private set

    private var currentWindow: TopCenterOverlayNotification? = null

    fun showNotification(
        context: Context,
        title: String,
        subtitle: String,
        iconRes: Int? = null,
        progressDuration: Long = 2500L,
        style: DynamicIslandStyle = DynamicIslandStyle()
    ) {
        currentContext = context.applicationContext
        try {
            if (currentWindow == null) {
                // 先写入通知状态再挂载 ComposeView，避免首帧 null 触发自动关闭。
                TopCenterOverlayNotification.addNotification(title, subtitle, iconRes, progressDuration, style)
                val window = TopCenterOverlayNotification()
                currentWindow = window
                addWindow(window)
            } else {
                TopCenterOverlayNotification.addNotification(title, subtitle, iconRes, progressDuration, style)
            }
        } catch (t: Throwable) {
            android.util.Log.e("DynamicIsland", "showNotification failed", t)
        }
    }

    fun dismissCurrent() {
        currentWindow?.let { removeWindow(it) }
        currentWindow = null
        TopCenterOverlayNotification.clearNotification()
    }

    /** HUD 编辑器拖动灵动岛时同步更新当前悬浮窗位置。 */
    fun updateCurrentPosition(x: Int, y: Int) {
        val window = currentWindow ?: return
        val context = currentContext ?: return
        runCatching {
            val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            val params = window.layoutParams
            params.x = x
            params.y = 50 + y
            wm.updateViewLayout(window.composeView, params)
        }
    }

    internal fun dismissOverlayWindow(overlayWindow: OverlayWindow) {
        removeWindow(overlayWindow)
        if (overlayWindow === currentWindow) currentWindow = null
    }

    private fun addWindow(overlayWindow: OverlayWindow) {
        val context = currentContext ?: return
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val composeView = overlayWindow.composeView
        composeView.setBackgroundColor(Color.TRANSPARENT)
        // Android 12+ 未信任触摸：把纯展示型灵动岛窗口透明度限制到系统阈值，避免触摸穿透被拦截。
        val params = overlayWindow.layoutParams
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !Settings.trustClicks.getValue(context)) {
            params.alpha = (context.getSystemService(Service.INPUT_SERVICE) as? InputManager)
                ?.maximumObscuringOpacityForTouch ?: 0.8f
        }
        composeView.setContent {
            MyApplicationTheme(isActivity = false) {
                overlayWindow.Content()
            }
        }
        overlayWindow.lifecycleOwner.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
        composeView.setViewTreeLifecycleOwner(overlayWindow.lifecycleOwner)
        composeView.setViewTreeViewModelStoreOwner(object : ViewModelStoreOwner {
            override val viewModelStore: ViewModelStore
                get() = overlayWindow.viewModelStore
        })
        composeView.setViewTreeSavedStateRegistryOwner(overlayWindow.lifecycleOwner)
        composeView.compositionContext = overlayWindow.recomposer
        if (overlayWindow.firstRun) {
            overlayWindow.composeScope.launch { overlayWindow.recomposer.runRecomposeAndApplyChanges() }
            overlayWindow.firstRun = false
        }
        wm.addView(composeView, params)
    }

    private fun removeWindow(overlayWindow: OverlayWindow) {
        val context = currentContext ?: return
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        runCatching { wm.removeView(overlayWindow.composeView) }
    }
}
