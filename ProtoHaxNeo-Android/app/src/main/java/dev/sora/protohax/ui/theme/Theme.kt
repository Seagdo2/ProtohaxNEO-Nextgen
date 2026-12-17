package dev.sora.protohax.ui.theme

import android.app.Activity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import com.google.accompanist.systemuicontroller.rememberSystemUiController
import dev.sora.protohax.util.ContextUtils.readString
import dev.sora.protohax.util.ContextUtils.writeString

/**
 * User selectable theme palettes. No longer locked to Android 12 dynamic colors,
 * so every supported Android version gets the same palette choices.
 */
enum class ThemePalette(
    val key: String,
    val zhName: String,
    val enName: String,
    private val primaryHex: Long,
    private val secondaryHex: Long,
    private val tertiaryHex: Long,
    private val primaryContainerHex: Long,
    private val primaryContainerDarkHex: Long
) {
    PURPLE("purple", "幻紫", "Purple", 0xFFD0BCFF, 0xFFCCC2DC, 0xFFEFB8C8, 0xFFEADDFF, 0xFF4F378B),
    BLUE("blue", "晴蓝", "Blue", 0xFF9CCAFF, 0xFFB4C6E7, 0xFFA8D8F0, 0xFFD3E4FF, 0xFF2F4F7A),
    GREEN("green", "森绿", "Green", 0xFFA6D9A8, 0xFFB6CCB4, 0xFFA8D8C8, 0xFFCCEBCB, 0xFF2E5B34),
    PINK("pink", "樱粉", "Pink", 0xFFFFB1C8, 0xFFE8B8D0, 0xFFFFB4D0, 0xFFFFD9E4, 0xFF7A294C),
    ORANGE("orange", "暖橙", "Orange", 0xFFFFB68A, 0xFFE8C0A8, 0xFFFFB68A, 0xFFFFDCC7, 0xFF7A3D1F),
    MONO("mono", "黑白", "Mono", 0xFFE2E2E2, 0xFFC8C8C8, 0xFFD0D0D0, 0xFFE8E8E8, 0xFF444444);

    val light get() = lightColorScheme(
        primary = Color(primaryContainerDarkHex),
        onPrimary = Color(0xFFFFFFFF),
        primaryContainer = Color(primaryContainerHex),
        onPrimaryContainer = Color(primaryContainerDarkHex),
        secondary = Color(primaryContainerDarkHex),
        onSecondary = Color(0xFFFFFFFF),
        tertiary = Color(primaryContainerDarkHex),
        onTertiary = Color(0xFFFFFFFF)
    )

    val dark get() = darkColorScheme(
        primary = Color(primaryHex),
        onPrimary = Color(primaryContainerDarkHex),
        primaryContainer = Color(primaryContainerDarkHex),
        onPrimaryContainer = Color(primaryContainerHex),
        secondary = Color(secondaryHex),
        onSecondary = Color(primaryContainerDarkHex),
        tertiary = Color(tertiaryHex),
        onTertiary = Color(primaryContainerDarkHex)
    )

    companion object {
        const val PREF_KEY = "THEME_COLOR"
        fun fromKey(key: String?): ThemePalette = values().firstOrNull { it.key == key } ?: PURPLE
    }
}

object ThemeStore {
    var palette by mutableStateOf(ThemePalette.PURPLE)
        private set

    fun load(context: android.content.Context) {
        palette = ThemePalette.fromKey(context.readString(ThemePalette.PREF_KEY))
    }

    fun select(context: android.content.Context, selected: ThemePalette) {
        palette = selected
        context.writeString(ThemePalette.PREF_KEY, selected.key)
    }
}

@Composable
fun MyApplicationTheme(
    isActivity: Boolean = true,
    content: @Composable () -> Unit
) {
    val darkTheme = isSystemInDarkTheme()
    val palette = ThemeStore.palette
    val colorScheme = if (darkTheme) palette.dark else palette.light
    val view = LocalView.current
    if (isActivity && !view.isInEditMode) {
        rememberSystemUiController().setSystemBarsColor(Color.Transparent)
        if (view.context is Activity) {
            SideEffect {
                val window = (view.context as Activity).window
                WindowCompat.getInsetsController(window, view).isAppearanceLightStatusBars = !darkTheme
            }
        }
    }

    MaterialTheme(
        colorScheme = colorScheme,
        content = content
    )
}
