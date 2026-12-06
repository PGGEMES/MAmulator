package org.classicmac.app.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import org.classicmac.app.ActiveMachine
import org.classicmac.app.ClassicMacViewModel
import org.classicmac.app.MainActivity
import org.classicmac.app.data.AppSettings
import org.classicmac.app.data.MouseMode
import org.classicmac.app.data.ScreenScale
import org.classicmac.app.data.Speed
import org.classicmac.app.emulator.MAC_CMD
import org.classicmac.app.emulator.MAC_CONTROL
import org.classicmac.app.emulator.MAC_DOWN
import org.classicmac.app.emulator.MAC_ESCAPE
import org.classicmac.app.emulator.MAC_LEFT
import org.classicmac.app.emulator.MAC_OPTION
import org.classicmac.app.emulator.MAC_RIGHT
import org.classicmac.app.emulator.MAC_UP
import org.classicmac.app.emulator.MacSurfaceView
import org.classicmac.core.MachineCore

private enum class MachineDialog { SPEED, DISKS, DISPLAY, RAM, RESTART, STOP }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun EmulatorScreen(
    activity: MainActivity,
    running: ActiveMachine,
    settings: AppSettings,
    model: ClassicMacViewModel,
    rotate: () -> Unit,
    showCatalog: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    var dialog by rememberSaveable { mutableStateOf<MachineDialog?>(null) }
    var keys by rememberSaveable { mutableStateOf(false) }
    var topBarVisible by rememberSaveable(running.profile.id) { mutableStateOf(true) }
    BackHandler { topBarVisible = !topBarVisible }
    val diskPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) model.importActiveDisk(uri)
    }
    val playing = model.playing

    Column(Modifier.fillMaxSize().imePadding()) {
        if (topBarVisible) Surface(
            modifier = Modifier.fillMaxWidth().pointerInput(Unit) {
                val threshold = 24.dp.toPx()
                var distance = 0f
                detectVerticalDragGestures(
                    onDragStart = { distance = 0f },
                    onDragEnd = { if (distance < -threshold) topBarVisible = false },
                    onVerticalDrag = { _, amount -> distance += amount },
                )
            },
            color = MaterialTheme.colorScheme.surfaceContainer,
        ) {
            Row(
                Modifier.fillMaxWidth().height(40.dp).padding(start = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    running.profile.name,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                IconButton(
                    onClick = { activity.emulatorSurface?.showKeyboard() },
                    enabled = playing,
                    modifier = Modifier.size(40.dp),
                ) { Icon(Icons.Filled.Keyboard, contentDescription = "Клавиатура") }
                TextButton(
                    onClick = { keys = !keys },
                    contentPadding = PaddingValues(horizontal = 8.dp),
                ) { Text("Клавиши") }
                Box {
                    IconButton(
                        onClick = { menu = true },
                        enabled = !model.busy,
                        modifier = Modifier.size(40.dp),
                    ) { Icon(Icons.Filled.MoreVert, contentDescription = "Меню") }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        MenuAction(if (running.manualPause) "Продолжить" else "Пауза") { menu = false; model.togglePause() }
                        MenuAction("Скорость · ${running.profile.speed.label}") { menu = false; dialog = MachineDialog.SPEED }
                        MenuAction("Диски") { menu = false; dialog = MachineDialog.DISKS }
                        MenuAction("Каталог образов") { menu = false; showCatalog() }
                        MenuAction("Масштаб и мышь") { menu = false; dialog = MachineDialog.DISPLAY }
                        MenuAction("Гостевая RAM") { menu = false; dialog = MachineDialog.RAM }
                        MenuAction("Повернуть экран") { menu = false; rotate() }
                        MenuAction("Перезапуск") { menu = false; dialog = MachineDialog.RESTART }
                        MenuAction("Выключить") { menu = false; dialog = MachineDialog.STOP }
                        if (running.profile.model.supportsSnapshots) {
                            MenuAction("Сохранить и выйти") { menu = false; model.stopMachine(save = true) }
                        }
                    }
                }
            }
        }
        if (model.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        Box(Modifier.fillMaxWidth().weight(1f).background(Color.Black)) {
            key(running.format) {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { context -> MacSurfaceView(context, running.format).also { activity.emulatorSurface = it } },
                    onRelease = { view ->
                        if (activity.emulatorSurface === view) activity.emulatorSurface = null
                    },
                    update = { it.display(settings, playing) },
                )
            }
            if (running.manualPause) {
                TextButton(onClick = model::togglePause, modifier = Modifier.align(Alignment.Center)) {
                    Text("Продолжить", color = Color.White)
                }
            }
        }
        if (keys) MacKeyRow(playing)
    }

    when (dialog) {
        MachineDialog.SPEED -> AlertDialog(
            onDismissRequest = { dialog = null },
            title = { Text("Скорость") },
            text = {
                Column {
                    Speed.entries.forEach { speed ->
                        TextButton(onClick = { model.setSpeed(speed); dialog = null }, enabled = speed != running.profile.speed) {
                            Text(speed.label)
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { dialog = null }) { Text("Готово") } },
        )
        MachineDialog.DISKS -> AlertDialog(
            onDismissRequest = { dialog = null },
            title = { Text("Диски") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (running.profile.disks.isEmpty()) Text("Добавьте образ диска Macintosh.")
                    running.profile.disks.forEach { disk ->
                        val slot = running.slots.indexOf(disk)
                        Text(disk.label, style = MaterialTheme.typography.bodyMedium)
                        if (running.profile.model.supportsLiveMedia) Row {
                            if (slot >= 0) {
                                TextButton(onClick = { model.ejectDisk(slot) }, enabled = !model.busy) { Text("Извлечь") }
                            } else {
                                TextButton(onClick = { model.reinsertDisk(disk) }, enabled = !model.busy) { Text("Вставить") }
                                TextButton(onClick = { model.forgetDisk(disk) }, enabled = !model.busy) { Text("Убрать из профиля") }
                            }
                        }
                    }
                    if (!running.profile.model.supportsLiveMedia) {
                        Text("После выключения Quadra образы можно изменить в её профиле.")
                    }
                }
            },
            confirmButton = {
                if (running.profile.model.supportsLiveMedia) TextButton(
                    onClick = { diskPicker.launch(arrayOf("*/*")) },
                    enabled = !model.busy && running.profile.disks.size < running.profile.model.drives,
                ) { Text("Импортировать") }
            },
            dismissButton = { TextButton(onClick = { dialog = null }) { Text("Готово") } },
        )
        MachineDialog.DISPLAY -> AlertDialog(
            onDismissRequest = { dialog = null },
            title = { Text("Масштаб и мышь") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    ChoiceButton("Масштаб", settings.scale, ScreenScale.entries, { it.label }) { value ->
                        model.changeSettings { it.copy(scale = value) }
                    }
                    ChoiceButton("Мышь", settings.mouse, MouseMode.entries, { it.label }) { value ->
                        model.changeSettings { it.copy(mouse = value) }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { dialog = null }) { Text("Готово") } },
        )
        MachineDialog.RAM -> RamEditorDialog(running.profile.ram * 1024) { dialog = null }
        MachineDialog.RESTART, MachineDialog.STOP -> {
            val restart = dialog == MachineDialog.RESTART
            AlertDialog(
                onDismissRequest = { dialog = null },
                title = { Text(if (restart) "Перезапустить Macintosh?" else "Выключить Macintosh?") },
                text = { Text("Сохраните открытые документы внутри Macintosh перед продолжением.") },
                confirmButton = {
                    TextButton(onClick = {
                        dialog = null
                        if (restart) model.restartMachine() else model.stopMachine(save = false)
                    }) { Text(if (restart) "Перезапустить" else "Выключить") }
                },
                dismissButton = { TextButton(onClick = { dialog = null }) { Text("Отмена") } },
            )
        }
        null -> Unit
    }
}

