package dev.sora.protohax.ui.overlay

import android.annotation.SuppressLint
import android.app.Service
import android.content.Context
import android.graphics.PixelFormat
import android.hardware.input.InputManager
import android.os.Build
import android.provider.Settings as AndroidSettings
import android.content.SharedPreferences
import android.view.*
import android.widget.ImageView
import android.widget.RelativeLayout
import androidx.core.view.isInvisible
import dev.sora.protohax.MyApplication
import dev.sora.protohax.R
import dev.sora.protohax.relay.MinecraftRelay
import dev.sora.protohax.relay.service.ServiceListener
import dev.sora.protohax.ui.components.screen.settings.Settings
import dev.sora.protohax.ui.overlay.menu.ConfigureMenu
import dev.sora.protohax.ui.overlay.hud.HudEditView
import dev.sora.protohax.ui.overlay.dynamicisland.DynamicIslandOverlayManager
import dev.sora.protohax.ui.overlay.dynamicisland.DynamicIslandStyle
import dev.sora.protohax.ui.overlay.dynamicisland.TopCenterOverlayNotification
import dev.sora.relay.cheat.module.impl.lumina.LuminaDynamicIsland
import dev.sora.relay.cheat.module.impl.visual.ModuleArrayList
import dev.sora.relay.cheat.module.CheatModule
import dev.sora.relay.utils.logError
import dev.sora.relay.utils.logInfo
import kotlin.math.abs

class OverlayManager : ServiceListener {

	var currentContext: Context? = null

	val ctx: Context
		get() = currentContext ?: MyApplication.instance

	private var entranceView: View? = null
	private var renderLayerView: View? = null
	private var renderLayer: RenderLayerView? = null

	private val menu = ConfigureMenu(this)
	val shortcuts = mutableListOf<Shortcut>()
	private var hudEditView: HudEditView? = null

	private val hudPrefs: SharedPreferences
		get() = ctx.getSharedPreferences("protohax_hud", Context.MODE_PRIVATE)

	fun loadHudOffset() {
		runCatching {
			if (!MinecraftRelay.modulesReady) return
			val module = MinecraftRelay.moduleManager.modules.filterIsInstance<ModuleArrayList>().firstOrNull() ?: return
			val prefs = MyApplication.instance.getSharedPreferences("protohax_hud", Context.MODE_PRIVATE)
			if (prefs.contains("offset_x")) {
				module.hudOffsetX = prefs.getInt("offset_x", 0)
				module.hudOffsetY = prefs.getInt("offset_y", 0)
			}
			TopCenterOverlayNotification.setIslandOffset(
				prefs.getInt("island_x", 0),
				prefs.getInt("island_y", 0)
			)
			invalidateRenderLayer()
		}.onFailure { logError("load HUD offset", it) }
	}

	fun saveHudOffset(x: Int, y: Int) {
		runCatching {
			MyApplication.instance.getSharedPreferences("protohax_hud", Context.MODE_PRIVATE)
				.edit().putInt("offset_x", x).putInt("offset_y", y).apply()
		}
	}

	fun saveIslandOffset(x: Int, y: Int) {
		runCatching {
			MyApplication.instance.getSharedPreferences("protohax_hud", Context.MODE_PRIVATE)
				.edit().putInt("island_x", x).putInt("island_y", y).apply()
			TopCenterOverlayNotification.setIslandOffset(x, y)
			DynamicIslandOverlayManager.updateCurrentPosition(x, y)
		}
	}

	fun startHudEditMode() {
		if (hudEditView != null) return
		runCatching {
			val context = ctx
			val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
			val params = WindowManager.LayoutParams(
				WindowManager.LayoutParams.MATCH_PARENT,
				WindowManager.LayoutParams.MATCH_PARENT,
				WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
				WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
					WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
					WindowManager.LayoutParams.FLAG_SPLIT_TOUCH or
					WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
				PixelFormat.TRANSLUCENT
			)
			params.gravity = Gravity.TOP or Gravity.START
			val view = HudEditView(context, this)
			wm.addView(view, params)
			hudEditView = view
			menu.visibility = false
			dismissDynamicIsland()
			toggleRenderLayerViewVisibility(false)
		}.onFailure { logError("start HUD edit mode", it) }
	}

	fun stopHudEditMode() {
		val view = hudEditView ?: return
		hudEditView = null
		runCatching {
			val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
			wm.removeView(view)
		}.onFailure { logError("stop HUD edit mode", it) }
		menu.visibility = true
		invalidateRenderLayer()
	}

