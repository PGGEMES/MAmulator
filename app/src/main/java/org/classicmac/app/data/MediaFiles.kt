package org.classicmac.app.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID

internal val sha256Pattern = Regex("[0-9a-fA-F]{64}")
internal const val MAX_IMAGE_SIZE = 512L * 1024 * 1024
internal const val MAX_QUADRA_IMAGE_SIZE = 1024L * 1024 * 1024
internal const val MAX_POWERMAC_IMAGE_SIZE = 4L * 1024 * 1024 * 1024
private const val PPC_ROM_MAX_SIZE = 8 * 1024 * 1024
private const val PPC_NANOKERNEL_ID_OFFSET = 0x30d064
private const val QUADRA_ROM_SIZE = 1024 * 1024
private const val EMPTY_DISK_MIB = 256L
internal const val POWERMAC_DISK_MIB = 2048L
private val quadraRomChecksums = setOf(
    0x420dbff3L, 0x3dc27823L, 0xf1a6f343L, 0xf1acad13L, 0xff7439eeL, 0x06684214L,
)
internal const val FLOPPY_400_BYTES = 400 * 1024
internal const val FLOPPY_800_BYTES = 800 * 1024

class MediaFiles(private val context: Context) {
    private val roms = File(context.filesDir, "roms")
    private val disks = File(context.filesDir, "disks")
    private val images = setOf("dsk", "img", "hfv", "dc42")
    private val opticalImages = setOf("iso", "toast")
    private val quadraImages = opticalImages + "hda"

    fun importRom(uri: Uri, expectedSha256: String = ""): RomRef {
        val label = displayName(uri, "Macintosh ROM")
        val expected = expectedSha256.trim()
        require(expected.isEmpty() || sha256Pattern.matches(expected)) { "Введите SHA-256 из 64 шестнадцатеричных символов." }
        val data = open(uri).use { input ->
            java.io.ByteArrayOutputStream().apply { input.copyLimited(this, PPC_ROM_MAX_SIZE.toLong()) }.toByteArray()
        }
        val models = romModels(data)
        val sha = MessageDigest.getInstance("SHA-256").digest(data).hex()
        require(expected.isEmpty() || sha.equals(expected, ignoreCase = true)) { "SHA-256 ROM не совпадает с указанным." }
        val rom = RomRef(label, data.size, sha, models)
        val target = romFile(rom)
        roms.mkdirs()
        if (!target.isFile || target.sha256() != sha) {
            val temp = File.createTempFile("rom-", ".tmp", roms)
            try {
                temp.outputStream().use { it.write(data) }
                check(temp.sha256() == sha) { "Ошибка записи ROM." }
                temp.replace(target)
            } finally {
                temp.delete()
            }
        }
        return rom
    }

    fun verifyRom(rom: RomRef): File {
        val file = romFile(rom)
        require(file.isFile) { "ROM не найден. Импортируйте его снова." }
        require(file.length() == rom.size.toLong() && file.sha256() == rom.sha256) {
            "Размер или SHA-256 ROM изменился. Импортируйте исправный файл."
        }
        return file
    }

    fun importDisk(uri: Uri, model: MacModel): DiskRef {
        val label = displayName(uri, "Диск Macintosh.img")
        val extension = label.substringAfterLast('.', "").lowercase(Locale.ROOT)
        val quadra = model.hasHardDrives
        val limit = if (model == MacModel.POWERMAC) MAX_POWERMAC_IMAGE_SIZE else MAX_QUADRA_IMAGE_SIZE
        require(extension in images || (quadra && extension in quadraImages)) {
            if (quadra) "Выберите образ .iso, .toast, .hda, .dsk, .img, .hfv или .dc42."
            else "Выберите образ .dsk, .img, .hfv или .dc42."
        }
        return open(uri).use { importDisk(it, label, extension, quadra = quadra, limit = if (quadra) limit else MAX_IMAGE_SIZE) }
    }

    fun createHardDisk(model: MacModel = MacModel.QUADRA): DiskRef {
        disks.mkdirs()
        val mib = if (model == MacModel.POWERMAC) POWERMAC_DISK_MIB else EMPTY_DISK_MIB
        val disk = DiskRef("${UUID.randomUUID()}.hfv", "Жёсткий диск · $mib МиБ", DiskFormat.HARD_DISK)
        val temp = File.createTempFile("disk-", ".tmp", disks)
        try {
            RandomAccessFile(temp, "rw").use { it.setLength(mib * 1024 * 1024) }
            temp.replace(diskFile(disk))
            return disk
        } finally {
            temp.delete()
        }
    }

