package dev.sora.relay.cheat.module.impl.visual

import dev.sora.relay.cheat.module.CheatCategory
import dev.sora.relay.cheat.module.CheatModule
import dev.sora.relay.cheat.value.Choice
import dev.sora.relay.cheat.value.IntValue

/**
 * Solstice-style ArrayList HUD module.
 * The actual drawing is done by the Android overlay renderer (ArrayListRenderer)
 * so this module only holds the Solstice settings and state.
 */
class ModuleArrayList : CheatModule("ArrayList", "模块列表", CheatCategory.VISUAL, defaultOn = true) {

    val blurValue by floatValue("Blur Strength", 0f, 0f..10f)
    val displayValue by choiceValue("Display", arrayOf(
        DisplayChoice("Split"), DisplayChoice("Bar"), DisplayChoice("Outline"), DisplayChoice("None")
    ), "Split")
    val visibilityValue by choiceValue("Visibility", arrayOf(
        VisibilityChoice("All"), VisibilityChoice("Bound")
    ), "All")
    val renderModeValue by boolValue("Render Mode", true)
    val glowValue by boolValue("Glow", true)
    // v1.4.1: 主 Glow 只控制 Bar/Split/Outline 装饰发光；ArrayList 模块文本单独控制
    val textGlowValue by boolValue("Text Glow", true)
    // v1.4.0: Glow 最高强度提升到 20（文本与主装饰共用）
    val glowStrengthValue by floatValue("Glow Strength", 1f, 0.1f..20f)

    // --- 整体缩放、颜色变换模式与变色参数 ---
    val scaleValue by floatValue("Scale", 1f, 0.5f..2f)
    val colorModeValue by choiceValue("Color Mode", arrayOf(
        ColorModeChoice("Static"), ColorModeChoice("Gradient"), ColorModeChoice("Rainbow"),
        ColorModeChoice("Wave"), ColorModeChoice("Pulse"), ColorModeChoice("Custom")
    ), "Rainbow")
    val primaryHueValue by floatValue("Primary Hue", 270f, 0f..360f)
    val secondaryHueValue by floatValue("Secondary Hue", 185f, 0f..360f)
    val saturationValue by floatValue("Color Saturation", 0.7f, 0f..1f)
    val colorSpeedValue by floatValue("Color Speed", 1f, 0f..3f)

    // --- v1.4.0 新增：Custom 颜色模式使用的 7 色调色板与变化颜色数量 ---
    val customColorCountValue by intValue("Custom Color Count", 7, 1..7)
    val customColor1Value by colorValue("Custom Color 1", 0xFF3B30)
    val customColor2Value by colorValue("Custom Color 2", 0xFF9500)
    val customColor3Value by colorValue("Custom Color 3", 0xFFCC00)
    val customColor4Value by colorValue("Custom Color 4", 0x34C759)
    val customColor5Value by colorValue("Custom Color 5", 0x32ADE6)
    val customColor6Value by colorValue("Custom Color 6", 0x5856D6)
    val customColor7Value by colorValue("Custom Color 7", 0xAF52DE)

    // --- v1.4.0 新增：背景独立调节（边框开关 / 阴影强度 / 背景颜色与透明度 / 圆角）---
    val backgroundBorderValue by boolValue("Background Border", true)
    val backgroundBorderWidthValue by floatValue("Border Width", 0.8f, 0f..3f)
    val backgroundShadowValue by floatValue("Background Shadow", 2f, 0f..10f)
    val backgroundColorValue by colorValue("Background Color", 0x161A22)
    val backgroundOpacityValue by floatValue("Background Opacity", 0.62f, 0f..1f)
    val backgroundCornerValue by floatValue("Background Corner", 4.5f, 0f..12f)

    // --- v1.4.0 新增：Tags（模块后设置标签）独立 Glow / 颜色模式（Follow / Custom）/ 调色板 ---
    val tagGlowValue by boolValue("Tag Glow", false)
    val tagGlowStrengthValue by floatValue("Tag Glow Strength", 1f, 0.1f..20f)
    val tagColorModeValue by choiceValue("Tag Color Mode", arrayOf(
        TagColorModeChoice("Follow"), TagColorModeChoice("Custom")
    ), "Follow")
    val tagColor1Value by colorValue("Tag Color 1", 0xFF3B30)
    val tagColor2Value by colorValue("Tag Color 2", 0xFF9500)
    val tagColor3Value by colorValue("Tag Color 3", 0xFFCC00)
    val tagColor4Value by colorValue("Tag Color 4", 0x34C759)
    val tagColor5Value by colorValue("Tag Color 5", 0x32ADE6)
    val tagColor6Value by colorValue("Tag Color 6", 0x5856D6)
    val tagColor7Value by colorValue("Tag Color 7", 0xAF52DE)
    val tagColorSlotValue by intValue("Tag Color Slot", 1, 1..7)

    // --- v1.4.0 新增：HUD 编辑模式位置偏移（由 HUD 编辑界面触摸拖动写入）---
    val hudOffsetXValue by intValue("HUD Offset X", 0, -2000..2000)
    val hudOffsetYValue by intValue("HUD Offset Y", 0, -2000..2000)

    var hudOffsetX: Int
        get() = hudOffsetXValue
        set(value) { (getValue("HUD Offset X") as? IntValue)?.value = value.coerceIn(-2000, 2000) }

    var hudOffsetY: Int
        get() = hudOffsetYValue
        set(value) { (getValue("HUD Offset Y") as? IntValue)?.value = value.coerceIn(-2000, 2000) }

    override fun getSettingDisplay(): String = displayValue.choiceName

    private class DisplayChoice(name: String) : Choice(name)
    private class VisibilityChoice(name: String) : Choice(name)
    private class ColorModeChoice(name: String) : Choice(name)
    private class TagColorModeChoice(name: String) : Choice(name)
}