	fun showDynamicIsland(title: String, subtitle: String, duration: Long = 2500L) {
		val style = runCatching {
			if (!MinecraftRelay.modulesReady) return@runCatching DynamicIslandStyle()
			val module = MinecraftRelay.moduleManager.modules
				.filterIsInstance<LuminaDynamicIsland>().firstOrNull()
				?: return@runCatching DynamicIslandStyle()
			DynamicIslandStyle(
				scale = module.scaleValue,
				opacity = module.opacityValue,
				backgroundColor = module.backgroundColorValue,
				gradientStart = module.gradientColor1Value,
				gradientEnd = module.gradientColor2Value,
				textColor = module.textColorValue
			)
		}.getOrDefault(DynamicIslandStyle())
		DynamicIslandOverlayManager.showNotification(ctx, title, subtitle, null, duration, style)
	}

	fun dismissDynamicIsland() {
		DynamicIslandOverlayManager.dismissCurrent()
	}

	@SuppressLint("ClickableViewAccessibility")
	override fun onServiceStarted() {
		val context = ctx
		val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager

		// Keep this callback idempotent: repeated "connect" taps must not create duplicate overlays.
		if (entranceView != null) {
			entranceView?.visibility = View.VISIBLE
			logInfo("overlay already attached")
			return
		}

		if (!AndroidSettings.canDrawOverlays(context)) {
			logError("overlay permission is not granted; cannot show floating window")
			return
		}

		try {
			val params = WindowManager.LayoutParams(
				WindowManager.LayoutParams.WRAP_CONTENT,
				WindowManager.LayoutParams.WRAP_CONTENT,
				WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
				WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
					WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
					WindowManager.LayoutParams.FLAG_SPLIT_TOUCH or
					WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
				PixelFormat.TRANSLUCENT
			)
			params.gravity = Gravity.TOP or Gravity.START
			params.x = 20
			params.y = 100

			val imageView = ImageView(context).apply {
				setBackgroundResource(R.drawable.ic_launcher_r)
				setImageResource(R.drawable.ic_launch_rou)
				scaleType = ImageView.ScaleType.CENTER_INSIDE
				visibility = View.VISIBLE
				alpha = 1f
			}

			imageView.setOnClickListener {
				MinecraftRelay.updateChineseNew()
				menu.visibility = !menu.visibility
			}

			imageView.draggable(params, wm)

			wm.addView(imageView, params)
			this.entranceView = imageView
			logInfo("overlay entrance view added")
		} catch (t: Throwable) {
			logError("add overlay entrance view", t)
			return
		}

		try {
			startRenderLayer(wm)
		} catch (t: Throwable) {
			logError("add overlay render layer", t)
		}

		try {
			menu.visibility = false
			menu.display(wm, ctx)
		} catch (t: Throwable) {
			logError("add overlay menu", t)
		}

		shortcuts.toList().forEach {
			try {
				it.display(wm)
			} catch (t: Throwable) {
				logError("show overlay shortcut", t)
			}
		}
	}

	private fun startRenderLayer(windowManager: WindowManager) {
		val params = WindowManager.LayoutParams(
			WindowManager.LayoutParams.MATCH_PARENT,
			WindowManager.LayoutParams.MATCH_PARENT,
			WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
			WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_SPLIT_TOUCH or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
			PixelFormat.TRANSLUCENT
		)
		// this will fix https://developer.android.com/about/versions/12/behavior-changes-all#untrusted-touch-events
		if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !Settings.trustClicks.getValue(ctx)) {
			params.alpha = (ctx.getSystemService(Service.INPUT_SERVICE) as? InputManager)?.maximumObscuringOpacityForTouch ?: 0.8f
		}
		params.gravity = Gravity.TOP or Gravity.END
		val layout = RelativeLayout(ctx).apply {
			setBackgroundColor(android.graphics.Color.TRANSPARENT)
			isClickable = false
		}
		val layer = RenderLayerView(ctx, MinecraftRelay.session)
		layout.addView(
			layer,
			ViewGroup.LayoutParams(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT))