@Composable
private fun MenuAction(title: String, action: () -> Unit) =
    DropdownMenuItem(text = { Text(title) }, onClick = action)

@Composable
private fun MacKeyRow(playing: Boolean) {
    var sticky by remember { mutableStateOf(emptySet<Int>()) }
    LaunchedEffect(playing) { if (!playing) sticky = emptySet() }
    DisposableEffect(Unit) {
        onDispose { sticky.forEach { MachineCore.sendKey(it, false) } }
    }
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        listOf("⌘ Cmd" to MAC_CMD, "Option" to MAC_OPTION, "Control" to MAC_CONTROL).forEach { (title, code) ->
            val selected = code in sticky
            FilterChip(
                selected = selected,
                enabled = playing,
                onClick = {
                    sticky = if (selected) sticky - code else sticky + code
                    MachineCore.sendKey(code, !selected)
                },
                label = { Text(title) },
            )
        }
        listOf("Esc" to MAC_ESCAPE, "←" to MAC_LEFT, "↑" to MAC_UP, "↓" to MAC_DOWN, "→" to MAC_RIGHT)
            .forEach { (title, code) ->
                FilterChip(
                    selected = false,
                    enabled = playing,
                    onClick = {
                        MachineCore.sendKey(code, true)
                        MachineCore.sendKey(code, false)
                    },
                    label = { Text(title) },
                )
            }
    }
}
