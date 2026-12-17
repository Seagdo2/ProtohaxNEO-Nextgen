package dev.sora.relay.cheat.module.impl.lumina

import dev.sora.relay.cheat.module.CheatCategory
import dev.sora.relay.cheat.module.CheatModule

/**
 * LuminaCN 灵动岛（TopCenterOverlayNotification）的 ProtoHax 入口模块。
 * 视觉与动画由 Android 端 TopCenterOverlayNotification 原样渲染。
 */
class LuminaDynamicIsland : CheatModule("Lumina DynamicIsland", "灵动岛", CheatCategory.LUMINA) {
    override val displayName: String get() = "DynamicIsland"
    val notifyTogglesValue by boolValue("Notify Toggles", true)

    // v1.4.1: 灵动岛尺寸 / 颜色 / 不透明度设置（默认值与 LuminaCN 原版一致）
    val scaleValue by floatValue("Size Scale", 1f, 0.5f..2f)
    val opacityValue by floatValue("Opacity", 1f, 0.1f..1f)
    val backgroundColorValue by colorValue("Background Color", 0x1E1E1E)
    val gradientColor1Value by colorValue("Gradient Color 1", 0xFFE4F2)
    val gradientColor2Value by colorValue("Gradient Color 2", 0xFC3785)
    val textColorValue by colorValue("Text Color", 0xF8F8FF)

    override fun getSettingDisplay(): String = "Lumina"
}
