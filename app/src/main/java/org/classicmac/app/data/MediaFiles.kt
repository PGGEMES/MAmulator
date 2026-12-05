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
internal const val FLOPPY_400_BYTES = 400 * 1024
internal const val FLOPPY_800_BYTES = 800 * 1024

class MediaFiles(private val context: Context) {
    private val roms = File(context.filesDir, "roms")
    private val disks = File(context.filesDir, "disks")
    private val images = setOf("dsk", "img", "hfv", "dc42")

    fun importRom(uri: Uri, expectedSha256: String = ""): RomRef {
        val label = displayName(uri, "Macintosh ROM")
        val expected = expectedSha256.trim()
        require(expected.isEmpty() || sha256Pattern.matches(expected)) { "Введите SHA-256 из 64 шестнадцатеричных символов." }
        val data = open(uri).use { input ->
            java.io.ByteArrayOutputStream().apply { input.copyLimited(this, 256L * 1024) }.toByteArray()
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

    fun importDisk(uri: Uri): DiskRef {
        val label = displayName(uri, "Дискета.img")
        val extension = label.substringAfterLast('.', "").lowercase(Locale.ROOT)
        require(extension in images) { "Выберите образ .dsk, .img, .hfv или .dc42." }
        return open(uri).use { importDisk(it, label, extension) }
    }

    fun copyCatalogDisk(file: File, label: String, format: DiskFormat): DiskRef =
        file.inputStream().use { importDisk(it, label, if (format == DiskFormat.HFV) "hfv" else "dsk", format) }

    fun diskFile(disk: DiskRef): File {
        require(disk.file.matches(Regex("[0-9a-f-]{36}\\.(dsk|img|hfv|dc42)"))) { "Повреждена ссылка на образ." }
        return File(disks, disk.file)
    }

    fun discard(disk: DiskRef) {
        diskFile(disk).delete()
    }

    private fun romFile(rom: RomRef): File {
        require(sha256Pattern.matches(rom.sha256)) { "Повреждена ссылка на ROM." }
        return File(roms, "${rom.sha256}.rom")
    }

    private fun importDisk(input: InputStream, label: String, extension: String, expected: DiskFormat? = null): DiskRef {
        disks.mkdirs()
        val temp = File.createTempFile("disk-", ".tmp", disks)
        try {
            temp.outputStream().use { input.copyLimited(it, MAX_IMAGE_SIZE) }
            val format = identifyDisk(temp)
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

internal fun romModels(data: ByteArray): List<MacModel> {
    require(data.size in setOf(65536, 131072, 262144)) { "Поддерживаются ROM размером 64, 128 и 256 КиБ." }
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
        else -> throw IllegalArgumentException("Ревизия ROM не поддерживается Mini vMac 37.03.")
    }
}

internal fun identifyDisk(file: File): DiskFormat {
    val bytes = file.length()
    require(bytes in 1536..MAX_IMAGE_SIZE) { "Размер образа выходит за допустимый диапазон." }
    val dataSize = RandomAccessFile(file, "r").use { disk ->
        disk.seek(64)
        val size = disk.readInt().toLong() and 0xffff_ffffL
        val tags = disk.readInt().toLong() and 0xffff_ffffL
        disk.seek(82)
        val dc42 = disk.readUnsignedShort() == 0x0100 &&
            size >= 1536 && size % 512 == 0L && 84 + size + tags == bytes &&
            (tags == 0L || tags == (size / 512) * 12L)
        require(dc42 || bytes % 512 == 0L) { "Некорректный заголовок Disk Copy 4.2 или размер сырого образа." }
        disk.seek(1024 + if (dc42) 84L else 0L)
        require(disk.readUnsignedShort() in setOf(0x4244, 0xd2d7)) { "В образе не найден том Macintosh HFS или MFS." }
        if (dc42) size else bytes
    }
    return when (dataSize) {
        FLOPPY_400_BYTES.toLong() -> DiskFormat.FLOPPY_400
        FLOPPY_800_BYTES.toLong() -> DiskFormat.FLOPPY_800
        else -> DiskFormat.HFV
    }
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
