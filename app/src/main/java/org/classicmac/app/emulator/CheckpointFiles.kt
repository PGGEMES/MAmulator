package org.classicmac.app.emulator

import android.content.Context
import android.util.AtomicFile
import org.classicmac.app.data.MachineProfile
import org.classicmac.core.MachineCore
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException

internal data class Checkpoint(val slots: List<String?>, val state: ByteArray)

internal class CheckpointFiles(context: Context) {
    private val directory = File(context.filesDir, "checkpoints")

    fun exists(profile: MachineProfile): Boolean = file(profile).baseFile.isFile

    fun clear(profile: MachineProfile) = file(profile).delete()

    fun read(profile: MachineProfile): Checkpoint {
        return DataInputStream(file(profile).openRead().buffered()).use { input ->
            if (input.readUTF() != "ClassicMac/1" || input.readUTF() != identity(profile)) {
                throw IOException("Изменились параметры машины или её образы.")
            }
            val slots = List(MachineCore.MAX_DRIVES) { input.readUTF().ifEmpty { null } }
            val size = input.readInt()
            if (size !in 1..(10 * 1024 * 1024)) throw IOException("Некорректный размер снимка.")
            Checkpoint(slots, ByteArray(size).also(input::readFully))
        }
    }

    fun save(profile: MachineProfile, slots: Array<String?>, state: ByteArray) {
        directory.mkdirs()
        val target = file(profile)
        val stream = target.startWrite()
        try {
            val output = DataOutputStream(stream.buffered())
            output.writeUTF("ClassicMac/1")
            output.writeUTF(identity(profile))
            for (path in slots) output.writeUTF(path?.let { File(it).name }.orEmpty())
            output.writeInt(state.size)
            output.write(state)
            output.flush()
            target.finishWrite(stream)
        } catch (error: Exception) {
            target.failWrite(stream)
            throw error
        }
    }

    private fun file(profile: MachineProfile): AtomicFile {
        require(profile.id.matches(Regex("[0-9a-f-]{36}"))) { "Повреждён идентификатор машины." }
        return AtomicFile(File(directory, "${profile.id}.state"))
    }

    private fun identity(profile: MachineProfile): String =
        listOf(profile.model.name, profile.ram.toString(), profile.rom?.sha256.orEmpty())
            .plus(profile.disks.map { it.file }).joinToString("/")
}
