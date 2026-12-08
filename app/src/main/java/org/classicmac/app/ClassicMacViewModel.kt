package org.classicmac.app

import android.app.Application
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.classicmac.app.catalog.CatalogEntry
import org.classicmac.app.catalog.CatalogRepository
import org.classicmac.app.catalog.isHttps
import org.classicmac.app.data.AppLog
import org.classicmac.app.data.AppSettings
import org.classicmac.app.data.DiskRef
import org.classicmac.app.data.MacModel
import org.classicmac.app.data.MachineProfile
import org.classicmac.app.data.MediaFiles
import org.classicmac.app.data.Preferences
import org.classicmac.app.data.Speed
import org.classicmac.app.emulator.MacSession
import org.classicmac.app.emulator.diskError
import org.classicmac.app.emulator.playMacAudio
import org.classicmac.core.FrameFormat
import org.classicmac.core.MachineCore

internal data class ActiveMachine(
    val profile: MachineProfile,
    val slots: List<DiskRef?>,
    val format: FrameFormat,
    val manualPause: Boolean = false,
)

internal data class CatalogState(
    val entries: List<CatalogEntry> = emptyList(),
    val loading: Boolean = false,
    val notice: String? = null,
)

internal class ClassicMacViewModel(application: Application) : AndroidViewModel(application) {
    private val preferences = Preferences(application)
    private val media = MediaFiles(application)
    val log = AppLog(application)
    val catalog = CatalogRepository(application)
    private var catalogJob: Job? = null
    var catalogState by mutableStateOf(CatalogState())
        private set
    private val emulator = MacSession(application, media, log)
    private val operations = Mutex()
    private var foregroundActive by mutableStateOf(false)
    private var checkpointing by mutableStateOf(false)
    private var nativePaused = true

    var editor by mutableStateOf<MachineProfile?>(null)
        private set
    var running by mutableStateOf<ActiveMachine?>(null)
        private set
    var showMachine by mutableStateOf(false)
        private set
    var busy by mutableStateOf(false)
        private set
    var message by mutableStateOf<String?>(null)
        private set
    var checkpoints by mutableStateOf(emptySet<String>())
        private set

