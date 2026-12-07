package org.classicmac.app.catalog

import android.content.Context
import android.os.SystemClock
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.Request
import okhttp3.Response
import org.classicmac.app.data.AppLog
import org.classicmac.app.data.MAX_POWERMAC_IMAGE_SIZE
import org.classicmac.app.data.replace
import org.classicmac.app.data.sha256
import org.classicmac.app.data.sha256Pattern
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

internal class DiskDownloadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val url = parseArchiveUrl(inputData.getString("url").orEmpty())
        val hash = inputData.getString("sha256").orEmpty()
        val expected = inputData.getLong("size", 0L)
        if (url == null || !sha256Pattern.matches(hash) || expected !in 1536..MAX_POWERMAC_IMAGE_SIZE) {
            return@withContext failure("Некорректные данные загрузки.")
        }

        try {
            CatalogFiles.withDownload(hash) { download(url, hash, expected) }
            Result.success()
        } catch (error: CancellationException) {
            throw error
        } catch (error: CatalogDownloadException) {
            failure(error.message ?: "Образ отклонён.", error)
        } catch (error: IOException) {
            if (runAttemptCount < 5) Result.retry()
            else failure(error.message ?: "Не удалось скачать образ.", error)
        }
    }

    private suspend fun download(url: HttpUrl, hash: String, expected: Long) {
        val epoch = CatalogFiles.epoch()
        val target = CatalogFiles.image(applicationContext, hash)
        val partial = File(target.parentFile, "${target.name}.part")
        val validator = File(target.parentFile, "${target.name}.validator")
        var existing = 0L
        val cached = CatalogFiles.current(epoch) {
            if (target.isFile && target.length() == expected && target.sha256() == hash) {
                true
            } else {
                target.delete()
                target.parentFile?.mkdirs()
                if (partial.length() > expected) removePartial(partial, validator)
                existing = partial.length()
                false
            }
        }
        if (cached) return

        setProgress(workDataOf(PROGRESS_BYTES to existing))
        if (existing < expected) {
            transfer(url, expected, existing, epoch, partial, validator)
        }
        currentCoroutineContext().ensureActive()
        if (partial.length() != expected) throw IOException("Архив передал только часть образа.")
        if (partial.sha256() != hash) {
            CatalogFiles.current(epoch) { removePartial(partial, validator) }
            throw CatalogDownloadException("SHA-256 скачанного образа не совпадает с манифестом.")
        }
        currentCoroutineContext().ensureActive()
        CatalogFiles.current(epoch) {
            partial.replace(target)
            validator.delete()
        }
        AppLog(applicationContext).write("Проверен SHA-256 образа из каталога")
    }

    private suspend fun transfer(
        url: HttpUrl,
        expected: Long,
        existing: Long,
        epoch: Long,
        partial: File,
        validator: File,
    ) {
        val request = Request.Builder().url(url).header("Accept-Encoding", "identity")
        if (existing > 0) {
            request.header("Range", "bytes=$existing-")
            CatalogFiles.current(epoch) {
                if (validator.isFile && validator.length() in 1..256) {
                    val value = validator.readText()
                    if (value.all { it.code in 32..126 }) request.header("If-Range", value)
                }
            }
        }
        CatalogNetwork.open(request.build(), ::isArchiveUrl).use { response ->
            val offset = when (response.code) {
                200 -> 0L
                206 -> {
                    if (!matchesRange(response, existing, expected)) {
                        CatalogFiles.current(epoch) { removePartial(partial, validator) }
                        throw IOException("Архив вернул неверный диапазон байтов.")
                    }
                    existing
                }
                416 -> {
                    CatalogFiles.current(epoch) { removePartial(partial, validator) }
                    throw IOException("Диапазон устарел. Загрузка начнётся заново.")
                }
                408, 425, 429, in 500..599 -> throw IOException("Архив временно недоступен (HTTP ${response.code}).")
                else -> throw CatalogDownloadException("Архив отклонил загрузку (HTTP ${response.code}).")
            }
            val body = response.body ?: throw IOException("Архив вернул пустой файл.")
            if (body.contentLength() > expected - offset) {
                CatalogFiles.current(epoch) { removePartial(partial, validator) }
                throw CatalogDownloadException("Размер файла превышает значение в манифесте.")
            }

            val file = CatalogFiles.current(epoch) {
                // Truncate before replacing the validator so restart never pairs old bytes with a new one.
                val stream = FileOutputStream(partial, offset > 0)
                try {
                    val etag = response.header("ETag")?.takeIf { it.startsWith('"') }
                    val value = etag ?: response.header("Last-Modified")
                    if (value != null && value.length in 1..256) validator.writeText(value)
                    else if (offset == 0L) validator.delete()
                } catch (error: IOException) {
                    stream.close()
                    throw error
                }
                stream
            }
            var written = offset
            var lastUpdate = SystemClock.elapsedRealtime()
            val buffer = ByteArray(64 * 1024)
            try {
                file.use { output ->
                    val input = body.byteStream()
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val count = input.read(buffer)
                        currentCoroutineContext().ensureActive()
                        if (count == -1) break
                        written += count
                        if (written > expected) throw CatalogDownloadException("Размер файла не совпадает с манифестом.")
                        output.write(buffer, 0, count)
                        val now = SystemClock.elapsedRealtime()
                        if (now - lastUpdate >= 250 || written == expected) {
                            setProgress(workDataOf(PROGRESS_BYTES to written))
                            lastUpdate = now
                        }
                    }
                    output.fd.sync()
                }
            } catch (error: CatalogDownloadException) {
                CatalogFiles.current(epoch) { removePartial(partial, validator) }
                throw error
            }
        }
    }

    private fun matchesRange(response: Response, requested: Long, expected: Long): Boolean {
        val values = CONTENT_RANGE.matchEntire(response.header("Content-Range").orEmpty())?.groupValues ?: return false
        val start = values[1].toLongOrNull() ?: return false
        val end = values[2].toLongOrNull() ?: return false
        val size = values[3].toLongOrNull() ?: return false
        val length = response.body?.contentLength() ?: -1L
        return start == requested && end in start until expected && size == expected &&
            (length < 0 || length == end - start + 1)
    }

    private fun failure(message: String, error: Throwable? = null): Result {
        AppLog(applicationContext).write("Ошибка загрузки образа", error)
        return Result.failure(workDataOf(DOWNLOAD_ERROR to message.take(500)))
    }

    private fun removePartial(partial: File, validator: File) {
        partial.delete()
        validator.delete()
    }

    private companion object {
        val CONTENT_RANGE = Regex("bytes (\\d+)-(\\d+)/(\\d+)")
    }
}
