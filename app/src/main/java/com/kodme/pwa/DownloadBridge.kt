package com.kodme.pwa

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLConnection

class DownloadBridge(
    private val context: Context,
    private val onEvent: (id: String, status: String, message: String?, loaded: Long, total: Long) -> Unit
) {

    suspend fun downloadFileToDevice(id: String, urlString: String, fileName: String, headers: JSONObject) {
        var connection: HttpURLConnection? = null
        var input: InputStream? = null

        try {
            val url = URL(urlString)
            connection = url.openConnection() as HttpURLConnection
            connection.requestMethod = "GET"

            val keys = headers.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                connection.setRequestProperty(key, headers.getString(key))
            }

            connection.connect()

            if (connection.responseCode != HttpURLConnection.HTTP_OK) {
                onEvent(id, "ERROR", "Server returned HTTP ${connection.responseCode}", 0, 0)
                return
            }

            input = connection.inputStream
            saveStreamToDownloads(
                id = id,
                input = input,
                fileName = fileName,
                mimeType = connection.contentType,
                contentLength = connection.contentLengthLong
            )
            input = null

        } catch (e: Exception) {
            onEvent(id, "ERROR", e.message ?: "Unknown error", 0, 0)
        } finally {
            try {
                input?.close()
            } catch (ignored: Exception) {}
            connection?.disconnect()
        }
    }

    /**
     * Saves the stream supplied by GeckoView. Unlike starting a second HTTP
     * request, this keeps the page's cookies, authorization and response body
     * (which is also required for blob: and POST-generated downloads).
     */
    suspend fun saveStreamToDownloads(
        id: String,
        input: InputStream,
        fileName: String,
        mimeType: String?,
        contentLength: Long
    ) = withContext(Dispatchers.IO) {
        val resolver = context.applicationContext.contentResolver
        val safeName = sanitizeFileName(fileName)
        var output: OutputStream? = null
        var mediaUri: Uri? = null
        var legacyFile: File? = null
        var completed = false

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, safeName)
                    put(
                        MediaStore.MediaColumns.MIME_TYPE,
                        mimeType?.takeIf { it.isNotBlank() } ?: guessMimeType(safeName)
                    )
                    put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
                mediaUri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: throw IllegalStateException("Не удалось создать файл в Downloads")
                output = resolver.openOutputStream(mediaUri, "w")
                    ?: throw IllegalStateException("Не удалось открыть файл для записи")
            } else {
                val directory = Environment.getExternalStoragePublicDirectory(
                    Environment.DIRECTORY_DOWNLOADS
                )
                if (!directory.exists() && !directory.mkdirs()) {
                    throw IllegalStateException("Не удалось открыть папку Downloads")
                }
                legacyFile = uniqueFile(directory, safeName)
                output = FileOutputStream(legacyFile)
            }

            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            var loaded = 0L
            var lastUpdate = 0L
            while (true) {
                currentCoroutineContext().ensureActive()
                val count = input.read(buffer)
                if (count < 0) break
                output.write(buffer, 0, count)
                loaded += count

                val now = System.currentTimeMillis()
                if (now - lastUpdate >= 250) {
                    onEvent(id, "PROGRESS", null, loaded, contentLength)
                    lastUpdate = now
                }
            }
            output.flush()
            completed = true

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && mediaUri != null) {
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.IS_PENDING, 0)
                }
                resolver.update(mediaUri, values, null, null)
            } else if (legacyFile != null) {
                @Suppress("DEPRECATION")
                context.sendBroadcast(
                    android.content.Intent(
                        android.content.Intent.ACTION_MEDIA_SCANNER_SCAN_FILE,
                        Uri.fromFile(legacyFile)
                    )
                )
            }
            onEvent(id, "PROGRESS", null, loaded, contentLength)
            onEvent(id, "SUCCESS", safeName, loaded, contentLength)
        } catch (_: CancellationException) {
            onEvent(id, "CANCELLED", "Загрузка отменена", 0, contentLength)
        } catch (e: Exception) {
            onEvent(id, "ERROR", e.message ?: "Неизвестная ошибка", 0, contentLength)
        } finally {
            try {
                output?.close()
            } catch (_: Exception) {
            }
            try {
                input.close()
            } catch (_: Exception) {
            }
            if (!completed) {
                mediaUri?.let { resolver.delete(it, null, null) }
                legacyFile?.delete()
            }
        }
    }

    private fun sanitizeFileName(fileName: String): String {
        val sanitized = fileName
            .substringAfterLast('/')
            .substringAfterLast('\\')
            .replace(Regex("[\\u0000-\\u001f:*?\"<>|]"), "_")
            .trim()
        return sanitized.takeIf { it.isNotBlank() } ?: "download_${System.currentTimeMillis()}"
    }

    private fun uniqueFile(directory: File, fileName: String): File {
        var candidate = File(directory, fileName)
        if (!candidate.exists()) return candidate

        val dot = fileName.lastIndexOf('.')
        val base = if (dot > 0) fileName.substring(0, dot) else fileName
        val extension = if (dot > 0) fileName.substring(dot) else ""
        var suffix = 1
        while (candidate.exists()) {
            candidate = File(directory, "$base ($suffix)$extension")
            suffix++
        }
        return candidate
    }

    private fun guessMimeType(fileName: String): String =
        URLConnection.guessContentTypeFromName(fileName) ?: "application/octet-stream"
}