    fun copyCatalogDisk(file: File, label: String, format: DiskFormat): DiskRef {
        val extension = when (format) {
            DiskFormat.HFV -> "hfv"
            DiskFormat.HARD_DISK -> "hda"
            DiskFormat.CD -> "iso"
            else -> "dsk"
        }
        val quadra = format == DiskFormat.HARD_DISK || format == DiskFormat.CD
        return file.inputStream().use { importDisk(it, label, extension, quadra, format) }
    }

    fun diskFile(disk: DiskRef): File {
        require(disk.file.matches(Regex("[0-9a-f-]{36}\\.(dsk|img|hfv|dc42|iso|toast|hda)"))) { "Повреждена ссылка на образ." }
        return File(disks, disk.file)
    }

    fun discard(disk: DiskRef) {
        diskFile(disk).delete()
    }

    private fun romFile(rom: RomRef): File {
        require(sha256Pattern.matches(rom.sha256)) { "Повреждена ссылка на ROM." }
        return File(roms, "${rom.sha256}.rom")
    }

    private fun importDisk(
        input: InputStream,
        label: String,
        extension: String,
        quadra: Boolean,
        expected: DiskFormat? = null,
        limit: Long = if (quadra) MAX_POWERMAC_IMAGE_SIZE else MAX_IMAGE_SIZE,
    ): DiskRef {
        disks.mkdirs()
        val temp = File.createTempFile("disk-", ".tmp", disks)
        try {
            val optical = extension in opticalImages
            temp.outputStream().use { input.copyLimited(it, limit) }
            val format = identifyDisk(temp, quadra, optical, limit)
            require(expected == null || format == expected) { "Формат образа отличается от манифеста." }
            val disk = DiskRef("${UUID.randomUUID()}.$extension", label.take(160), format)
            temp.replace(diskFile(disk))
            return disk
        } finally {
            temp.delete()
        }
    }

    private fun open(uri: Uri): InputStream =
        context.contentResolver.openInputStream(uri) ?: throw IOException("Не удалось прочитать выбранный файл.")

    private fun displayName(uri: Uri, fallback: String): String =
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }?.takeIf { it.isNotBlank() }?.take(160) ?: fallback
}

private val chrpBootTag = "<CHRP-BOOT>".toByteArray(Charsets.US_ASCII)

/** PPC «Mac OS ROM»: обычный образ 4 МиБ (NewWorld) или файл с тегом CHRP-BOOT (Mac OS 9.x). */
private fun isPowerMacRom(data: ByteArray): Boolean {
    if (data.size < 0x1000 || data.size > PPC_ROM_MAX_SIZE) return false
    if (data.size == 4 * 1024 * 1024) {
        val id = PPC_NANOKERNEL_ID_OFFSET
        // nanokernel id хранится как ASCII-строка; нулевой/пустой дамп не принимаем.
        if (data.size >= id + 8 && data.copyOfRange(id, id + 8).any { it != 0.toByte() } &&
            data.copyOfRange(0, 4096).any { it != 0.toByte() }) return true
    }
    val head = String(data, 0, minOf(data.size, 4096), Charsets.ISO_8859_1)
    return head.contains(String(chrpBootTag, Charsets.ISO_8859_1))
}

internal fun romModels(data: ByteArray): List<MacModel> {
    if (isPowerMacRom(data)) return listOf(MacModel.POWERMAC)
    require(data.size in setOf(65536, 131072, 262144, QUADRA_ROM_SIZE)) {
        "Поддерживаются ROM 64, 128, 256 КиБ, 1 МиБ и PPC-ROM (4 МиБ или CHRP-BOOT)."
    }
    val buffer = ByteBuffer.wrap(data)
    val checksum = buffer.int.toLong() and 0xffff_ffffL
    var sum = 0L
    while (buffer.hasRemaining()) sum += buffer.short.toInt() and 0xffff
    require(checksum == (sum and 0xffff_ffffL)) { "Контрольная сумма ROM Macintosh не совпадает. Проверьте дамп." }
    // Mini vMac 37.03 emits these values in CNFUDOSG.h for the supported variants.
    return when {
        data.size == 65536 && checksum in setOf(0x28ba61ceL, 0x28ba4e50L) ->
            listOf(MacModel.MAC_128, MacModel.MAC_512)
        data.size == 131072 && checksum in setOf(0x4d1eeee1L, 0x4d1eeae1L, 0x4d1f8172L) ->
            listOf(MacModel.MAC_512E, MacModel.PLUS)
        data.size == 262144 && checksum == 0xb2e362a8L -> listOf(MacModel.SE)
        data.size == QUADRA_ROM_SIZE && checksum in quadraRomChecksums && buffer.getShort(8).toInt() == 0x067c ->
            listOf(MacModel.QUADRA)
        else -> throw IllegalArgumentException("Ревизия ROM не поддерживается.")
    }
}