    val profiles = preferences.profiles.catch { error ->
        report("Не удалось прочитать профили.", error)
        emit(emptyList())
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val settings = preferences.settings.catch { error ->
        report("Не удалось прочитать настройки.", error)
        emit(AppSettings())
    }.stateIn(viewModelScope, SharingStarted.Eagerly, AppSettings())

    var ready by mutableStateOf(false)
        private set

    val playing: Boolean
        get() = running?.let { foregroundActive && showMachine && !it.manualPause && !checkpointing } == true

    init {
        viewModelScope.launch {
            try {
                val machines = preferences.profiles.first()
                preferences.settings.first()
                refreshCheckpoints(machines)
                val active = preferences.activeProfile.first()
                val profile = machines.find { it.id == active && it.id in checkpoints }
                if (profile != null) runProfile(profile)
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                report("Не удалось восстановить предыдущий сеанс.", error)
            } finally {
                ready = true
            }
        }

        viewModelScope.launch {
            androidx.compose.runtime.snapshotFlow { playing }.collectLatest { play ->
                if (play) monitorMachine()
            }
        }

        viewModelScope.launch {
            androidx.compose.runtime.snapshotFlow { playing }.collectLatest { play ->
                if (play) settings.collectLatest { value ->
                    MachineCore.setSound(value.sound)
                    if (value.sound) {
                        try {
                            withContext(Dispatchers.IO) { playMacAudio() }
                        } catch (error: Exception) {
                            if (error is CancellationException) throw error
                            report("Не удалось включить звук.", error)
                        }
                    }
                }
            }
        }
    }

    private suspend fun monitorMachine() {
        while (true) {
            delay(350)
            val active = running ?: return
            if (!MachineCore.isRunning()) {
                emulator.stopReason(active.profile)?.let { report(it) }
                stopMachine(save = false)
                return
            }
            val slots = emulator.mounted(active.profile)
            if (slots != active.slots) running = active.copy(slots = slots)
            val warning = MachineCore.takeWarning()
            if (warning != 0) report(diskError(warning))
        }
    }

    fun setForeground(value: Boolean) {
        foregroundActive = value
        syncPause()
        if (!value && running?.profile?.model?.supportsSnapshots == true) {
            viewModelScope.launch {
                operations.withLock {
                    if (!foregroundActive) running?.profile?.let { saveCheckpoint(it) }
                }
            }
        }
    }

    fun clearMessage() {
        message = null
    }

    fun edit(profile: MachineProfile = MachineProfile()) {
        if (!busy) editor = profile
    }

    fun closeEditor() {
        if (busy) return
        val draft = editor
        editor = null
        if (draft != null) {
            val stillUsed = profiles.value.flatMap { it.disks }.toSet()
            viewModelScope.launch(Dispatchers.IO) { draft.disks.filterNot { it in stillUsed }.forEach(media::discard) }
        }
    }

    fun changeDraft(change: (MachineProfile) -> MachineProfile) {
        if (!busy) editor = editor?.let(change)
    }

    fun importRom(uri: Uri, expectedSha256: String) = perform("Не удалось импортировать ROM.") {
        val draft = editor ?: return@perform
        val rom = withContext(Dispatchers.IO) { media.importRom(uri, expectedSha256) }
        editor = draft.copy(rom = rom)
    }

    fun importDraftDisk(uri: Uri) = perform("Не удалось импортировать образ.") {
        val draft = editor ?: return@perform
        require(draft.disks.size < draft.model.drives) { "Все дисководы заняты." }
        val disk = withContext(Dispatchers.IO) { media.importDisk(uri, draft.model) }
        editor = draft.copy(disks = draft.disks + disk)
    }

    fun createDraftHardDisk() = perform("Не удалось создать жёсткий диск.") {
        val draft = editor ?: return@perform
        require(draft.model.hasHardDrives) { "Выберите профиль Quadra или Power Mac." }
        require(draft.disks.size < draft.model.drives) { "В профиле нет места для ещё одного диска." }
        val disk = withContext(Dispatchers.IO) { media.createHardDisk(draft.model) }
        editor = draft.copy(disks = draft.disks + disk)
    }

    fun removeDraftDisk(disk: DiskRef) {
        val draft = editor ?: return
        changeDraft { it.copy(disks = it.disks - disk) }
        if (!busy && profiles.value.none { disk in it.disks } && draft.disks.contains(disk)) {
            viewModelScope.launch(Dispatchers.IO) { media.discard(disk) }
        }
    }

    fun saveDraft() = perform("Не удалось сохранить профиль.") {
        val draft = editor ?: return@perform
        require(draft.name.isNotBlank()) { "Введите название машины." }
        require(draft.disks.size <= draft.model.drives) { "Уберите лишние образы из профиля." }
        require(draft.disks.all { it.format.supports(draft.model) }) { "Уберите образы для других моделей." }
        val previous = profiles.value.find { it.id == draft.id }
        preferences.saveProfile(draft.copy(name = draft.name.trim()))
        editor = null
        withContext(Dispatchers.IO) {
            if (previous != null && (
                previous.model != draft.model || previous.ram != draft.ram ||
                    previous.rom?.sha256 != draft.rom?.sha256 || previous.disks != draft.disks
                )) emulator.discardCheckpoint(draft)
            previous?.disks?.minus(draft.disks.toSet())?.forEach(media::discard)
        }
        refreshCheckpoints()
    }

    fun deleteProfile(profile: MachineProfile) = perform("Не удалось удалить профиль.") {
        require(running?.profile?.id != profile.id) { "Выключите машину перед удалением профиля." }
        preferences.deleteProfile(profile.id)
        withContext(Dispatchers.IO) {
            emulator.discardCheckpoint(profile)
            profile.disks.forEach(media::discard)
        }
        refreshCheckpoints()
    }

    fun runProfile(profile: MachineProfile, restore: Boolean = true) = perform("Не удалось запустить машину.") {
        if (profile.model.needsRom && (profile.rom == null || profile.model !in profile.rom.models)) {
            editor = profile
            report("Импортируйте подходящий ROM в профиль ${profile.name}.")
            return@perform
        }
        if (running?.profile?.id == profile.id) {
            showMachine = true
            syncPause()
            return@perform
        }
        if (running != null) {
            closeMachine(save = true)
            if (running != null) return@perform
        }
        openMachine(profile, restore)
    }

    fun restartMachine() = perform("Не удалось перезапустить машину.") {
        val profile = running?.profile ?: return@perform
        closeMachine(save = false)
        openMachine(profile, restore = false)
    }

    fun stopMachine(save: Boolean) = perform("Не удалось остановить машину.") {
        closeMachine(save)
    }

    fun togglePause() {
        if (busy) return
        running = running?.let { it.copy(manualPause = !it.manualPause) }
        syncPause()
    }

    fun setSpeed(speed: Speed) = perform("Не удалось изменить скорость.") {
        val active = running ?: return@perform
        val updated = active.profile.copy(speed = speed)
        preferences.saveProfile(updated)
        MachineCore.setSpeed(speed.nativeValue)
        running = active.copy(profile = updated)
    }

    fun showOverview() {
        showMachine = false
        syncPause()
    }

    fun returnToMachine() {
        showMachine = true
        syncPause()
    }

    fun importActiveDisk(uri: Uri) = perform("Не удалось вставить образ.") {
        val active = running ?: return@perform
        require(active.profile.model.supportsLiveMedia) { diskError(MachineCore.DISK_SHUTDOWN_REQUIRED) }
        require(active.profile.disks.size < active.profile.model.drives) {
            "Уберите один из образов из машины перед импортом."
        }
        val disk = withContext(Dispatchers.IO) { media.importDisk(uri, active.profile.model) }
        addDisk(active.profile, disk)
    }

    fun ejectDisk(slot: Int) = perform("Не удалось извлечь диск.") {
        val active = running ?: return@perform
        val disk = active.slots.getOrNull(slot) ?: return@perform
        withContext(Dispatchers.IO) {
            check(MachineCore.ejectDisk(slot)) { "Образ не удалось извлечь." }
        }
        // The configured boot media stay available for reinsertion and restart.
        running = active.copy(slots = emulator.mounted(active.profile))
        log.write("Извлечён образ ${disk.format.label}")
    }

    fun reinsertDisk(disk: DiskRef) = perform("Не удалось вставить диск.") {
        val active = running ?: return@perform
        withContext(Dispatchers.IO) { emulator.mount(disk) }
        running = active.copy(slots = emulator.mounted(active.profile))
    }

    fun forgetDisk(disk: DiskRef) = perform("Не удалось убрать образ из профиля.") {
        val active = running ?: return@perform
        require(disk !in emulator.mounted(active.profile)) { "Сначала извлеките диск." }
        val updated = active.profile.copy(disks = active.profile.disks - disk)
        preferences.saveProfile(updated)
        running = active.copy(profile = updated)
        withContext(Dispatchers.IO) { emulator.discardCheckpoint(updated) }
        checkpoints = checkpoints - updated.id
    }

    fun showError(text: String, error: Throwable? = null) = report(text, error)

    fun refreshCatalog(url: String = settings.value.manifestUrl) {
        catalogJob?.cancel()
        catalogState = CatalogState(loading = true)
        catalogJob = viewModelScope.launch {
            try {
                val local = withContext(Dispatchers.IO) { catalog.cached(url) }
                catalogState = CatalogState(local.entries, loading = url.isNotEmpty())
                if (url.isNotEmpty()) {
                    val remote = withContext(Dispatchers.IO) { catalog.fetch(url) }
                    catalogState = CatalogState(remote.entries)
                }
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                catalogState = catalogState.copy(
                    loading = false,
                    notice = if (catalogState.entries.isNotEmpty()) "Манифест недоступен. Показан сохранённый каталог."
                    else "Не удалось прочитать каталог.",
                )
                log.write("Ошибка манифеста", error)
            }
        }
    }

    fun setManifestUrl(text: String) {
        val url = text.trim()
        val parsed = url.takeIf { it.length <= 2000 }?.toHttpUrlOrNull()?.takeIf(::isHttps)
        if (url.isNotEmpty() && parsed == null) {
            report("Укажите HTTPS-адрес манифеста.")
            return
        }
        changeSettings { it.copy(manifestUrl = parsed?.toString().orEmpty()) }
    }

    fun clearCatalogCache() = perform("Не удалось очистить кэш.") {
        catalogJob?.cancel()
        withContext(Dispatchers.IO) { catalog.clear() }
        catalogState = CatalogState()
        report("Кэш каталога очищен.")
    }

    fun downloadCatalogImage(entry: CatalogEntry) {
        try {
            catalog.enqueue(entry)
        } catch (error: Exception) {
            report("Не удалось запустить скачивание.", error)
        }
    }

    fun useCatalogImage(entry: CatalogEntry, profile: MachineProfile? = null) =
        perform("Не удалось использовать образ.") {
            val current = profile?.let { selected -> preferences.profiles.first().find { it.id == selected.id } }
            if (profile != null) require(current != null && entry.supports(current)) { "Выберите совместимую машину." }
            val disk = withContext(Dispatchers.IO) {
                catalog.useImage(entry) { media.copyCatalogDisk(it, entry.title, entry.format) }
            }
            if (current != null) {
                addDisk(current, disk)
            } else {
                val mac = entry.models.first { it.memory.last() >= entry.minimumRamKiB }
                val ram = mac.memory.first { it >= maxOf(mac.defaultRam, entry.minimumRamKiB) }
                editor = MachineProfile(
                    name = "${mac.label} · ${entry.title}".take(80),
                    model = mac,
                    ram = ram,
                    disks = listOf(disk),
                )
            }
        }

    fun changeSettings(change: (AppSettings) -> AppSettings) {
        viewModelScope.launch {
            try {
                preferences.updateSettings(change)
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                report("Не удалось сохранить настройки.", error)
            }
        }
    }

    private fun perform(fallback: String, block: suspend () -> Unit) {
        if (busy) return
        busy = true
        viewModelScope.launch {
            try {
                operations.withLock { block() }
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                report(error.message ?: fallback, error)
            } finally {
                busy = false
            }
        }
    }

    private suspend fun openMachine(profile: MachineProfile, restore: Boolean) {
        val result = try {
            withContext(Dispatchers.IO) { emulator.start(profile, restore, settings.value.sound) }
        } catch (cancelled: CancellationException) {
            withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) { MachineCore.stop() }
            throw cancelled
        }
        running = ActiveMachine(profile, result.slots, result.format)
        showMachine = true
        nativePaused = true
        syncPause()
        preferences.setActiveProfile(profile.id)
        if (result.stateRejected) report("Снимок не восстановился. Машина загружена заново.")
        log.write("Запущен ${profile.model.label}")
    }

