package org.classicmac.app.emulator

import android.content.Context
import org.classicmac.app.data.AppLog
import org.classicmac.app.data.DiskRef
import org.classicmac.app.data.MachineProfile
import org.classicmac.app.data.MediaFiles
import org.classicmac.core.FrameFormat
import org.classicmac.core.MachineCore
import java.io.File

internal data class BootResult(
    val slots: List<DiskRef?>,
    val format: FrameFormat,
    val stateRejected: Boolean,
)

internal class MacSession(context: Context, private val media: MediaFiles, private val log: AppLog) {
    private val checkpoints = CheckpointFiles(context)
    private val qemu = QemuRuntime(context)

    fun hasCheckpoint(profile: MachineProfile): Boolean = profile.model.supportsSnapshots && checkpoints.exists(profile)

    /** Why a machine stopped on its own, when the core left an explanation (QEMU log). */
    fun stopReason(profile: MachineProfile): String? =
        if (profile.model == org.classicmac.app.data.MacModel.POWERMAC_QEMU)
            qemu.logTail()?.let { "QEMU остановился:\n$it" }
        else null

    fun discardCheckpoint(profile: MachineProfile) = checkpoints.clear(profile)

    fun start(profile: MachineProfile, restore: Boolean, sound: Boolean): BootResult {
        require(!profile.model.requiresArm64 || org.classicmac.app.data.deviceSupportsArm64()) {
            "${profile.model.label} требует 64-битное устройство (arm64-v8a)."
        }
        val rom = if (profile.model.needsRom) {
            requireNotNull(profile.rom) { "Импортируйте ROM для ${profile.model.label}." }
        } else null
        require(rom == null || profile.model in rom.models) {
            "Этот ROM подходит для ${rom?.models?.joinToString { it.label }}."
        }
        require(profile.ram in profile.model.memory && profile.disks.size <= profile.model.drives) {
            "Проверьте объём памяти и количество дискет в профиле."
        }
        require(profile.disks.all { it.format.supports(profile.model) }) { "В профиле есть образ для другой модели." }
        // QEMU takes a directory with its firmware instead of a ROM file.
        val romFile = if (rom != null) media.verifyRom(rom) else qemu.prepare()
        if (rom == null) qemu.writeOptions(profile.qemuThreads.arg, profile.qemuCacheMib)
        var rejected = false
        if (restore && hasCheckpoint(profile)) {
            try {
                val checkpoint = checkpoints.read(profile)
                val mediaByName = profile.disks.associateBy { it.file }
                startCore(profile, romFile, sound)
                checkpoint.slots.forEachIndexed { slot, file ->
                    if (file != null) mount(mediaByName.getValue(file), slot)
                }
                check(MachineCore.restoreState(checkpoint.state)) { "Снимок несовместим с текущими образами или сборкой." }
                return BootResult(mounted(profile), MachineCore.frameFormat(), false)
            } catch (error: Exception) {
                MachineCore.stop()
                checkpoints.clear(profile)
                rejected = true
                log.write("Снимок машины отклонён", error)
            }
        }
        startCore(profile, romFile, sound)
        try {
            profile.disks.forEachIndexed { slot, disk -> mount(disk, slot) }
            checkStart(MachineCore.finishBoot())
        } catch (error: Exception) {
            MachineCore.stop()
            throw error
        }
        return BootResult(mounted(profile), MachineCore.frameFormat(), rejected)
    }

    fun mount(disk: DiskRef, slot: Int = -1): Int {
        val result = MachineCore.insertDisk(media.diskFile(disk).absolutePath, slot)
        check(result >= 0) { diskError(result) }
        return result
    }

    fun mounted(profile: MachineProfile): List<DiskRef?> {
        val known = profile.disks.associateBy { it.file }
        return MachineCore.mountedDisks().take(profile.model.drives).map { path ->
            path?.let { known[File(it).name] }
        }
    }

    fun checkpoint(profile: MachineProfile) {
        val state = checkNotNull(MachineCore.saveState()) { "Не удалось получить снимок машины." }
        checkpoints.save(profile, MachineCore.mountedDisks(), state)
    }

    private fun startCore(profile: MachineProfile, rom: File, sound: Boolean) {
        val result = MachineCore.start(rom.absolutePath, profile.model.nativeId, profile.ram, paused = true)
        checkStart(result)
        MachineCore.setSpeed(profile.speed.nativeValue)
        MachineCore.setSound(sound)
    }

    private fun checkStart(result: Int) {
        check(result == MachineCore.OK) {
            when (result) {
                MachineCore.ROM_MISSING -> "ROM не найден. Импортируйте его в профиле."
                MachineCore.ROM_INVALID -> "Ядро отклонило ROM для выбранной модели."
                MachineCore.UNSUPPORTED -> "Эта модель и объём памяти недоступны."
                MachineCore.BUSY -> "Другая машина ещё запущена."
                else -> "Не удалось запустить ядро эмулятора."
            }
        }
    }
}

internal fun diskError(error: Int): String = when (error) {
    MachineCore.DISK_FULL -> "Все дисководы заняты."
    MachineCore.DISK_INVALID -> "Ядро эмулятора не распознало образ."
    MachineCore.DISK_SHUTDOWN_REQUIRED -> "Выключите машину и добавьте образ в её профиль."
    MachineCore.DISK_IN_USE -> "Этот образ уже вставлен."
    else -> "Не удалось открыть образ диска."
}
