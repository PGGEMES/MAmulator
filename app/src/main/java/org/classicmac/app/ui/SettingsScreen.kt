package org.classicmac.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ListItem
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.classicmac.app.ClassicMacViewModel
import org.classicmac.app.data.AppSettings
import org.classicmac.app.data.MouseMode
import org.classicmac.app.data.ScreenScale
import org.classicmac.app.data.ThemeChoice

@Composable
internal fun SettingsScreen(settings: AppSettings, model: ClassicMacViewModel) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        ChoiceButton("Тема", settings.theme, ThemeChoice.entries, { it.label }) { value ->
            model.changeSettings { it.copy(theme = value) }
        }
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            SettingToggle("Динамические цвета", settings.dynamicColor) { value ->
                model.changeSettings { it.copy(dynamicColor = value) }
            }
        }
        SettingToggle("Сглаживание пикселей", settings.linearFilter) { value ->
            model.changeSettings { it.copy(linearFilter = value) }
        }
        SettingToggle("Звук", settings.sound) { value ->
            model.changeSettings { it.copy(sound = value) }
        }
        ChoiceButton("Мышь", settings.mouse, MouseMode.entries, { it.label }) { value ->
            model.changeSettings { it.copy(mouse = value) }
        }
        ChoiceButton("Масштаб", settings.scale, ScreenScale.entries, { it.label }) { value ->
            model.changeSettings { it.copy(scale = value) }
        }
    }
}

@Composable
private fun SettingToggle(title: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    ListItem(
        modifier = Modifier.fillMaxWidth(),
        headlineContent = { Text(title) },
        trailingContent = { Switch(checked, onCheckedChange = onChange) },
    )
}