    private suspend fun closeMachine(save: Boolean) {
        val active = running ?: return
        showMachine = false
        syncPause()
        if (save && active.profile.model.supportsSnapshots && !saveCheckpoint(active.profile)) {
            showMachine = true
            syncPause()
            return
        }
        withContext(Dispatchers.IO) {
            MachineCore.stop()
            if (!save) emulator.discardCheckpoint(active.profile)
        }
        nativePaused = true
        running = null
        preferences.setActiveProfile(null)
        refreshCheckpoints()
    }

    private suspend fun saveCheckpoint(profile: MachineProfile): Boolean {
        if (!profile.model.supportsSnapshots || !MachineCore.isRunning()) return false
        checkpointing = true
        syncPause()
        return try {
            withContext(Dispatchers.IO) { emulator.checkpoint(profile) }
            checkpoints = checkpoints + profile.id
            true
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            report("Не удалось сохранить снимок машины.", error)
            false
        } finally {
            checkpointing = false
            syncPause()
        }
    }

    private suspend fun refreshCheckpoints(machines: List<MachineProfile>? = null) {
        val current = machines ?: preferences.profiles.first()
        checkpoints = withContext(Dispatchers.IO) {
            current.filter(emulator::hasCheckpoint).map { it.id }.toSet()
        }
    }

