package org.classicmac.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import org.classicmac.app.BuildConfig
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
    val uriHandler = LocalUriHandler.current

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        SettingsSection("Внешний вид") {
            ChoiceField("Тема", settings.theme, ThemeChoice.entries, { it.label }) { value ->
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
        }

        SettingsSection("Эмулятор") {
            ChoiceField("Масштаб", settings.scale, ScreenScale.entries, { it.label }) { value ->
                model.changeSettings { it.copy(scale = value) }
            }
            ChoiceField("Мышь", settings.mouse, MouseMode.entries, { it.label }) { value ->
                model.changeSettings { it.copy(mouse = value) }
            }
            SettingToggle("Клавиши громкости для мыши", settings.volumeKeysMouse) { value ->
                model.changeSettings { it.copy(volumeKeysMouse = value) }
            }
            SettingToggle("Звук", settings.sound) { value ->
                model.changeSettings { it.copy(sound = value) }
            }
        }

        SettingsSection("Каталог образов") {
            OutlinedTextField(
                value = url,
                onValueChange = { url = it.take(2000) },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("URL манифеста") },
                supportingText = { Text("Оставьте пустым для встроенного каталога.") },
                singleLine = true,
            )
            FilledTonalButton(
                onClick = { model.setManifestUrl(url) },
                enabled = url.trim() != settings.manifestUrl,
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Сохранить URL") }
            OutlinedButton(
                onClick = { confirmClear = true },
                enabled = !model.busy,
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Очистить кэш каталога") }
        }

        SettingsSection("О приложении") {
            Text(
                "MAmulator ${BuildConfig.VERSION_NAME}",
                style = MaterialTheme.typography.bodyLarge,
            )
            Text(
                "Mini vMac 37.03 · Basilisk II · GPLv2",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            FilledTonalButton(
                onClick = { document = AppDocument.ABOUT },
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Лицензии и журналы") }
            OutlinedButton(
                onClick = { document = AppDocument.LOGCAT },
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Logcat") }
            OutlinedButton(
                onClick = { uriHandler.openUri(REPO_URL) },
                modifier = Modifier.fillMaxWidth(),
            ) { Text("GitHub · PGGEMES/MAmulator") }
        }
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
private fun SettingsSection(title: String, content: @Composable () -> Unit) {
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
            content()
        }
    }
}

@Composable
private fun SettingToggle(title: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().toggleable(value = checked, role = Role.Switch, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        Switch(checked = checked, onCheckedChange = null)
    }
}
