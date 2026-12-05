package org.classicmac.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ListItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.classicmac.app.ClassicMacViewModel
import org.classicmac.app.data.AppSettings
import org.classicmac.app.data.MouseMode
import org.classicmac.app.data.ScreenScale
import org.classicmac.app.data.ThemeChoice

@Composable
internal fun SettingsScreen(settings: AppSettings, model: ClassicMacViewModel) {
    var url by rememberSaveable(settings.manifestUrl) { mutableStateOf(settings.manifestUrl) }
    var confirmClear by rememberSaveable { mutableStateOf(false) }
    var document by rememberSaveable { mutableStateOf<AppDocument?>(null) }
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
        SettingToggle("Клавиши громкости для мыши", settings.volumeKeysMouse) { value ->
            model.changeSettings { it.copy(volumeKeysMouse = value) }
        }
        ChoiceButton("Масштаб", settings.scale, ScreenScale.entries, { it.label }) { value ->
            model.changeSettings { it.copy(scale = value) }
        }
        HorizontalDivider()
        OutlinedTextField(
            value = url,
            onValueChange = { url = it.take(2000) },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("URL манифеста") },
            supportingText = { Text("Оставьте пустым для встроенного каталога.") },
            singleLine = true,
        )
        TextButton(onClick = { model.setManifestUrl(url) }, enabled = url.trim() != settings.manifestUrl) {
            Text("Сохранить URL")
        }
        TextButton(onClick = { confirmClear = true }, enabled = !model.busy) { Text("Очистить кэш каталога") }
        TextButton(onClick = { document = AppDocument.ABOUT }) { Text("О приложении") }
    }
    document?.let { AboutDialog(it, model.log, { next -> document = next }, { document = null }) }
    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Очистить кэш каталога?") },
            text = { Text("Скачанные образы и сохранённые манифесты будут удалены из кэша.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmClear = false
                    model.clearCatalogCache()
                }) { Text("Очистить") }
            },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Отмена") } },
        )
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
