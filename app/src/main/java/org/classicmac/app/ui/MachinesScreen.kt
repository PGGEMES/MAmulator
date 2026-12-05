package org.classicmac.app.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.unit.dp
import org.classicmac.app.ClassicMacViewModel
import org.classicmac.app.data.DiskFormat
import org.classicmac.app.data.MacModel
import org.classicmac.app.data.MachineProfile
import org.classicmac.app.data.Speed

@Composable
internal fun MachinesScreen(profiles: List<MachineProfile>, model: ClassicMacViewModel) {
    var deleting by remember { mutableStateOf<MachineProfile?>(null) }
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.End,
        ) {
            Button(onClick = { model.edit() }, enabled = !model.busy) { Text("Новая машина") }
        }
        if (model.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (profiles.isEmpty()) {
            Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                Text("Создайте профиль и добавьте свой ROM и загрузочный диск.", style = MaterialTheme.typography.bodyLarge)
            }
        } else {
            LazyColumn(
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 16.dp),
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
                                if (profile.rom != null && profile.model in profile.rom.models) {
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
        verticalArrangement = Arrangement.spacedBy(12.dp),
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
        ChoiceButton("Модель", profile.model, MacModel.entries, { it.label }, !model.busy) { selected ->
            model.changeDraft { it.copy(model = selected, ram = selected.defaultRam) }
        }
        ChoiceButton("Память", profile.ram, profile.model.memory, ::memoryLabel, !model.busy) { ram ->
            model.changeDraft { it.copy(ram = ram) }
        }
        ChoiceButton("Скорость", profile.speed, Speed.entries, { it.label }, !model.busy) { speed ->
            model.changeDraft { it.copy(speed = speed) }
        }
        HorizontalDivider()
        Text("ROM", style = MaterialTheme.typography.titleMedium)
        profile.rom?.let { rom ->
            Text(rom.label)
            Text(rom.sha256, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
            if (profile.model !in rom.models) {
                Text("Подходящие модели", color = MaterialTheme.colorScheme.error)
                rom.models.forEach { suggested ->
                    OutlinedButton(
                        onClick = { model.changeDraft { it.copy(model = suggested, ram = suggested.defaultRam) } },
                        enabled = !model.busy,
                    ) { Text(suggested.label) }
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(onClick = { romPicker.launch(arrayOf("*/*")) }, enabled = !model.busy) {
                Text(if (profile.rom == null) "Импортировать ROM" else "Заменить ROM")
            }
            TextButton(onClick = { showSha = !showSha }) { Text("SHA-256") }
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
        HorizontalDivider()
        Text("Диски", style = MaterialTheme.typography.titleMedium)
        profile.disks.forEachIndexed { index, disk ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(disk.label, style = MaterialTheme.typography.bodyMedium)
                    Text(disk.format.label, style = MaterialTheme.typography.bodySmall)
                }
                if (index > 0) TextButton(
                    onClick = {
                        model.changeDraft { draft ->
                            val ordered = draft.disks.toMutableList()
                            ordered.add(index - 1, ordered.removeAt(index))
                            draft.copy(disks = ordered)
                        }
                    },
                    enabled = !model.busy,
                ) { Text("Выше") }
                TextButton(onClick = { model.removeDraftDisk(disk) }, enabled = !model.busy) { Text("Убрать") }
            }
        }
        if (profile.disks.size > profile.model.drives) {
            Text("Модель поддерживает до ${profile.model.drives} дисков.", color = MaterialTheme.colorScheme.error)
        }
        OutlinedButton(
            onClick = { diskPicker.launch(arrayOf("*/*")) },
            enabled = !model.busy && profile.disks.size < profile.model.drives,
        ) { Text("Импортировать образ") }
        if (profile.model == MacModel.QUADRA) {
            OutlinedButton(
                onClick = model::createDraftHardDisk,
                enabled = !model.busy && profile.disks.size < profile.model.drives,
            ) { Text("Создать жёсткий диск · 256 МиБ") }
            if (profile.disks.any { it.format == DiskFormat.CD }) {
                Text("Для установки переместите CD на первое место.", style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

internal fun memoryLabel(kib: Int): String = if (kib < 1024) "$kib КиБ" else "${kib / 1024} МиБ"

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
