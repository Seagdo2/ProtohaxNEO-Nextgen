package dev.sora.protohax.ui.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.os.Build
import android.view.View
import android.view.WindowInsets
import dev.sora.protohax.MyApplication
import dev.sora.protohax.relay.MinecraftRelay
import dev.sora.relay.cheat.module.impl.lumina.LuminaDynamicIsland
import dev.sora.protohax.ui.render.ArrayListRenderer
import dev.sora.relay.cheat.module.EventModuleToggle
import dev.sora.relay.game.GameSession
import dev.sora.relay.game.event.EventManager
import dev.sora.relay.game.event.GameEvent
import dev.sora.relay.game.event.Listenable
import dev.sora.relay.game.event.handle
import dev.sora.relay.utils.logError

class RenderLayerView(context: Context, private val session: GameSession) : View(context), Listenable {

    init {
        // 普通 View 默认可能被跳绘；显式开启后，即使没有背景也能稳定触发 onDraw。
        setWillNotDraw(false)
        // ArrayList / ESP glow and blur use MaskFilter and shadow layers.
        setLayerType(LAYER_TYPE_SOFTWARE, null)
    }

    private var renderErrorLogged = false
    private var useFallbackRenderer = false

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        postInvalidateOnAnimation()
    }

    @SuppressLint("DrawAllocation")
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        val topInset = resolveTopInsetPx()
        val event = EventRender(session, canvas, context)
        try {
            session.eventManager.emit(event)
        } catch (t: Throwable) {
            logRenderError(t)
        }

        try {
            if (useFallbackRenderer) {
                ArrayListRenderer.drawFallback(canvas, context, topInset)
            } else {
                ArrayListRenderer.draw(canvas, context, topInset)
            }
        } catch (t: Throwable) {
            logRenderError(t)
            useFallbackRenderer = true
            runCatching { ArrayListRenderer.drawFallback(canvas, context, topInset) }
        }

        // ArrayList 有滑入/渐出动画，必须每一帧继续请求绘制；模块列表异步加载期间也要持续刷新，
        // 否则首帧遇到空模块列表后会直接停住，再也不画第二帧。
        val arrayListNeedsFrames = runCatching { ArrayListRenderer.needsFrames() }.getOrDefault(false)
        if (event.needRefresh || arrayListNeedsFrames || !MinecraftRelay.modulesReady) {
            postInvalidateOnAnimation()
        }
    }

    private fun logRenderError(t: Throwable) {
        if (!renderErrorLogged) {
            renderErrorLogged = true
            logError("overlay render layer", t)
        }
    }

    /**
     * 窗口使用了 FLAG_LAYOUT_IN_SCREEN，坐标从物理屏幕顶端开始；如果不加状态栏/刘海高度，
     * 右上角 ArrayList 会画在系统状态栏下面而被状态栏遮住（看起来像完全没渲染）。
     */
    private fun resolveTopInsetPx(): Float {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val insets = rootWindowInsets?.getInsets(
                WindowInsets.Type.statusBars() or WindowInsets.Type.displayCutout()
            )
            if (insets != null && insets.top > 0) return insets.top.toFloat()
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val insets = rootWindowInsets
            val cutoutTop = insets?.displayCutout?.safeInsetTop ?: 0
            val statusTop = insets?.stableInsetTop ?: 0
            val top = maxOf(cutoutTop, statusTop)
            if (top > 0) return top.toFloat()
        }
        val resourceId = resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (resourceId > 0) resources.getDimensionPixelSize(resourceId).toFloat() else 0f
    }

    private val handleRefreshRender = handle<EventRefreshRender> {
        invalidate()
    }

    // 快捷方式直接切换模块时不会经过菜单显隐，监听模块开关事件立即请求重绘 ArrayList。
    private val handleModuleToggle = handle<EventModuleToggle> { event ->
        invalidate()
        runCatching {
            val island = MinecraftRelay.moduleManager.modules
                .filterIsInstance<LuminaDynamicIsland>().firstOrNull()
            if (event.module is LuminaDynamicIsland) {
                if (event.targetState) {
                    MyApplication.overlayManager.showDynamicIsland(
                        "灵动岛", "Dynamic Island · LuminaCN", 2500L
                    )
                } else {
                    MyApplication.overlayManager.dismissDynamicIsland()
                }
            } else if (island?.state == true && island.notifyTogglesValue) {
                val subtitle = if (event.targetState) "Enabled" else "Disabled"
                MyApplication.overlayManager.showDynamicIsland(event.module.displayName, subtitle, 1800L)
            }
        }.onFailure { logError("dynamic island notify", it) }
    }

    override val eventManager: EventManager
        get() = session.eventManager

    class EventRender(session: GameSession, val canvas: Canvas, val context: Context, var needRefresh: Boolean = false) : GameEvent(session, "render")

    /**
     * call this event when module needs a refresh for the layer,
     * it won't refresh if you don't call this event or set [needRefresh] to true in [EventRefreshRender]
     */
    class EventRefreshRender(session: GameSession) : GameEvent(session, "refresh_render")
}