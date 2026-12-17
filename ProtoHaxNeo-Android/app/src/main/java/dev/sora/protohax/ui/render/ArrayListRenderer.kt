package dev.sora.protohax.ui.render

import android.content.Context
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import dev.sora.protohax.MyApplication
import dev.sora.protohax.relay.MinecraftRelay
import dev.sora.relay.cheat.module.CheatModule
import dev.sora.relay.cheat.module.impl.visual.ModuleArrayList
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Canvas port of Solstice Visual/Arraylist.cpp，v1.4.0：
 *  - Glow Strength 上限 20；模块文本发光与 Tags 发光独立控制
 *  - Custom 颜色模式：7 色调色板 + 自定义参与变化的颜色数量
 *  - Tags 颜色模式 Follow/Custom（7 色调色板 + 槽位）
 *  - Background 独立边框开关/边框宽度/阴影强度/背景颜色/不透明度/圆角
 *  - HUD 编辑偏移（hudOffsetX/Y）
 */
object ArrayListRenderer {
    private class Entry(
        val module: CheatModule,
        val name: String,
        val setting: String,
        val anim: Float,
        val width: Float,
        val nameWidth: Float
    ) {
        var left = 0f
        var top = 0f
        var right = 0f
        var bottom = 0f
        var lineLeft = 0f
        var color = Color.WHITE
        var tagColor = Color.WHITE
    }

