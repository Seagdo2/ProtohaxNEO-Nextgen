package dev.sora.protohax.ui.overlay.dynamicisland

/** 灵动岛外观配置；默认值与原版 LuminaCN TopCenterOverlayNotification 完全一致。 */
data class DynamicIslandStyle(
    val scale: Float = 1f,
    val opacity: Float = 1f,
    val backgroundColor: Int = 0x1E1E1E,
    val gradientStart: Int = 0xFFE4F2,
    val gradientEnd: Int = 0xFC3785,
    val textColor: Int = 0xF8F8FF
)