    private fun syncPause() {
        if (running == null) return
        val pause = !playing
        if (pause != nativePaused) {
            if (pause) MachineCore.releaseInput()
            MachineCore.pause(pause)
            nativePaused = pause
        }
    }

    private suspend fun addDisk(profile: MachineProfile, disk: DiskRef) {
        val active = running?.takeIf { it.profile.id == profile.id }
        val current = active?.profile ?: profile
        val updated = current.copy(disks = current.disks + disk)
        var slot = -1
        try {
            require(current.disks.size < current.model.drives) { "В профиле нет свободного дисковода." }
            require(disk.format.supports(current.model)) { "Этот образ предназначен для другой модели." }
            if (active != null) {
                check(current.model.supportsLiveMedia) { diskError(MachineCore.DISK_SHUTDOWN_REQUIRED) }
                slot = withContext(Dispatchers.IO) { emulator.mount(disk) }
            }
            preferences.saveProfile(updated)
        } catch (error: Exception) {
            withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) {
                if (slot >= 0) MachineCore.ejectDisk(slot)
                media.discard(disk)
            }
            throw error
        }
        if (active != null) running = active.copy(profile = updated, slots = emulator.mounted(updated))
        withContext(Dispatchers.IO) { emulator.discardCheckpoint(updated) }
        checkpoints = checkpoints - updated.id
    }

    private fun report(text: String, error: Throwable? = null) {
        message = text
        log.write(text, error)
    }

    override fun onCleared() {
        if (running != null) MachineCore.stop()
        super.onCleared()
    }
}