    private val animations = HashMap<String, Float>()
    private var lastFrameNs = 0L
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
    private val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("sans-serif", Typeface.NORMAL)
    }
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val rect = RectF()

    private const val MODE_STATIC = "Static"
    private const val MODE_GRADIENT = "Gradient"
    private const val MODE_RAINBOW = "Rainbow"
    private const val MODE_WAVE = "Wave"
    private const val MODE_PULSE = "Pulse"
    private const val MODE_CUSTOM = "Custom"

    fun isEnabled(): Boolean {
        return MinecraftRelay.moduleManager.modules.any { it is ModuleArrayList && it.state }
    }

    /**
     * 悬浮窗性能优化：静态模式下动画结束后不再请求 60fps 重绘；
     * 仅当列表条目正在滑入/淡出，或使用随时间流动的颜色模式时才持续刷新。
     */
    fun needsFrames(): Boolean {
        if (!isEnabled()) return false
        val arrayList = MinecraftRelay.moduleManager.modules
            .filterIsInstance<ModuleArrayList>().firstOrNull() ?: return false
        // 条目进出动画进行中才请求下一帧。
        if (animations.values.any { it > 0.005f && it < 0.995f }) return true
        // 随时间流动的颜色模式才需要持续刷新；Static 等静止状态不再 60fps 重绘。
        return hasAnyAnimatedColor(arrayList)
    }

    private fun hasAnyAnimatedColor(arrayList: ModuleArrayList): Boolean {
        val mode = arrayList.colorModeValue.choiceName
        return mode != MODE_STATIC && arrayList.colorSpeedValue > 0.001f
    }

    fun draw(canvas: Canvas, context: Context, topInset: Float = 0f) {
        val arrayList = MinecraftRelay.moduleManager.modules
            .filterIsInstance<ModuleArrayList>().firstOrNull()
        if (arrayList == null || !arrayList.state) {
            animations.clear()
            lastFrameNs = 0L
            return
        }

        val density = context.resources.displayMetrics.density
        val scale = arrayList.scaleValue.coerceIn(0.5f, 2f)
        val u = density * scale
        val fontSize = 16f * u
        textPaint.textSize = fontSize
        subPaint.textSize = fontSize
        glowPaint.textSize = fontSize

        val now = System.nanoTime()
        val dt = if (lastFrameNs == 0L) 0.016f else min((now - lastFrameNs) / 1_000_000_000f, 0.05f)
        lastFrameNs = now
        val time = (now % 1_000_000_000_000L) / 1_000_000_000f

        val display = arrayList.displayValue.choiceName
        val visibility = arrayList.visibilityValue.choiceName
        val renderMode = arrayList.renderModeValue
        val glow = arrayList.glowValue
        val textGlowSetting = arrayList.textGlowValue
        val glowStrength = arrayList.glowStrengthValue.coerceIn(0.05f, 20f)
        val blurStrength = arrayList.blurValue.coerceIn(0f, 10f)

        val colorMode = arrayList.colorModeValue.choiceName
        val primaryHue = arrayList.primaryHueValue
        val secondaryHue = arrayList.secondaryHueValue
        val saturation = arrayList.saturationValue.coerceIn(0f, 1f)
        val colorSpeed = arrayList.colorSpeedValue.coerceIn(0f, 3f)

        val customCount = arrayList.customColorCountValue.coerceIn(1, 7)
        val customPalette = intArrayOf(
            arrayList.customColor1Value, arrayList.customColor2Value, arrayList.customColor3Value,
            arrayList.customColor4Value, arrayList.customColor5Value, arrayList.customColor6Value,
            arrayList.customColor7Value
        )

        val tagGlow = arrayList.tagGlowValue
        val tagGlowStrength = arrayList.tagGlowStrengthValue.coerceIn(0.05f, 20f)
        val tagColorMode = arrayList.tagColorModeValue.choiceName
        val tagPalette = intArrayOf(
            arrayList.tagColor1Value, arrayList.tagColor2Value, arrayList.tagColor3Value,
            arrayList.tagColor4Value, arrayList.tagColor5Value, arrayList.tagColor6Value,
            arrayList.tagColor7Value
        )
        val tagSlot = (arrayList.tagColorSlotValue.coerceIn(1, 7) - 1)

        val backgroundBorder = arrayList.backgroundBorderValue
        val backgroundBorderWidth = arrayList.backgroundBorderWidthValue.coerceIn(0f, 3f)
        val backgroundShadow = arrayList.backgroundShadowValue.coerceIn(0f, 10f)
        val backgroundColor = arrayList.backgroundColorValue and 0xFFFFFF
        val backgroundOpacity = arrayList.backgroundOpacityValue.coerceIn(0f, 1f)
        val backgroundCorner = arrayList.backgroundCornerValue.coerceIn(0f, 12f)

        val hudOffsetX = arrayList.hudOffsetXValue.toFloat()
        val hudOffsetY = arrayList.hudOffsetYValue.toFloat()

        val modules = MinecraftRelay.moduleManager.modules.toList()
        for (module in modules) {
            if (module === arrayList) continue
            val target = if (module.state) 1f else 0f
            val old = animations[module.name] ?: 0f
            val factor = 1f - exp(-dt * 12f)
            animations[module.name] = (old + (target - old) * factor).coerceIn(0f, 1f)
        }

        val entries = ArrayList<Entry>()
        for (module in modules) {
            if (module === arrayList) continue
            if (visibility == "Bound" && !MyApplication.overlayManager.hasShortcut(module)) continue
            val anim = animations[module.name] ?: 0f
            if (anim < 0.01f) continue
            val name = module.displayName
            val setting = if (renderMode) module.getSettingDisplay().let { if (it.isEmpty()) "" else " $it" } else ""
            val full = name + setting
            val fullWidth = textPaint.measureText(full)
            entries.add(Entry(module, name, setting, anim, fullWidth, textPaint.measureText(name)))
        }
        // Solstice sorts the list by the rendered width, widest first.
        entries.sortByDescending { it.width }

        val fontHeight = textPaint.fontMetrics.descent - textPaint.fontMetrics.ascent
        val rightAnchor = canvas.width - 10f * u + hudOffsetX
        val lineHeight = fontHeight
        // FLAG_LAYOUT_IN_SCREEN 下从状态栏/刘海下方开始画，否则列表会被系统状态栏遮住。
        var y = topInset + 8f * u + hudOffsetY

        // Pass 1 geometry, exactly in the same order as Solstice's first loop.
        for ((index, entry) in entries.withIndex()) {
            entry.color = themedColor(
                y / u * 2f, time, colorMode, primaryHue, secondaryHue, saturation, colorSpeed,
                customPalette, customCount
            )
            entry.tagColor = if (tagColorMode == "Follow") {
                blendColor(entry.color, Color.WHITE, 0.38f)
            } else {
                tagPalette[tagSlot] or 0xFF000000.toInt()
            }
            val shiftedRight = rightAnchor - if (display == "Split" || display == "Bar") 7f * u else 0f
            val targetLeft = shiftedRight - entry.width
            val x = lerp(canvas.width + 14f * u + hudOffsetX, targetLeft, entry.anim)
            entry.left = x
            entry.top = y
            entry.right = x + entry.width
            entry.bottom = y + fontHeight
            entry.lineLeft = entry.left - 5f * u
            y += lineHeight * entry.anim
        }

        // Background pass：玻璃底板 + 独立阴影/边框调节。
        for (entry in entries) {
            val bgLeft = entry.left - 3f * u
            val bgRight = entry.right + 3f * u
            val bgTop = entry.top - 0.75f * u
            val bgBottom = entry.bottom + 0.75f * u
            val corner = backgroundCorner * u
            rect.set(bgLeft, bgTop, bgRight, bgBottom)

            if (blurStrength > 0.05f) {
                bgPaint.style = Paint.Style.FILL
                bgPaint.shader = null
                // 1) 最外层柔和大范围环境光晕
                val tintR = (18 + Color.red(entry.color) * 0.12f).toInt().coerceIn(0, 255)
                val tintG = (18 + Color.green(entry.color) * 0.12f).toInt().coerceIn(0, 255)
                val tintB = (22 + Color.blue(entry.color) * 0.12f).toInt().coerceIn(0, 255)
                rect.inset(-1.5f * u, -1.5f * u)
                bgPaint.color = Color.argb(
                    (26f * blurStrength).toInt().coerceIn(0, 140), tintR, tintG, tintB
                )
                bgPaint.maskFilter = BlurMaskFilter((2.6f + blurStrength * 3.0f) * u, BlurMaskFilter.Blur.NORMAL)
                canvas.drawRoundRect(rect, corner + 1.5f * u, corner + 1.5f * u, bgPaint)

                // 2) 中层扩散
                rect.set(bgLeft, bgTop, bgRight, bgBottom)
                rect.inset(-0.8f * u, -0.8f * u)
                bgPaint.color = Color.argb(
                    (40f * blurStrength).toInt().coerceIn(0, 170), 0, 0, 0
                )
                bgPaint.maskFilter = BlurMaskFilter((1.5f + blurStrength * 1.5f) * u, BlurMaskFilter.Blur.NORMAL)
                canvas.drawRoundRect(rect, corner + 0.8f * u, corner + 0.8f * u, bgPaint)

                // 3) 近层柔化
                rect.set(bgLeft, bgTop, bgRight, bgBottom)
                bgPaint.color = Color.argb(
                    (34f * blurStrength).toInt().coerceIn(0, 140), 0, 0, 0
                )
                bgPaint.maskFilter = BlurMaskFilter((0.8f + blurStrength * 0.75f) * u, BlurMaskFilter.Blur.NORMAL)
                canvas.drawRoundRect(rect, corner, corner, bgPaint)
                bgPaint.maskFilter = null
            }

            // v1.4.0: Background Shadow 独立强度（0..10），不再依赖 Blur Strength / 恒有描边。
            if (backgroundShadow > 0.05f) {
                bgPaint.style = Paint.Style.FILL
                bgPaint.shader = null
                bgPaint.color = Color.argb(
                    (45f + backgroundShadow * 11f).toInt().coerceIn(0, 170), 0, 0, 0
                )
                bgPaint.maskFilter = BlurMaskFilter((1.5f + backgroundShadow * 1.45f) * u, BlurMaskFilter.Blur.NORMAL)
                val shift = (1.2f + backgroundShadow * 0.18f) * u
                rect.set(bgLeft - 0.5f * u, bgTop + shift, bgRight + 0.5f * u, bgBottom + shift)
                canvas.drawRoundRect(rect, corner, corner, bgPaint)
                bgPaint.maskFilter = null
            }

            if (display != "Outline") {
                bgPaint.style = Paint.Style.FILL
                bgPaint.shader = null
                // 背景颜色来自调色板，透明度独立可调；只保留轻微的主题色斜向染色。
                val baseR = Color.red(backgroundColor)
                val baseG = Color.green(backgroundColor)
                val baseB = Color.blue(backgroundColor)
                val topR = (baseR * 0.92f + Color.red(entry.color) * 0.08f).toInt().coerceIn(0, 255)
                val topG = (baseG * 0.92f + Color.green(entry.color) * 0.08f).toInt().coerceIn(0, 255)
                val topB = (baseB * 0.92f + Color.blue(entry.color) * 0.08f).toInt().coerceIn(0, 255)
                bgPaint.color = Color.argb((backgroundOpacity * 255f).toInt().coerceIn(0, 255), topR, topG, topB)
                rect.set(bgLeft, bgTop, bgRight, bgBottom)
                canvas.drawRoundRect(rect, corner, corner, bgPaint)

                // 底部压暗叠层，增加景深
                if (backgroundOpacity > 0.01f) {
                    bgPaint.color = Color.argb((70f * backgroundOpacity).toInt().coerceIn(0, 70), 0, 0, 0)
                    rect.set(bgLeft, entry.top + fontHeight * 0.62f, bgRight, bgBottom)
                    canvas.drawRoundRect(rect, corner, corner, bgPaint)
                }

                // 顶部细高光/边框：仅当 Background Border 勾选时绘制。
                if (backgroundBorder && backgroundBorderWidth > 0.01f) {
                    bgPaint.style = Paint.Style.STROKE
                    bgPaint.strokeWidth = backgroundBorderWidth * u
                    bgPaint.color = withAlpha(lighten(entry.color, 0.55f), 95)
                    val inset = 0.4f * u
                    rect.set(bgLeft + inset, bgTop + inset, bgRight - inset, bgBottom - inset)
                    canvas.drawRoundRect(rect, corner, corner, bgPaint)
                    bgPaint.style = Paint.Style.FILL
                }
            }
        }

        val baselineOffset = -textPaint.fontMetrics.ascent

        // Text and Split accents.
        for (entry in entries) {
            val baseline = entry.top + baselineOffset
            // v1.4.1: 主 Glow 仅控制 Bar/Split/Outline 装饰；文本 Glow 由 Text Glow 独立控制（Split/Bar 下也可发光）
            val textGlow = textGlowSetting
            textPaint.clearShadowLayer()
            subPaint.clearShadowLayer()
            if (textGlow) {
                drawTextGlow(canvas, entry, baseline, glowStrength, u)
            }
            if (tagGlow && entry.setting.isNotEmpty()) {
                drawTagGlow(canvas, entry, baseline, tagGlowStrength, u)
            }

            textPaint.color = entry.color
            subPaint.color = entry.tagColor
            canvas.drawText(entry.name, entry.left, baseline, textPaint)
            if (entry.setting.isNotEmpty()) {
                canvas.drawText(entry.setting, entry.left + entry.nameWidth, baseline, subPaint)
            }

            if (display == "Split") {
                val barLeft = entry.right + 5f * u
                val barRight = barLeft + 4f * u
                val barTop = entry.top + 4f * u
                val barBottom = entry.top + 4f * u + fontHeight - 6f * u
                if (glow) {
                    drawGlowRect(canvas, barLeft, barTop, barRight, barBottom, entry, glowStrength, u)
                }
                bgPaint.style = Paint.Style.FILL
                bgPaint.maskFilter = null
                bgPaint.shader = LinearGradient(
                    0f, barTop, 0f, barBottom,
                    intArrayOf(lighten(entry.color, 0.35f), entry.color, darken(entry.color, 0.22f)),
                    floatArrayOf(0f, 0.55f, 1f),
                    Shader.TileMode.CLAMP
                )
                bgPaint.color = Color.WHITE
                canvas.drawRoundRect(barLeft, barTop, barRight, barBottom, 3f * u, 3f * u, bgPaint)
                bgPaint.shader = null
            }
        }

        if (display == "None") return

        if (display == "Bar") {
            if (glow) {
                for (entry in entries) {
                    val x = entry.right
                    val barHalf = 2f * u
                    val g = glowStrength.coerceIn(0.05f, 20f)
                    rect.set(x - barHalf - 1.5f * u, entry.top - 0.5f * u, x + barHalf + 1.5f * u, entry.bottom + 0.5f * u)
                    glowPaint.style = Paint.Style.FILL
                    glowPaint.shader = null
                    glowPaint.color = withAlpha(entry.color, (min(0.85f, 0.36f * sqrt(g)) * entry.anim * 255f).toInt().coerceIn(0, 255))
                    glowPaint.maskFilter = BlurMaskFilter((3f + 2.5f * g) * u, BlurMaskFilter.Blur.NORMAL)
                    canvas.drawRoundRect(rect, 3.5f * u, 3.5f * u, glowPaint)
                    rect.set(x - barHalf, entry.top, x + barHalf, entry.bottom)
                    glowPaint.color = withAlpha(entry.color, (min(0.95f, 0.68f * sqrt(g)) * entry.anim * 255f).toInt().coerceIn(0, 255))
                    glowPaint.maskFilter = BlurMaskFilter((1.2f + 1.2f * g) * u, BlurMaskFilter.Blur.NORMAL)
                    canvas.drawRoundRect(rect, 2f * u, 2f * u, glowPaint)
                    glowPaint.maskFilter = null
                }
            }
            for (entry in entries) {
                val x = entry.right + 1f * u
                val barHalf = 2f * u
                rect.set(x - barHalf, entry.top, x + barHalf, entry.bottom)
                bgPaint.style = Paint.Style.FILL
                bgPaint.shader = LinearGradient(
                    0f, entry.top, 0f, entry.bottom,
                    intArrayOf(lighten(entry.color, 0.35f), entry.color, darken(entry.color, 0.2f)),
                    floatArrayOf(0f, 0.55f, 1f),
                    Shader.TileMode.CLAMP
                )
                bgPaint.color = Color.WHITE
                canvas.drawRoundRect(rect, 2f * u, 2f * u, bgPaint)
                bgPaint.shader = null
            }
        } else if (display == "Outline") {
            val startFirst = entries.firstOrNull() ?: return
            val startingLeft = startFirst.lineLeft

            for (i in entries.indices) {
                val cur = entries[i]
                var next: Entry? = null
                for (j in i + 1 until entries.size) {
                    val candidate = entries[j]
                    if (next == null || candidate.lineLeft < next.lineLeft) next = candidate
                }
                val nextLeft = next?.lineLeft
                val rightLine = cur.right + 3f * u
                linePaint.strokeWidth = 2f * u
                linePaint.color = cur.color
                if (glow) {
                    linePaint.setShadowLayer(
                        (2f + min(3.5f * sqrt(glowStrength), 18f)) * u, 0f, 0f,
                        withAlpha(cur.color, (0.7f * cur.anim * 255f).toInt().coerceIn(0, 255))
                    )
                } else {
                    linePaint.clearShadowLayer()
                }

                canvas.drawLine(rightLine, cur.top, rightLine, cur.bottom, linePaint)

                if (nextLeft == null || nextLeft >= cur.lineLeft) {
                    canvas.drawLine(cur.lineLeft, cur.top, cur.lineLeft, cur.bottom, linePaint)
                }

                if (i == 0) {
                    canvas.drawLine(cur.lineLeft, cur.top, rightLine, cur.top, linePaint)
                }

                if (nextLeft == null) {
                    canvas.drawLine(cur.lineLeft, cur.bottom, rightLine, cur.bottom, linePaint)
                } else if (nextLeft >= cur.lineLeft && nextLeft - cur.left > 2f * u) {
                    canvas.drawLine(cur.left, cur.bottom, nextLeft - 1f * u, cur.bottom, linePaint)
                }
            }

            val lowest = entries.minByOrNull { it.lineLeft }
            if (lowest != null) {
                linePaint.strokeWidth = 2f * u
                linePaint.color = lowest.color
                if (glow) {
                    linePaint.setShadowLayer(
                        (2f + min(3.5f * sqrt(glowStrength), 18f)) * u, 0f, 0f,
                        withAlpha(lowest.color, (0.7f * lowest.anim * 255f).toInt().coerceIn(0, 255))
                    )
                } else {
                    linePaint.clearShadowLayer()
                }
                canvas.drawLine(lowest.lineLeft, lowest.top, startingLeft, lowest.top, linePaint)
            }
            linePaint.clearShadowLayer()
        }

        val activeNames = modules.mapTo(HashSet()) { it.name }
        animations.keys.retainAll(activeNames)
    }

    /** 模块文本双通道发光（Glow Strength 可到 20）。 */
    private fun drawTextGlow(canvas: Canvas, entry: Entry, baseline: Float, glowStrength: Float, u: Float) {
        glowPaint.style = Paint.Style.FILL
        glowPaint.typeface = textPaint.typeface
        glowPaint.textSize = textPaint.textSize
        glowPaint.shader = null
        val g = glowStrength.coerceIn(0.05f, 20f)
        val wideAlpha = (0.30f * g / (1f + g * 0.12f)).coerceIn(0f, 0.9f)
        val tightAlpha = (0.55f * g / (1f + g * 0.10f)).coerceIn(0f, 1f)
        glowPaint.color = withAlpha(entry.color, (wideAlpha * entry.anim * 255f).toInt().coerceIn(0, 255))
        glowPaint.maskFilter = BlurMaskFilter((3f + 2.2f * g) * u, BlurMaskFilter.Blur.NORMAL)
        canvas.drawText(entry.name, entry.left, baseline, glowPaint)
        glowPaint.color = withAlpha(entry.color, (tightAlpha * entry.anim * 255f).toInt().coerceIn(0, 255))
        glowPaint.maskFilter = BlurMaskFilter((1.1f + 1.25f * g) * u, BlurMaskFilter.Blur.NORMAL)
        canvas.drawText(entry.name, entry.left, baseline, glowPaint)
        glowPaint.maskFilter = null
    }

    /** Tags（模块后的设置标签）独立发光，颜色跟随 Tag Color Mode 的设置。 */
    private fun drawTagGlow(canvas: Canvas, entry: Entry, baseline: Float, glowStrength: Float, u: Float) {
        glowPaint.style = Paint.Style.FILL
        glowPaint.typeface = subPaint.typeface
        glowPaint.textSize = subPaint.textSize
        glowPaint.shader = null
        val g = glowStrength.coerceIn(0.05f, 20f)
        val wideAlpha = (0.30f * g / (1f + g * 0.12f)).coerceIn(0f, 0.9f)
        val tightAlpha = (0.55f * g / (1f + g * 0.10f)).coerceIn(0f, 1f)
        val left = entry.left + entry.nameWidth
        glowPaint.color = withAlpha(entry.tagColor, (wideAlpha * entry.anim * 255f).toInt().coerceIn(0, 255))
        glowPaint.maskFilter = BlurMaskFilter((3f + 2.2f * g) * u, BlurMaskFilter.Blur.NORMAL)
        canvas.drawText(entry.setting, left, baseline, glowPaint)
        glowPaint.color = withAlpha(entry.tagColor, (tightAlpha * entry.anim * 255f).toInt().coerceIn(0, 255))
        glowPaint.maskFilter = BlurMaskFilter((1.1f + 1.25f * g) * u, BlurMaskFilter.Blur.NORMAL)
        canvas.drawText(entry.setting, left, baseline, glowPaint)
        glowPaint.maskFilter = null
    }

    /** 极简降级绘制 */
    fun drawFallback(canvas: Canvas, context: Context, topInset: Float = 0f) {
        val arrayList = MinecraftRelay.moduleManager.modules
            .filterIsInstance<ModuleArrayList>().firstOrNull()
        if (arrayList == null || !arrayList.state) return

        val density = context.resources.displayMetrics.density
        val scale = arrayList.scaleValue.coerceIn(0.5f, 2f)
        val u = density * scale
        val fontSize = 16f * u
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = fontSize
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            textAlign = Paint.Align.RIGHT
        }
        val plate = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xA0000000.toInt()
        }
        val right = canvas.width - 10f * u + arrayList.hudOffsetXValue
        val lineHeight = fontSize * 1.5f
        var baseline = topInset + 8f * u + arrayList.hudOffsetYValue + fontSize
        val modules = MinecraftRelay.moduleManager.modules
            .filter { it !== arrayList && it.state }
            .sortedByDescending { it.displayName.length }
        val metrics = paint.fontMetrics
        val colorMode = arrayList.colorModeValue.choiceName
        val primaryHue = arrayList.primaryHueValue
        val secondaryHue = arrayList.secondaryHueValue
        val saturation = arrayList.saturationValue.coerceIn(0f, 1f)
        val colorSpeed = arrayList.colorSpeedValue.coerceIn(0f, 3f)
        val customCount = arrayList.customColorCountValue.coerceIn(1, 7)
        val customPalette = intArrayOf(
            arrayList.customColor1Value, arrayList.customColor2Value, arrayList.customColor3Value,
            arrayList.customColor4Value, arrayList.customColor5Value, arrayList.customColor6Value,
            arrayList.customColor7Value
        )
        val now = System.nanoTime()
        val time = (now % 1_000_000_000_000L) / 1_000_000_000f
        val bgAlpha = (arrayList.backgroundOpacityValue.coerceIn(0f, 1f) * 160f).toInt()
        val bgColor = arrayList.backgroundColorValue and 0xFFFFFF
        plate.color = Color.argb(bgAlpha, Color.red(bgColor), Color.green(bgColor), Color.blue(bgColor))
        for (module in modules) {
            val text = module.displayName
            val width = paint.measureText(text)
            canvas.drawRoundRect(
                right - width - 6f * u,
                baseline + metrics.ascent - 2f * u,
                right + 4f * u,
                baseline + metrics.descent + 2f * u,
                4f * u, 4f * u,
                plate
            )
            paint.color = themedColor(
                (baseline - topInset) / u * 2f, time,
                colorMode, primaryHue, secondaryHue, saturation, colorSpeed,
                customPalette, customCount
            )
            canvas.drawText(text, right, baseline, paint)
            baseline += lineHeight
        }
    }

    private fun drawGlowRect(
        canvas: Canvas,
        left: Float, top: Float, right: Float, bottom: Float,
        entry: Entry, glowStrength: Float, u: Float
    ) {
        glowPaint.style = Paint.Style.FILL
        glowPaint.shader = null
        val g = glowStrength.coerceIn(0.05f, 20f)
        rect.set(left - 1.5f * u, top - 1.0f * u, right + 1.5f * u, bottom + 1.0f * u)
        glowPaint.color = withAlpha(entry.color, (min(0.85f, 0.40f * sqrt(g)) * entry.anim * 255f).toInt().coerceIn(0, 255))
        glowPaint.maskFilter = BlurMaskFilter((3f + 2.5f * g) * u, BlurMaskFilter.Blur.NORMAL)
        canvas.drawRoundRect(rect, 3.5f * u, 3.5f * u, glowPaint)
        rect.set(left, top, right, bottom)
        glowPaint.color = withAlpha(entry.color, (min(0.95f, 0.72f * sqrt(g)) * entry.anim * 255f).toInt().coerceIn(0, 255))
        glowPaint.maskFilter = BlurMaskFilter((1.2f + 1.2f * g) * u, BlurMaskFilter.Blur.NORMAL)
        canvas.drawRoundRect(rect, 3f * u, 3f * u, glowPaint)
        glowPaint.maskFilter = null
    }

    private fun withAlpha(color: Int, alpha: Int): Int {
        return Color.argb(alpha.coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))
    }

    private fun lighten(color: Int, amount: Float): Int = blendColor(color, Color.WHITE, amount)

    private fun darken(color: Int, amount: Float): Int = blendColor(color, Color.BLACK, amount)

    private fun blendColor(a: Int, b: Int, t: Float): Int {
        val f = t.coerceIn(0f, 1f)
        return Color.rgb(
            (Color.red(a) + (Color.red(b) - Color.red(a)) * f).toInt().coerceIn(0, 255),
            (Color.green(a) + (Color.green(b) - Color.green(a)) * f).toInt().coerceIn(0, 255),
            (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * f).toInt().coerceIn(0, 255)
        )
    }

    private fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t

    private fun mixHue(h1: Float, h2: Float, t: Float): Float {
        val a = ((h1 % 360f) + 360f) % 360f
        val b = ((h2 % 360f) + 360f) % 360f
        var delta = b - a
        if (delta > 180f) delta -= 360f
        if (delta < -180f) delta += 360f
        return ((a + delta * t.coerceIn(0f, 1f)) % 360f + 360f) % 360f
    }

    private fun hsvColor(hue: Float, saturation: Float, value: Float): Int {
        val h = ((hue % 360f) + 360f) % 360f
        return Color.HSVToColor(floatArrayOf(h, saturation.coerceIn(0f, 1f), value.coerceIn(0f, 1f)))
    }

    private fun themedColor(
        index: Float,
        time: Float,
        mode: String,
        primaryHue: Float,
        secondaryHue: Float,
        saturation: Float,
        speed: Float,
        customPalette: IntArray,
        customCount: Int
    ): Int {
        val sat = saturation.coerceIn(0f, 1f)
        val t = time * speed.coerceIn(0f, 3f)
        return when (mode) {
            MODE_STATIC -> hsvColor(primaryHue, sat, 1f)
            MODE_GRADIENT -> {
                val phase = index * 0.065f + t * 0.16f
                val w = 0.5f - 0.5f * cos(2.0 * PI * phase).toFloat()
                hsvColor(mixHue(primaryHue, secondaryHue, w), sat, 1f)
            }
            MODE_WAVE -> {
                val w = 0.5f + 0.5f * sin((t * 115f + index * 13f) * PI.toFloat() / 180f)
                hsvColor(mixHue(primaryHue, secondaryHue, w), sat, 0.86f + 0.14f * w)
            }
            MODE_PULSE -> {
                val p = 0.5f + 0.5f * sin((t * 140f + index * 6f) * PI.toFloat() / 180f)
                val hue = mixHue(primaryHue, secondaryHue, 0.15f + 0.58f * p)
                hsvColor(hue, sat, 0.78f + 0.22f * p)
            }
            MODE_RAINBOW -> {
                val hue = (t * 58f + index * 9f) % 360f
                hsvColor(hue, sat, 1f)
            }
            MODE_CUSTOM -> {
                val count = customCount.coerceIn(1, 7)
                if (count == 1) return customPalette[0] or 0xFF000000.toInt()
                val phase = (t * 0.65f + index / 220f) * count
                val wrapped = ((phase % count) + count) % count
                val i0 = wrapped.toInt() % count
                val i1 = (i0 + 1) % count
                val frac = wrapped - wrapped.toInt()
                val smooth = frac * frac * (3f - 2f * frac)
                blendColor(customPalette[i0] or 0xFF000000.toInt(), customPalette[i1] or 0xFF000000.toInt(), smooth)
            }
            else -> hsvColor(primaryHue, sat, 1f)
        }
    }
}