internal fun identifyDisk(
    file: File,
    quadra: Boolean = false,
    optical: Boolean = false,
    limit: Long = if (quadra) MAX_POWERMAC_IMAGE_SIZE else MAX_IMAGE_SIZE,
): DiskFormat {
    val bytes = file.length()
    require(bytes in 1536..limit) { "Размер образа выходит за допустимый диапазон." }
    val dataSize = RandomAccessFile(file, "r").use { disk ->
        disk.seek(64)
        val size = disk.readInt().toLong() and 0xffff_ffffL
        val tags = disk.readInt().toLong() and 0xffff_ffffL
        disk.seek(82)
        val dc42 = !optical && disk.readUnsignedShort() == 0x0100 &&
            size >= 1536 && size % 512 == 0L && 84 + size + tags == bytes &&
            (tags == 0L || tags == (size / 512) * 12L)
        val sector = if (optical) 2048 else 512
        require(dc42 || bytes % sector == 0L) { "Некорректный заголовок или размер образа Macintosh." }
        val offset = if (dc42) 84L else 0L
        val length = if (dc42) size else bytes
        require(
            disk.hasMacVolume(offset, quadra) ||
                (quadra && disk.hasAppleHfsPartition(offset, length)),
        ) {
            if (optical) "В CD-образе не найден том Macintosh. Выберите несжатый образ установочного CD."
            else if (quadra) "В образе не найден том Macintosh HFS или HFS+."
            else "В образе не найден том Macintosh HFS или MFS."
        }
        length
    }
    return when {
        optical -> DiskFormat.CD
        quadra -> DiskFormat.HARD_DISK
        dataSize == FLOPPY_400_BYTES.toLong() -> DiskFormat.FLOPPY_400
        dataSize == FLOPPY_800_BYTES.toLong() -> DiskFormat.FLOPPY_800
        else -> DiskFormat.HFV
    }
}

private fun RandomAccessFile.hasMacVolume(offset: Long, quadra: Boolean): Boolean {
    seek(offset + 1024)
    return when (readUnsignedShort()) {
        0x4244 -> true // HFS
        0xd2d7 -> !quadra // MFS
        0x482b -> quadra // HFS+
        else -> false
    }
}

private fun RandomAccessFile.hasAppleHfsPartition(offset: Long, length: Long): Boolean {
    val type = ByteArray(32)
    for (index in 0 until minOf(64, (length / 512).toInt())) {
        seek(offset + index * 512)
        if (readUnsignedShort() != 0x504d) continue
        skipBytes(6)
        val start = (readInt().toLong() and 0xffff_ffffL) * 512
        val size = (readInt().toLong() and 0xffff_ffffL) * 512
        skipBytes(32)
        readFully(type)
        if (type.toString(Charsets.US_ASCII).substringBefore('\u0000') == "Apple_HFS" &&
            size >= 1536L && start + size <= length && hasMacVolume(offset + start, quadra = true)
        ) return true
    }
    return false
}

internal fun InputStream.copyLimited(
    output: OutputStream,
    maximum: Long,
    onProgress: (Long) -> Unit = {},
): Long {
    val buffer = ByteArray(64 * 1024)
    var total = 0L
    while (true) {
        val count = read(buffer)
        if (count == -1) return total
        total += count
        require(total <= maximum) { "Файл превышает допустимый размер." }
        output.write(buffer, 0, count)
        onProgress(total)
    }
}

internal fun File.sha256(): String {
    val digest = MessageDigest.getInstance("SHA-256")
    inputStream().use { input ->
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val count = input.read(buffer)
            if (count == -1) break
            digest.update(buffer, 0, count)
        }
    }
    return digest.digest().hex()
}

internal fun ByteArray.hex(): String = joinToString("") { "%02x".format(Locale.ROOT, it) }

internal fun File.replace(target: File) {
    Files.move(toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
}