		windowManager.addView(layout, params)
		renderLayerView = layout
		renderLayer = layer
	}

	/** 后台模块加载完成 / 模块状态切换后，主动让渲染层画下一帧。 */
	fun invalidateRenderLayer() {
		val layer = renderLayer ?: return
		layer.post { layer.invalidate() }
	}

	fun toggleRenderLayerViewVisibility(state: Boolean) {
		val view = renderLayerView ?: return
		// HUD 编辑模式由 HudEditView 自己绘制 ArrayList 预览，隐藏底层 RenderLayerView 避免重影。
		val effective = if (hudEditView != null) false else state
		if (effective != !view.isInvisible) { // value changed
			view.isInvisible = !effective
		}
		if (effective) {
			invalidateRenderLayer()
		}
	}

	override fun onServiceStopped() {
		val context = ctx
		val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager

		menu.visibility = false
		runCatching { menu.destroy(wm) }
			.onFailure { logError("remove overlay menu", it) }

		hudEditView?.let {
			runCatching { wm.removeView(it) }.onFailure { err -> logError("remove HUD edit view", err) }
		}
		hudEditView = null
		DynamicIslandOverlayManager.dismissCurrent()

		renderLayerView?.let {
			runCatching { wm.removeView(it) }
				.onFailure { err -> logError("remove overlay render layer", err) }
		}
		renderLayerView = null
		renderLayer = null

		entranceView?.let {
			runCatching { wm.removeView(it) }
				.onFailure { err -> logError("remove overlay entrance view", err) }
		}
		entranceView = null

		shortcuts.toList().forEach {
			runCatching { it.remove(wm) }
				.onFailure { err -> logError("remove overlay shortcut", err) }
		}
	}

	fun hasShortcut(module: CheatModule): Boolean {
		return shortcuts.any { it.module == module }
	}

	fun removeShortcut(module: CheatModule): Boolean {
		return shortcuts.removeIf { (it.module == module).also { v ->
			if (v) {
				it.remove(MyApplication.instance.getSystemService(Context.WINDOW_SERVICE) as WindowManager)
			}
		} }
	}

	fun addShortcut(shortcut: Shortcut) {
		if (hasShortcut(shortcut.module)) {
			throw IllegalStateException("Shortcut already exists for module: ${shortcut.module.name}")
		}

		shortcuts.add(shortcut)

		if (renderLayerView != null) {
			shortcut.display(MyApplication.instance.getSystemService(Context.WINDOW_SERVICE) as WindowManager)
		}
	}

	@SuppressLint("ClickableViewAccessibility")
	fun View.draggable(params: WindowManager.LayoutParams, windowManager: WindowManager) {
		var activePointerId = MotionEvent.INVALID_POINTER_ID
		var dragPosX = 0f
		var dragPosY = 0f
		var canDrag = false
		var movedFar = false
		var pressDownTime = 0L

		fun pointerScreenX(event: MotionEvent, index: Int): Float {
			return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) event.getRawX(index) else event.rawX
		}

		fun pointerScreenY(event: MotionEvent, index: Int): Float {
			return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) event.getRawY(index) else event.rawY
		}

		fun finishPointer(v: View, allowClick: Boolean) {
			if (allowClick && canDrag && !movedFar && System.currentTimeMillis() - pressDownTime < 500) {
				v.performClick()
			}
			activePointerId = MotionEvent.INVALID_POINTER_ID
			canDrag = false
		}

		setOnTouchListener { v, event ->
			when (event.actionMasked) {
				MotionEvent.ACTION_DOWN -> {
					activePointerId = event.getPointerId(0)
					dragPosX = pointerScreenX(event, 0)
					dragPosY = pointerScreenY(event, 0)
					pressDownTime = System.currentTimeMillis()
					canDrag = true
					movedFar = false
					true
				}
				MotionEvent.ACTION_POINTER_DOWN -> {
					// 多指分触控：忽略同一窗口上的额外手指，只跟踪按下的主指针。
					activePointerId != MotionEvent.INVALID_POINTER_ID
				}
				MotionEvent.ACTION_MOVE -> {
					if (!canDrag || activePointerId == MotionEvent.INVALID_POINTER_ID) {
						return@setOnTouchListener true
					}
					val index = event.findPointerIndex(activePointerId)
					if (index < 0) {
						return@setOnTouchListener true
					}
					val x = pointerScreenX(event, index)
					val y = pointerScreenY(event, index)
					if (System.currentTimeMillis() - pressDownTime < 500) {
						if (abs(dragPosX - x) > 100 || abs(dragPosY - y) > 100) {
							movedFar = true
							canDrag = false
						}
						// 长按前持续更新基准点，进入拖动时不会出现位置跳变。
						if (canDrag) {
							dragPosX = x
							dragPosY = y
						}
						return@setOnTouchListener true
					}
					params.x += (x - dragPosX).toInt()
					params.y += (y - dragPosY).toInt()
					dragPosX = x
					dragPosY = y
					runCatching { windowManager.updateViewLayout(v, params) }
					true
				}
				MotionEvent.ACTION_POINTER_UP -> {
					val upId = event.getPointerId(event.actionIndex)
					if (upId == activePointerId) {
						finishPointer(v, allowClick = true)
					}
					true
				}
				MotionEvent.ACTION_UP -> {
					if (activePointerId != MotionEvent.INVALID_POINTER_ID) {
						finishPointer(v, allowClick = true)
					}
					true
				}
				MotionEvent.ACTION_CANCEL -> {
					activePointerId = MotionEvent.INVALID_POINTER_ID
					canDrag = false
					true
				}
				else -> activePointerId != MotionEvent.INVALID_POINTER_ID
			}
		}
	}
}
