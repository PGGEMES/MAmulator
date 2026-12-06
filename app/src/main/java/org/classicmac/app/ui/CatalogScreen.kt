package org.classicmac.app.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.work.WorkInfo
import org.classicmac.app.ClassicMacViewModel
import org.classicmac.app.catalog.CatalogEntry
import org.classicmac.app.catalog.CatalogType
import org.classicmac.app.catalog.DOWNLOAD_ERROR
import org.classicmac.app.catalog.PROGRESS_BYTES
import org.classicmac.app.catalog.parseArchiveUrl
import org.classicmac.app.data.DiskFormat
import org.classicmac.app.data.MacModel
import org.classicmac.app.data.MachineProfile

@Composable
internal fun CatalogScreen(manifestUrl: String, profiles: List<MachineProfile>, model: ClassicMacViewModel) {
    var query by rememberSaveable { mutableStateOf("") }
    var system by rememberSaveable { mutableStateOf<String?>(null) }
    var machine by rememberSaveable { mutableStateOf<MacModel?>(null) }
    var type by rememberSaveable { mutableStateOf<CatalogType?>(null) }
    var format by rememberSaveable { mutableStateOf<DiskFormat?>(null) }
    var use by remember { mutableStateOf<CatalogEntry?>(null) }
    val state = model.catalogState
    LaunchedEffect(manifestUrl) { model.refreshCatalog(manifestUrl) }

    val versions = state.entries.map { it.systemVersion }.distinct().sorted()
    val selectedVersion = system?.takeIf { it in versions }
    val matching = state.entries.filter { entry ->
        val matchesQuery = query.isBlank() || (listOf(entry.title, entry.systemVersion) + entry.tags +
            entry.models.map { it.label }).any { it.contains(query.trim(), ignoreCase = true) }
        matchesQuery && (selectedVersion == null || entry.systemVersion == selectedVersion) &&
            (machine == null || machine in entry.models) && (type == null || type == entry.type) &&
            (format == null || format == entry.format)
    }
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedTextField(
                query,
                onValueChange = { query = it },
                modifier = Modifier.weight(1f),
                placeholder = { Text("Поиск образов") },
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                singleLine = true,
            )
            if (manifestUrl.isNotBlank()) {
                TextButton(
                    onClick = { model.refreshCatalog(manifestUrl) },
                    enabled = !state.loading,
                ) { Text("Обновить") }
            }
        }
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FilterDropdown("Версия", selectedVersion, versions, { it }) { system = it }
            FilterDropdown("Модель", machine, MacModel.entries.toList(), { it.label }) { machine = it }
            FilterDropdown("Тип", type, CatalogType.entries.toList(), { it.label }) { type = it }
            FilterDropdown("Формат", format, DiskFormat.entries.toList(), { it.label }) { format = it }
        }
        if (state.loading || model.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        state.notice?.let {
            Text(
                it,
                Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        if (matching.isEmpty() && !state.loading) {
            Box(Modifier.fillMaxSize().padding(20.dp), contentAlignment = Alignment.Center) {
                Text(if (state.entries.isEmpty()) "В каталоге пока нет записей." else "По этим фильтрам ничего не найдено.")
            }
        }
        LazyColumn(
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            items(matching, key = { it.id }) { entry ->
                CatalogCard(entry, model) { use = entry }
            }
        }
    }
    use?.let { entry ->
        val compatible = profiles.filter {
            entry.supports(it) && it.disks.size < it.model.drives &&
                (it.model.supportsLiveMedia || it.id != model.running?.profile?.id)
        }
        AlertDialog(
            onDismissRequest = { use = null },
            title = { Text("Использовать образ") },
            text = {
                Column(Modifier.heightIn(max = 280.dp).verticalScroll(rememberScrollState())) {
                    Text(entry.title, style = MaterialTheme.typography.bodyMedium)
                    compatible.forEach { profile ->
                        TextButton(onClick = {
                            use = null
                            model.useCatalogImage(entry, profile)
                        }) {
                            val verb = if (model.running?.profile?.id == profile.id) "Вставить" else "Добавить"
                            Text("$verb в ${profile.name}")
                        }
                    }
                    if (compatible.isEmpty()) {
                        Text("Подходящих профилей со свободным дисководом нет.")
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    use = null
                    model.useCatalogImage(entry)
                }) { Text("Новая машина") }
            },
            dismissButton = { TextButton(onClick = { use = null }) { Text("Отмена") } },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun <T> FilterDropdown(
    title: String,
    selected: T?,
    options: List<T>,
    label: (T) -> String,
    onChoose: (T?) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Box {
        FilterChip(
            selected = selected != null,
            onClick = { open = true },
            label = { Text(if (selected == null) title else label(selected)) },
            trailingIcon = { Icon(Icons.Filled.ArrowDropDown, contentDescription = null, modifier = Modifier.size(18.dp)) },
        )
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(
                text = { Text("Все") },
                onClick = { open = false; onChoose(null) },
                enabled = selected != null,
            )
            options.forEach { option ->
                DropdownMenuItem(
                    text = { Text(label(option)) },
                    onClick = { open = false; onChoose(option) },
                    enabled = option != selected,
                )
            }
        }
    }
}

@Composable
private fun CatalogCard(entry: CatalogEntry, model: ClassicMacViewModel, use: () -> Unit) {
    val worksFlow = remember(entry.sha256) { model.catalog.observe(entry) }
    val works by worksFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val work = works.firstOrNull { !it.state.isFinished } ?: works.firstOrNull()
    val downloaded = model.catalog.downloaded(entry)
    val active = !downloaded && work != null && !work.state.isFinished
    val handler = LocalUriHandler.current
    val archive = parseArchiveUrl(entry.source)?.host.orEmpty()

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(entry.title, style = MaterialTheme.typography.titleMedium)
            Text(
                "${entry.type.label} · ${entry.format.label} · ${imageSize(entry.size)}",
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                (listOf(entry.models.joinToString { it.label }) + entry.tags).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            if (active) {
                val bytes = work.progress.getLong(PROGRESS_BYTES, 0)
                val progress = (bytes.toFloat() / entry.size).coerceIn(0f, 1f)
                LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
                Text(
                    when (work.state) {
                        WorkInfo.State.RUNNING -> "Скачано ${(100 * progress).toInt()}%"
                        else -> "Загрузка в очереди"
                    },
                    style = MaterialTheme.typography.bodySmall,
                )
            } else if (!downloaded && work?.state == WorkInfo.State.FAILED) {
                Text(
                    work.outputData.getString(DOWNLOAD_ERROR) ?: "Загрузка не удалась.",
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                )
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                when {
                    downloaded -> Button(onClick = use, enabled = !model.busy) { Text("Использовать") }
                    active -> TextButton(onClick = { model.catalog.cancel(entry) }) { Text("Отменить") }
                    entry.available -> Button(onClick = { model.downloadCatalogImage(entry) }, enabled = !model.busy) {
                        Text(if (work?.state == WorkInfo.State.FAILED) "Повторить" else "Скачать")
                    }
                    else -> Text("URL или SHA-256 уточняются", style = MaterialTheme.typography.bodySmall)
                }
                if (downloaded) Text(
                    "Скачан",
                    Modifier.padding(start = 12.dp),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
                Box(Modifier.weight(1f))
                TextButton(onClick = {
                    try {
                        handler.openUri(entry.source)
                    } catch (error: IllegalArgumentException) {
                        model.showError("Не удалось открыть страницу источника.", error)
                    }
                }) { Text(archive) }
            }
        }
    }
}

private fun imageSize(bytes: Long): String =
    if (bytes < 1024 * 1024) "${bytes / 1024} КиБ"
    else "%.1f МиБ".format(java.util.Locale.getDefault(), bytes / (1024.0 * 1024))
