package dev.sora.protohax.ui.overlay.hud

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import dev.sora.protohax.relay.MinecraftRelay
import dev.sora.protohax.ui.overlay.OverlayManager
import dev.sora.protohax.ui.overlay.dynamicisland.DynamicIslandOverlayManager
import dev.sora.protohax.ui.overlay.dynamicisland.TopCenterOverlayNotification
import dev.sora.protohax.ui.render.ArrayListRenderer
import dev.sora.relay.cheat.module.impl.lumina.LuminaDynamicIsland
import dev.sora.relay.cheat.module.impl.visual.ModuleArrayList

/**
 * HUD 编辑模式：全屏透明浮层，手指触摸滑动 ArrayList 或灵动岛预览调整位置；
 * 屏幕右下角退出按钮返回 HUD 页面。支持多指分触控与主指针跟踪。
 */
@SuppressLint("ViewConstructor")
class HudEditView(context: Context, private val overlayManager: OverlayManager) : View(context) {

    private val density = resources.displayMetrics.density
    private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 14f * density
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setShadowLayer(4f * density, 0f, 0f, Color.BLACK)
    }
    private val subHintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(180, 255, 255, 255)
        textSize = 11f * density
        typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        setShadowLayer(4f * density, 0f, 0f, Color.BLACK)
    }
    private val dimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(70, 0, 0, 0)
    }
    private val exitBg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(235, 40, 45, 58)
    }
    private val exitStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * density
        color = Color.argb(220, 255, 120, 120)
    }
    private val exitText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(255, 255, 220, 220)
        textSize = 15f * density
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
    private val islandBgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val islandAccentPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val islandTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
    private val islandStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * density
        color = Color.argb(170, 255, 255, 255)
    }
    private val exitRect = RectF()
    private val islandRect = RectF()

    private var activePointerId = MotionEvent.INVALID_POINTER_ID
    private var dragging = false
    private var draggingIsland = false
    private var touchingExit = false
    private var downRawX = 0f
    private var downRawY = 0f
    private var startOffsetX = 0
    private var startOffsetY = 0

    init {
        setWillNotDraw(false)
        setBackgroundColor(Color.TRANSPARENT)
    }

    private fun module(): ModuleArrayList? {
        if (!MinecraftRelay.modulesReady) return null
        return MinecraftRelay.moduleManager.modules.filterIsInstance<ModuleArrayList>().firstOrNull()
    }

    private fun islandModule(): LuminaDynamicIsland? {
        if (!MinecraftRelay.modulesReady) return null
        return MinecraftRelay.moduleManager.modules.filterIsInstance<LuminaDynamicIsland>().firstOrNull()
    }

    private fun computeIslandRect(): RectF {
        val mod = islandModule()
        val scale = (mod?.scaleValue ?: 1f).coerceIn(0.5f, 2f)
        val w = 300f * scale * density
        val h = 86f * scale * density
        val cx = width / 2f + TopCenterOverlayNotification.getIslandOffsetX()
        val top = 50f + TopCenterOverlayNotification.getIslandOffsetY() + 16f * density
        islandRect.set(cx - w / 2f, top, cx + w / 2f, top + h)
        return islandRect
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), dimPaint)

        val topInset = resolveTopInsetPx()
        canvas.drawText(if (MinecraftRelay.chineseMode) "HUD 编辑模式 · 拖动 ArrayList / 灵动岛调整位置" else "HUD Edit · Drag ArrayList / DynamicIsland to move",
            16f * density, topInset + 34f * density, hintPaint)
        canvas.drawText(if (MinecraftRelay.chineseMode) "点击右下角按钮退出并返回 HUD 页面" else "Tap the bottom-right button to exit and return",
            16f * density, topInset + 52f * density, subHintPaint)

        try {
            ArrayListRenderer.draw(canvas, context, topInset)
        } catch (_: Throwable) {
            runCatching { ArrayListRenderer.drawFallback(canvas, context, topInset) }
        }

        drawIslandPreview(canvas)

        // 右下角退出按钮
        val btnW = 92f * density
        val btnH = 40f * density
        val right = width - 18f * density
        val bottom = height - 22f * density - resolveBottomInsetPx()
        exitRect.set(right - btnW, bottom - btnH, right, bottom)
        canvas.drawRoundRect(exitRect, 12f * density, 12f * density, exitBg)
        canvas.drawRoundRect(exitRect, 12f * density, 12f * density, exitStroke)
        val fm = exitText.fontMetrics
        val baseline = exitRect.centerY() - (fm.ascent + fm.descent) / 2f
        canvas.drawText(if (MinecraftRelay.chineseMode) "退出" else "Exit", exitRect.centerX(), baseline, exitText)
    }

    private fun drawIslandPreview(canvas: Canvas) {
        val mod = islandModule()
        val scale = (mod?.scaleValue ?: 1f).coerceIn(0.5f, 2f)
        val opacity = (mod?.opacityValue ?: 1f).coerceIn(0.05f, 1f)
        val rect = computeIslandRect()
        val radius = 12f * scale * density

        val bg = (mod?.backgroundColorValue ?: 0x1E1E1E) and 0xFFFFFF
        val accent = (mod?.gradientColor2Value ?: 0xFC3785) and 0xFFFFFF
        val accent2 = (mod?.gradientColor1Value ?: 0xFFE4F2) and 0xFFFFFF
        val text = (mod?.textColorValue ?: 0xF8F8FF) and 0xFFFFFF
        val bgAlpha = (opacity * 235f).toInt().coerceIn(20, 255)
        islandBgPaint.color = Color.argb(bgAlpha, Color.red(bg), Color.green(bg), Color.blue(bg))

        canvas.drawRoundRect(rect, radius, radius, islandBgPaint)
        canvas.drawRoundRect(rect, radius, radius, islandStrokePaint)

        // 图标圆圈（渐变近似）
        val iconSize = 36f * scale * density
        val iconCenterX = rect.left + 12f * scale * density + iconSize / 2f
        val iconCenterY = rect.centerY()
        val iconRect = RectF(iconCenterX - iconSize / 2f, iconCenterY - iconSize / 2f,
            iconCenterX + iconSize / 2f, iconCenterY + iconSize / 2f)
        val grad = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(
            Color.argb((opacity * 255).toInt(), Color.red(accent2), Color.green(accent2), Color.blue(accent2)),
            Color.argb((opacity * 255).toInt(), Color.red(accent), Color.green(accent), Color.blue(accent))
        ))
        grad.shape = GradientDrawable.OVAL
        grad.setBounds(iconRect.left.toInt(), iconRect.top.toInt(), iconRect.right.toInt(), iconRect.bottom.toInt())
        grad.alpha = (opacity * 255).toInt().coerceIn(20, 255)
        grad.draw(canvas)

        islandTextPaint.color = Color.argb((opacity * 255).toInt().coerceIn(20, 255), Color.red(text), Color.green(text), Color.blue(text))
        islandTextPaint.textSize = 14f * scale * density
        val textLeft = rect.left + 12f * scale * density + iconSize + 12f * scale * density
        val titleBase = rect.centerY() - 2f * density
        canvas.drawText("DynamicIsland", textLeft, titleBase, islandTextPaint)
        islandTextPaint.textSize = 10f * scale * density
        islandTextPaint.alpha = (opacity * 180).toInt().coerceIn(20, 255)
        canvas.drawText(if (MinecraftRelay.chineseMode) "灵动岛 · 可拖动" else "HUD Preview · Drag", textLeft, titleBase + 16f * scale * density, islandTextPaint)
    }

    private fun pointerScreenX(event: MotionEvent, index: Int): Float {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) event.getRawX(index) else event.rawX
    }

    private fun pointerScreenY(event: MotionEvent, index: Int): Float {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) event.getRawY(index) else event.rawY
    }

    private fun finishPointer(pointerX: Float, pointerY: Float, allowExitClick: Boolean) {
        if (touchingExit) {
            val shouldExit = allowExitClick && exitRect.contains(pointerX, pointerY)
            touchingExit = false
            if (shouldExit) {
                dragging = false
                draggingIsland = false
                overlayManager.stopHudEditMode()
                return
            }
        }
        if (draggingIsland) {
            draggingIsland = false
            overlayManager.saveIslandOffset(
                TopCenterOverlayNotification.getIslandOffsetX(),
                TopCenterOverlayNotification.getIslandOffsetY()
            )
            overlayManager.invalidateRenderLayer()
        }
        if (dragging) {
            dragging = false
            module()?.let { overlayManager.saveHudOffset(it.hudOffsetX, it.hudOffsetY) }
            overlayManager.invalidateRenderLayer()
        }
        invalidate()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val action = event.actionMasked
        when (action) {
            MotionEvent.ACTION_DOWN -> {
                activePointerId = event.getPointerId(0)
                dragging = false
                draggingIsland = false
                touchingExit = false
                val x = event.x
                val y = event.y
                if (exitRect.contains(x, y)) {
                    touchingExit = true
                    invalidate()
                    return true
                }
                downRawX = pointerScreenX(event, 0)
                downRawY = pointerScreenY(event, 0)
                if (computeIslandRect().contains(x, y)) {
                    draggingIsland = true
                    startOffsetX = TopCenterOverlayNotification.getIslandOffsetX()
                    startOffsetY = TopCenterOverlayNotification.getIslandOffsetY()
                    return true
                }
                val mod = module() ?: return true
                startOffsetX = mod.hudOffsetX
                startOffsetY = mod.hudOffsetY
                dragging = true
                return true
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                return activePointerId != MotionEvent.INVALID_POINTER_ID
            }
            MotionEvent.ACTION_MOVE -> {
                if (activePointerId == MotionEvent.INVALID_POINTER_ID) return true
                val index = event.findPointerIndex(activePointerId)
                if (index < 0) return true
                val rawX = pointerScreenX(event, index)
                val rawY = pointerScreenY(event, index)
                if (draggingIsland) {
                    val newX = (startOffsetX + (rawX - downRawX)).toInt().coerceIn(-2000, 2000)
                    val newY = (startOffsetY + (rawY - downRawY)).toInt().coerceIn(-2000, 2000)
                    TopCenterOverlayNotification.setIslandOffset(newX, newY)
                    DynamicIslandOverlayManager.updateCurrentPosition(newX, newY)
                    invalidate()
                } else if (dragging) {
                    val mod = module() ?: return true
                    mod.hudOffsetX = (startOffsetX + (rawX - downRawX)).toInt().coerceIn(-2000, 2000)
                    mod.hudOffsetY = (startOffsetY + (rawY - downRawY)).toInt().coerceIn(-2000, 2000)
                    invalidate()
                }
                return true
            }
            MotionEvent.ACTION_POINTER_UP -> {
                val upId = event.getPointerId(event.actionIndex)
                if (upId == activePointerId) {
                    val idx = event.actionIndex
                    finishPointer(event.getX(idx), event.getY(idx), allowExitClick = true)
                    activePointerId = MotionEvent.INVALID_POINTER_ID
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (activePointerId != MotionEvent.INVALID_POINTER_ID) {
                    finishPointer(event.x, event.y, allowExitClick = true)
                    activePointerId = MotionEvent.INVALID_POINTER_ID
                }
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                activePointerId = MotionEvent.INVALID_POINTER_ID
                dragging = false
                draggingIsland = false
                touchingExit = false
                invalidate()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun resolveTopInsetPx(): Float {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val insets = rootWindowInsets?.getInsets(WindowInsets.Type.statusBars() or WindowInsets.Type.displayCutout())
            if (insets != null && insets.top > 0) return insets.top.toFloat()
        }
        val resourceId = resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (resourceId > 0) resources.getDimensionPixelSize(resourceId).toFloat() else 0f
    }

    private fun resolveBottomInsetPx(): Float {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val insets = rootWindowInsets?.getInsets(WindowInsets.Type.navigationBars())
            if (insets != null && insets.bottom > 0) return insets.bottom.toFloat()
        }
        return 0f
    }
}
