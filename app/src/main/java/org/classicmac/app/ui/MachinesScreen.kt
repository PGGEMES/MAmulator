package org.classicmac.app.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.classicmac.app.ClassicMacViewModel
import org.classicmac.app.data.DiskFormat
import org.classicmac.app.data.MacModel
import org.classicmac.app.data.MachineProfile
import org.classicmac.app.data.QEMU_CACHE_CHOICES_MIB
import org.classicmac.app.data.QemuThreads
import org.classicmac.app.data.Speed
import org.classicmac.app.data.qemuCacheLabel

@Composable
internal fun MachinesScreen(profiles: List<MachineProfile>, model: ClassicMacViewModel) {
    var deleting by remember { mutableStateOf<MachineProfile?>(null) }
    Column(Modifier.fillMaxSize()) {
        if (model.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (profiles.isEmpty()) {
            Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                Text("Создайте профиль и добавьте свой ROM и загрузочный диск.", style = MaterialTheme.typography.bodyLarge)
            }
        } else {
            LazyColumn(
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 96.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(profiles, key = { it.id }) { profile ->
                    val active = model.running?.profile?.id == profile.id
                    val resume = active || profile.id in model.checkpoints
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(profile.name, style = MaterialTheme.typography.titleLarge)
                            Text("${profile.model.label} · ${memoryLabel(profile.ram)} · ${profile.speed.label}")
                            Text(
                                if (!profile.model.needsRom || (profile.rom != null && profile.model in profile.rom.models)) {
                                    profile.disks.joinToString { it.label }.ifEmpty { "Диски отсутствуют" }
                                } else "Нужен ROM",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Button(onClick = { model.runProfile(profile) }, enabled = !model.busy) {
                                    Text(if (resume) "Продолжить" else "Запустить")
                                }
                                TextButton(onClick = { model.edit(profile) }, enabled = !model.busy && !active) { Text("Изменить") }
                                TextButton(onClick = { deleting = profile }, enabled = !model.busy && !active) { Text("Удалить") }
                            }
                        }
                    }
                }
            }
        }
    }

    deleting?.let { profile ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Удалить ${profile.name}?") },
            text = { Text("Профиль и его рабочие копии дисков будут удалены.") },
            confirmButton = {
                TextButton(onClick = {
                    deleting = null
                    model.deleteProfile(profile)
                }) { Text("Удалить") }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Отмена") } },
        )
    }
}

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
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
internal fun MachineEditor(profile: MachineProfile, model: ClassicMacViewModel) {
    var sha by rememberSaveable(profile.id) { mutableStateOf("") }
    var showSha by rememberSaveable(profile.id) { mutableStateOf(false) }
    val romPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) model.importRom(uri, sha)
    }
    val diskPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) model.importDraftDisk(uri)
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        if (model.busy) LinearProgressIndicator(Modifier.fillMaxWidth())

        OutlinedTextField(
            value = profile.name,
            onValueChange = { name -> model.changeDraft { it.copy(name = name.take(80)) } },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Название") },
            singleLine = true,
            enabled = !model.busy,
        )

        Section("Конфигурация") {
            ChoiceField("Модель", profile.model, MacModel.entries, { it.label }, !model.busy) { selected ->
                model.changeDraft { it.copy(model = selected, ram = selected.defaultRam) }
            }
            ChoiceField("Память", profile.ram, profile.model.memory, ::memoryLabel, !model.busy) { ram ->
                model.changeDraft { it.copy(ram = ram) }
            }
            ChoiceField("Скорость", profile.speed, Speed.entries, { it.label }, !model.busy) { speed ->
                model.changeDraft { it.copy(speed = speed) }
            }
        }

        if (profile.model == MacModel.POWERMAC_QEMU) Section("QEMU") {
            ChoiceField("Потоки TCG", profile.qemuThreads, QemuThreads.entries, { it.label }, !model.busy) { threads ->
                model.changeDraft { it.copy(qemuThreads = threads) }
            }
            ChoiceField("Буфер TCG", profile.qemuCacheMib, QEMU_CACHE_CHOICES_MIB, ::qemuCacheLabel, !model.busy) { mib ->
                model.changeDraft { it.copy(qemuCacheMib = mib) }
            }
        }

        if (profile.model.needsRom) Section("ROM") {
            val rom = profile.rom
            if (rom == null) {
                Text(
                    "ROM не выбран",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                Text(rom.label, style = MaterialTheme.typography.bodyLarge)
                Text(
                    rom.sha256,
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (profile.model !in rom.models) {
                    Text("Этот ROM не подходит выбранной модели. Подходящие:", color = MaterialTheme.colorScheme.error)
                    rom.models.forEach { suggested ->
                        OutlinedButton(
                            onClick = { model.changeDraft { it.copy(model = suggested, ram = suggested.defaultRam) } },
                            enabled = !model.busy,
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text(suggested.label) }
                    }
                }
            }
            FilledTonalButton(
                onClick = { romPicker.launch(arrayOf("*/*")) },
                enabled = !model.busy,
                modifier = Modifier.fillMaxWidth(),
            ) { Text(if (rom == null) "Импортировать ROM" else "Заменить ROM") }
            TextButton(onClick = { showSha = !showSha }) {
                Text(if (showSha) "Скрыть проверку SHA-256" else "Проверить SHA-256")
            }
            if (showSha) {
                OutlinedTextField(
                    value = sha,
                    onValueChange = { sha = it.take(64) },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Ожидаемый SHA-256 (необязательно)") },
                    singleLine = true,
                )
            }
        }

        Section("Диски · ${profile.disks.size}/${profile.model.drives}") {
            if (profile.disks.isEmpty()) {
                Text(
                    "Образов пока нет",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            profile.disks.forEachIndexed { index, disk ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            disk.label,
                            style = MaterialTheme.typography.bodyLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            disk.format.label,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (index > 0) IconButton(
                        onClick = {
                            model.changeDraft { draft ->
                                val ordered = draft.disks.toMutableList()
                                ordered.add(index - 1, ordered.removeAt(index))
                                draft.copy(disks = ordered)
                            }
                        },
                        enabled = !model.busy,
                    ) { Icon(Icons.Filled.ArrowUpward, contentDescription = "Выше") }
                    IconButton(onClick = { model.removeDraftDisk(disk) }, enabled = !model.busy) {
                        Icon(Icons.Filled.Delete, contentDescription = "Убрать")
                    }
                }
            }
            if (profile.disks.size > profile.model.drives) {
                Text("Модель поддерживает до ${profile.model.drives} дисков.", color = MaterialTheme.colorScheme.error)
            }
            FilledTonalButton(
                onClick = { diskPicker.launch(arrayOf("*/*")) },
                enabled = !model.busy && profile.disks.size < profile.model.drives,
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Импортировать образ") }
            if (profile.model == MacModel.POWERMAC) {
                Text(
                    "SheepShaver: нужен PPC-ROM («Mac OS ROM», обычно 4 МиБ или CHRP-BOOT) и 64-битное устройство. " +
                        "Поддерживается Mac OS 9.0–9.0.4; 9.1+ не запустится. Для установки вставьте CD-образ .iso первым в списке.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (profile.model == MacModel.POWERMAC_QEMU) {
                Text(
                    "QEMU (mac99, G4): ROM не нужен, годятся Mac OS 9.1–9.2.2 и 9.0.x. Нужно 64-битное устройство. " +
                        "До 4 дисков; CD-образ (.iso) вставьте до запуска, после установки уберите его. " +
                        "Образы .dc42 не поддерживаются. Мышь — только относительная (режим «Трекпад»), звука нет.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (profile.model.hasHardDrives) {
                OutlinedButton(
                    onClick = model::createDraftHardDisk,
                    enabled = !model.busy && profile.disks.size < profile.model.drives,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(if (profile.model.isPowerPc) "Создать жёсткий диск · 2 ГиБ" else "Создать жёсткий диск · 256 МиБ") }
                if (profile.disks.any { it.format == DiskFormat.CD }) {
                    Text(
                        "Для установки переместите CD на первое место.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

internal fun memoryLabel(kib: Int): String = if (kib < 1024) "$kib КиБ" else "${kib / 1024} МиБ"

@Composable
internal fun <T> ChoiceField(
    title: String,
    selected: T,
    choices: List<T>,
    label: (T) -> String,
    enabled: Boolean = true,
    onChoose: (T) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    val active = enabled && choices.size > 1
    Box(Modifier.fillMaxWidth()) {
        OutlinedTextField(
            value = label(selected),
            onValueChange = {},
            readOnly = true,
            enabled = active,
            label = { Text(title) },
            trailingIcon = { Icon(Icons.Filled.ArrowDropDown, contentDescription = null) },
            modifier = Modifier.fillMaxWidth(),
        )
        if (active) Box(Modifier.matchParentSize().clickable { open = true })
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            choices.forEach { choice ->
                DropdownMenuItem(
                    text = { Text(label(choice)) },
                    onClick = {
                        open = false
                        onChoose(choice)
                    },
                    enabled = selected != choice,
                )
            }
        }
    }
}

@Composable
internal fun <T> ChoiceButton(
    title: String,
    selected: T,
    choices: List<T>,
    label: (T) -> String,
    enabled: Boolean = true,
    onChoose: (T) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { open = true }, enabled = enabled && choices.size > 1) {
            Text("$title · ${label(selected)}")
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            choices.forEach { choice ->
                DropdownMenuItem(
                    text = { Text(label(choice)) },
                    onClick = {
                        open = false
                        onChoose(choice)
                    },
                    enabled = selected != choice,
                )
            }
        }
    }
}
