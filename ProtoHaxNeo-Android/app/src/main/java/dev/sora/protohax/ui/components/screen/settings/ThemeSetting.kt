package dev.sora.protohax.ui.components.screen.settings

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.sora.protohax.R
import dev.sora.protohax.relay.MinecraftRelay
import dev.sora.protohax.ui.theme.ThemePalette
import dev.sora.protohax.ui.theme.ThemeStore

class ThemeSetting : ISetting<ThemePalette> {
    override val name: Int = R.string.setting_theme
    override val description: Int = R.string.setting_theme_desc
    override val restartRequired: Boolean = false

    @Composable
    override fun Draw(restartRequiredCallback: () -> Unit) {
        val context = LocalContext.current
        var expanded by remember { mutableStateOf(false) }
        val current = ThemeStore.palette

        SettingsTab(
            name = name,
            description = description,
            modifier = Modifier.clickable { expanded = true },
            extraPadding = false
        ) {
            Box(modifier = Modifier.align(Alignment.CenterEnd)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(16.dp)
                            .clip(CircleShape)
                            .background(current.dark.primary)
                    )
                    Text(
                        text = "  " + (if (MinecraftRelay.chineseMode) current.zhName else current.enName),
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                    ThemePalette.values().forEach { palette ->
                        DropdownMenuItem(
                            text = {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Box(
                                        modifier = Modifier
                                            .size(14.dp)
                                            .clip(CircleShape)
                                            .background(palette.dark.primary)
                                    )
                                    Text(
                                        text = "  " + (if (MinecraftRelay.chineseMode) palette.zhName else palette.enName),
                                        modifier = Modifier.padding(start = 4.dp)
                                    )
                                }
                            },
                            onClick = {
                                expanded = false
                                ThemeStore.select(context, palette)
                            }
                        )
                    }
                }
            }
        }
    }

    override fun getValue(context: Context): ThemePalette = ThemeStore.palette
    override fun setValue(context: Context, value: ThemePalette) = ThemeStore.select(context, value)
}
