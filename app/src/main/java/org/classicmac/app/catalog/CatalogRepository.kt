package org.classicmac.app.catalog

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.decodeFromString
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.classicmac.app.data.appJson
import org.classicmac.app.data.copyLimited
import org.classicmac.app.data.hex
import org.classicmac.app.data.replace
import org.classicmac.app.data.sha256
import org.classicmac.app.data.sha256Pattern
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

internal const val DOWNLOADS_TAG = "classicmac.catalog.download"
internal const val PROGRESS_BYTES = "written"
internal const val DOWNLOAD_ERROR = "error"
private const val MAX_MANIFEST = 2L * 1024 * 1024

internal class CatalogRepository(private val context: Context) {
    private val work get() = WorkManager.getInstance(context)

    fun cached(url: String): CatalogManifest {
        if (url.isNotEmpty()) {
            val file = manifestFile(url)
            if (file.isFile) {
                val manifest = runCatching { file.inputStream().use(::parseManifest) }.getOrNull()
                if (manifest != null) return manifest
            }
        }
        return context.assets.open("manifest.example.json").use(::parseManifest)
    }

    suspend fun fetch(url: String): CatalogManifest {
        val requestUrl = requireNotNull(url.toHttpUrlOrNull()?.takeIf(::isHttps)) { "Укажите HTTPS-адрес манифеста." }
        val generation = CatalogFiles.epoch()
        val request = Request.Builder().url(requestUrl).build()
        val data = CatalogNetwork.open(request, ::isHttps).use { response ->
            if (!response.isSuccessful) throw IOException("Манифест недоступен (HTTP ${response.code}).")
            val body = response.body ?: throw IOException("Ответ с манифестом пуст.")
            val buffer = ByteArrayOutputStream()
            body.byteStream().copyLimited(buffer, MAX_MANIFEST)
            buffer.toByteArray()
        }
        val manifest = data.inputStream().use(::parseManifest)
        CatalogFiles.current(generation) {
            val target = manifestFile(url)
            target.parentFile?.mkdirs()
            val temp = File.createTempFile("manifest-", ".tmp", target.parentFile)
            try {
                temp.writeBytes(data)
                temp.replace(target)
            } finally {
                temp.delete()
            }
        }
        return manifest
    }

    fun enqueue(entry: CatalogEntry) {
        check(entry.available) { "Для образа нужны URL и SHA-256." }
        val request = OneTimeWorkRequestBuilder<DiskDownloadWorker>()
            .setInputData(workDataOf(
                "url" to entry.url,
                "sha256" to entry.sha256.lowercase(),
                "size" to entry.size,
            ))
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 10, TimeUnit.SECONDS)
            .addTag(DOWNLOADS_TAG)
            .build()
        work.enqueueUniqueWork(CatalogFiles.workName(entry), ExistingWorkPolicy.KEEP, request)
    }

    fun observe(entry: CatalogEntry) = work.getWorkInfosForUniqueWorkFlow(CatalogFiles.workName(entry))

    fun cancel(entry: CatalogEntry) {
        work.cancelUniqueWork(CatalogFiles.workName(entry))
    }

    fun downloaded(entry: CatalogEntry): Boolean =
        entry.available && CatalogFiles.image(context, entry.sha256).let { it.isFile && it.length() == entry.size }

    suspend fun <T> useImage(entry: CatalogEntry, action: (File) -> T): T = CatalogFiles.lock.withLock {
        check(entry.available) { "Запись ещё не проверена." }
        val file = CatalogFiles.image(context, entry.sha256)
        check(file.isFile && file.length() == entry.size) { "Скачайте образ заново." }
        if (!file.sha256().equals(entry.sha256, ignoreCase = true)) {
            file.delete()
            throw IOException("SHA-256 скачанного образа не совпадает с манифестом.")
        }
        action(file)
    }

    suspend fun clear() {
        work.cancelAllWorkByTag(DOWNLOADS_TAG).result.get()
        CatalogFiles.clear(context)
    }

    private fun manifestFile(url: String): File {
        val key = MessageDigest.getInstance("SHA-256").digest(url.encodeToByteArray()).hex()
        return File(CatalogFiles.directory(context), "manifest-$key.json")
    }

    private fun parseManifest(input: InputStream): CatalogManifest {
        val data = ByteArrayOutputStream()
        input.copyLimited(data, MAX_MANIFEST)
        return appJson.decodeFromString<CatalogManifest>(data.toString(Charsets.UTF_8.name())).validated()
    }
}

internal object CatalogFiles {
    val lock = Mutex()
    private var generation = 0L
    private val downloadLocks = Array(16) { Mutex() }

    fun directory(context: Context) = File(context.cacheDir, "catalog")
    fun workName(entry: CatalogEntry) = "classicmac.catalog.${entry.sha256.lowercase()}"

    fun image(context: Context, hash: String): File {
        require(sha256Pattern.matches(hash))
        return File(directory(context), "${hash.lowercase()}.image")
    }

    suspend fun epoch(): Long = lock.withLock { generation }

    suspend fun <T> withDownload(hash: String, action: suspend () -> T): T =
        downloadLocks[(hash.hashCode() and Int.MAX_VALUE) % downloadLocks.size].withLock { action() }

    suspend fun <T> current(epoch: Long, action: () -> T): T = lock.withLock {
        if (epoch != generation) throw IOException("Кэш каталога был очищен.")
        action()
    }

    suspend fun clear(context: Context) = lock.withLock {
        generation++
        check(directory(context).deleteRecursively()) { "Не удалось очистить кэш каталога." }
    }
}

internal object CatalogNetwork {
    private val client = OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    fun open(initial: Request, allowed: (HttpUrl) -> Boolean): Response {
        var request = initial
        repeat(8) {
            if (!allowed(request.url)) throw CatalogDownloadException("Ссылка ведёт за пределы разрешённых источников.")
            val response = client.newCall(request).execute()
            if (!response.isRedirect) return response
            response.use {
                val location = it.header("Location")
                val redirect = location?.let(request.url::resolve)
                    ?: throw CatalogDownloadException("Архив вернул неверный адрес файла.")
                request = request.newBuilder().url(redirect).build()
            }
        }
        throw CatalogDownloadException("Слишком много перенаправлений.")
    }
}

internal class CatalogDownloadException(message: String) : IOException(message)
