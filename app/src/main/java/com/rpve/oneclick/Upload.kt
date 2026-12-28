package com.rpve.oneclick

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okio.BufferedSink
import org.apache.commons.net.ftp.FTP
import org.apache.commons.net.ftp.FTPClient
import java.io.File
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit

data class UploadProgress(val bytesSent: Long, val totalBytes: Long)

sealed interface UploadResult {
    data class Success(val response: String?) : UploadResult
    data class Failure(val message: String, val retryable: Boolean) : UploadResult
}

fun interface ProgressListener {
    fun onProgress(progress: UploadProgress)
}

class UploadManager(private val context: Context) {
    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .build()

    suspend fun upload(
        destination: Destination,
        secret: String?,
        file: File,
        listener: ProgressListener,
    ): UploadResult = withContext(Dispatchers.IO) {
        if (!file.exists()) return@withContext UploadResult.Failure("The capture no longer exists.", false)
        runCatching {
            when (destination.type) {
                DestinationType.WEBDAV -> uploadWebDav(destination, secret, file, listener)
                DestinationType.WEBHOOK -> uploadWebhook(destination, secret, file, listener)
                DestinationType.FTP -> uploadFtp(destination, secret, file, listener)
            }
        }.getOrElse { error ->
            if (error is CancellationException) throw error
            UploadResult.Failure(
                error.message ?: "Upload failed.",
                error is IOException || error is SocketTimeoutException,
            )
        }
    }

    private fun uploadWebDav(
        destination: Destination,
        secret: String?,
        file: File,
        listener: ProgressListener,
    ): UploadResult {
        val request = Request.Builder()
            .url(destination.url.trimEnd('/') + "/" + file.name)
            .put(file.progressBody("application/octet-stream".toMediaType(), listener))
            .applyCredentials(destination, secret)
            .build()
        client.newCall(request).execute().use { response ->
            val body = response.body?.string()
            return if (response.isSuccessful) UploadResult.Success(body)
            else UploadResult.Failure("WebDAV returned HTTP ${response.code}.", UploadErrorPolicy.isRetryableHttp(response.code))
        }
    }

    private fun uploadWebhook(
        destination: Destination,
        secret: String?,
        file: File,
        listener: ProgressListener,
    ): UploadResult {
        val part = MultipartBody.Part.createFormData(
            "file",
            file.name,
            file.progressBody("application/octet-stream".toMediaType(), listener),
        )
        val request = Request.Builder()
            .url(destination.url)
            .post(MultipartBody.Builder().setType(MultipartBody.FORM).addPart(part).build())
            .applyCredentials(destination, secret)
            .build()
        client.newCall(request).execute().use { response ->
            val body = response.body?.string()
            return if (response.isSuccessful) UploadResult.Success(body)
            else UploadResult.Failure("Webhook returned HTTP ${response.code}.", UploadErrorPolicy.isRetryableHttp(response.code))
        }
    }

    private fun uploadFtp(
        destination: Destination,
        secret: String?,
        file: File,
        listener: ProgressListener,
    ): UploadResult {
        val uri = java.net.URI(destination.url)
        val ftp = FTPClient()
        ftp.connectTimeout = 20_000
        ftp.defaultTimeout = 60_000
        @Suppress("DEPRECATION")
        ftp.setDataTimeout(60_000)
        return try {
            ftp.connect(uri.host, if (uri.port == -1) 21 else uri.port)
            ftp.soTimeout = 60_000
            if (!ftp.login(destination.username, secret.orEmpty())) {
                UploadResult.Failure("FTP login failed.", false)
            } else {
                ftp.enterLocalPassiveMode()
                ftp.setFileType(FTP.BINARY_FILE_TYPE)
                file.inputStream().use { input ->
                    val output = ftp.storeFileStream(uri.path.ifBlank { "/" + file.name })
                    if (output == null) throw IOException("FTP server rejected the upload.")
                    output.use { out ->
                        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                        var sent = 0L
                        var read: Int
                        while (input.read(buffer).also { read = it } >= 0) {
                            if (read == 0) continue
                            out.write(buffer, 0, read)
                            sent += read
                            listener.onProgress(UploadProgress(sent, file.length()))
                        }
                    }
                    if (!ftp.completePendingCommand()) throw IOException("FTP server did not complete the upload.")
                }
                UploadResult.Success(ftp.replyString)
            }
        } finally {
            if (ftp.isConnected) runCatching { ftp.logout(); ftp.disconnect() }
        }
    }

    private fun Request.Builder.applyCredentials(destination: Destination, secret: String?): Request.Builder {
        if (destination.username.isNotBlank()) header("Authorization", okhttp3.Credentials.basic(destination.username, secret.orEmpty()))
        return this
    }
}

private fun File.progressBody(mediaType: okhttp3.MediaType, listener: ProgressListener): RequestBody =
    object : RequestBody() {
        override fun contentType() = mediaType
        override fun contentLength() = length()
        override fun writeTo(sink: BufferedSink) {
            inputStream().use { input ->
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                var sent = 0L
                var read: Int
                while (input.read(buffer).also { read = it } >= 0) {
                    if (read == 0) continue
                    sink.write(buffer, 0, read)
                    sent += read
                    listener.onProgress(UploadProgress(sent, length()))
                }
            }
        }
    }
