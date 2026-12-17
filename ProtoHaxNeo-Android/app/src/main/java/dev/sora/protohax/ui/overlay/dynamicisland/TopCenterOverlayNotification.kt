/*
 * © Project Lumina 2025 — Licensed under GNU GPLv3
 * Source: https://github.com/Lodingglue/LuminaCN
 * app/src/main/java/com/project/lumina/client/overlay/mods/TopCenterOverlayNotification.kt
 * Ported to ProtoHaxNeo overlay infrastructure; visual, animation and timing kept unchanged,
 * with v1.4.1 optional scale/color/opacity settings and touch pass-through fix.
 */

package dev.sora.protohax.ui.overlay.dynamicisland

import android.view.Gravity
import android.view.WindowManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExperimentalAnimationApi
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private fun Int.diColor(): Color = Color(0xFF000000.toInt() or (this and 0xFFFFFF))

class TopCenterOverlayNotification : OverlayWindow() {
    private val _layoutParams by lazy {
        super.layoutParams.apply {
            flags = flags or
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_SPLIT_TOUCH or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            width = WindowManager.LayoutParams.WRAP_CONTENT
            height = WindowManager.LayoutParams.WRAP_CONTENT
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            x = islandOffsetX
            y = 50 + islandOffsetY
        }
    }

    override val layoutParams: WindowManager.LayoutParams
        get() = _layoutParams

    companion object {
        private val notificationState = TopNotificationState()
        private val styleState = mutableStateOf(DynamicIslandStyle())
        @Volatile private var islandOffsetX = 0
        @Volatile private var islandOffsetY = 0

        fun setIslandOffset(x: Int, y: Int) {
            islandOffsetX = x
            islandOffsetY = y
        }

        fun getIslandOffsetX(): Int = islandOffsetX
        fun getIslandOffsetY(): Int = islandOffsetY

        fun addNotification(
            title: String,
            subtitle: String,
            iconRes: Int? = null,
            progressDuration: Long = 2500,
            style: DynamicIslandStyle = DynamicIslandStyle()
        ) {
            styleState.value = style
            notificationState.addNotification(title, subtitle, iconRes, progressDuration)
        }

        fun clearNotification() {
            notificationState.clearNotification()
        }
    }

    @Composable
    override fun Content() {
        val notification = notificationState.currentNotification
        val style = styleState.value
        val s = style.scale.coerceIn(0.5f, 2f)

        LaunchedEffect(notification) {
            if (notification == null) {
                delay(400)
                DynamicIslandOverlayManager.dismissOverlayWindow(this@TopCenterOverlayNotification)
            }
        }

        Box(
            modifier = Modifier
                .wrapContentSize(Alignment.TopCenter)
                .padding(top = (16f * s).dp),
            contentAlignment = Alignment.TopCenter
        ) {
            notification?.let {
                TopNotificationCard(it, notificationState, style)
            }
        }
    }
}

@OptIn(ExperimentalAnimationApi::class)
@Composable
fun TopNotificationCard(
    notification: TopNotificationItem,
    notificationState: TopNotificationState,
    style: DynamicIslandStyle = DynamicIslandStyle()
) {
    val scope = rememberCoroutineScope()
    var visible by remember { mutableStateOf(true) }
    val progressAnimatable = remember { Animatable(1f) }
    val s = style.scale.coerceIn(0.5f, 2f)
    val opacity = style.opacity.coerceIn(0.05f, 1f)

    val gradientBrush = remember(style.gradientStart, style.gradientEnd) {
        Brush.linearGradient(
            colors = listOf(style.gradientStart.diColor(), style.gradientEnd.diColor()),
            start = Offset.Zero,
            end = Offset(100f, 100f)
        )
    }
    val bgColor = style.backgroundColor.diColor()
    val textColor = style.textColor.diColor()

    AnimatedVisibility(
        visible = visible,
        enter = scaleIn(
            initialScale = 0.7f,
            animationSpec = tween(
                durationMillis = 300,
                easing = FastOutSlowInEasing
            )
        ) + fadeIn(tween(200)),
        exit = scaleOut(
            targetScale = 0.7f,
            animationSpec = tween(
                durationMillis = 300,
                easing = FastOutSlowInEasing
            )
        ) + fadeOut(tween(200))
    ) {
        Box(
            modifier = Modifier
                .width((300f * s).dp)
                .alpha(opacity)
                .clip(RoundedCornerShape((12f * s).dp))
                .background(bgColor)
                .padding((12f * s).dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size((36f * s).dp)
                        .clip(CircleShape)
                        .background(gradientBrush),
                    contentAlignment = Alignment.Center
                ) {
                    if (notification.iconRes != null) {
                        Image(
                            painter = painterResource(id = notification.iconRes),
                            contentDescription = null,
                            modifier = Modifier.size((24f * s).dp)
                        )
                    } else {
                        Text(
                            text = notification.title.firstOrNull()?.uppercase() ?: "N",
                            color = textColor,
                            fontSize = (14f * s).sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }

                Spacer(modifier = Modifier.width((12f * s).dp))

                Column(
                    modifier = Modifier.weight(1f)
                ) {
                    Text(
                        text = notification.title,
                        fontSize = (14f * s).sp,
                        fontWeight = FontWeight.Medium,
                        color = textColor,
                        maxLines = 1
                    )
                    Text(
                        text = notification.subtitle,
                        fontSize = (12f * s).sp,
                        color = textColor.copy(alpha = 0.7f),
                        maxLines = 1,
                        modifier = Modifier.padding(top = (2f * s).dp)
                    )
                    Spacer(modifier = Modifier.height((6f * s).dp))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height((4f * s).dp)
                            .clip(RoundedCornerShape((2f * s).dp))
                            .background(Color.Gray.copy(alpha = 0.2f))
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(progressAnimatable.value)
                                .height((4f * s).dp)
                                .background(gradientBrush)
                        )
                    }
                }
            }
        }
    }

    LaunchedEffect(notification.id) {
        scope.launch {
            progressAnimatable.animateTo(
                0f,
                animationSpec = tween(
                    durationMillis = notification.progressDuration.toInt(),
                    easing = LinearEasing
                )
            )
        }
        delay(notification.progressDuration)
        visible = false
        delay(400)
        notificationState.clearNotification()
    }
}

class TopNotificationState {
    private val _currentNotification = mutableStateOf<TopNotificationItem?>(null)
    val currentNotification: TopNotificationItem? get() = _currentNotification.value

    private var nextId = 0

    fun addNotification(
        title: String,
        subtitle: String,
        iconRes: Int? = null,
        progressDuration: Long = 2500
    ) {
        _currentNotification.value = TopNotificationItem(
            id = nextId++,
            title = title,
            subtitle = subtitle,
            iconRes = iconRes,
            progressDuration = progressDuration
        )
    }

    fun clearNotification() {
        _currentNotification.value = null
    }
}

data class TopNotificationItem(
    val id: Int,
    val title: String,
    val subtitle: String,
    val iconRes: Int? = null,
    val progressDuration: Long = 1000
)
